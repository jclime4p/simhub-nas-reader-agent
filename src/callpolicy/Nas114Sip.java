package callpolicy;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

final class Nas114Sip implements Nas114Hooks.Transport {
    record Transaction(String method, long sequence, String branch) {}
    record Message(String callId, boolean request, int status, Transaction transaction) {}
    record Event(String callId, CallSession.Event state) {}

    private final Class<?> continuation;
    private final Object emptyContext;
    private final Method hangup;
    private final Class<?> packetAction;
    private final Class<?> eventAction;
    private final Class<?> connected;
    private final Class<?> ended;
    private final Class<?> ringing;
    private final Method packetFromAction;
    private final Method eventFromAction;
    private final Method connectedId;
    private final Method endedId;
    private final Method ringingId;
    private final Method callId;
    private final Method request;
    private final Method status;
    private final Method branch;
    private final Method cseq;
    private final Method sequence;
    private final Method method;

    Nas114Sip(ClassLoader loader, NasRelease release) throws ReflectiveOperationException {
        continuation = load("kotlin.coroutines.Continuation", loader);
        emptyContext = load("kotlin.coroutines.EmptyCoroutineContext", loader).getField("INSTANCE").get(null);
        hangup = load(release.imsClass("g"), loader).getMethod("d", String.class, continuation);

        packetAction = load(release.sipEngineClass("M$c"), loader);
        eventAction = load(release.sipEngineClass("M$a"), loader);
        connected = load(release.sipEngineClass("Q$a"), loader);
        ended = load(release.sipEngineClass("Q$b"), loader);
        ringing = load(release.sipEngineClass("Q$e"), loader);
        packetFromAction = packetAction.getMethod("a");
        eventFromAction = eventAction.getMethod("a");
        connectedId = connected.getMethod("a");
        endedId = ended.getMethod("a");
        ringingId = ringing.getMethod("a");

        Class<?> sip = load(release.imsClass("q"), loader);
        callId = sip.getMethod("k");
        request = sip.getMethod("a");
        status = sip.getMethod("d");
        branch = sip.getMethod("l");
        cseq = sip.getMethod("j");
        Class<?> sequenceType = cseq.getReturnType();
        sequence = sequenceType.getMethod("a");
        method = sequenceType.getMethod("b");
    }

    @Override public Message packet(Object action) throws ReflectiveOperationException {
        return packetAction.isInstance(action) ? read(packetFromAction.invoke(action)) : null;
    }

    @Override public String packetCallId(Object action) throws ReflectiveOperationException {
        return packetAction.isInstance(action) ? (String) callId.invoke(packetFromAction.invoke(action)) : null;
    }

    @Override public Event event(Object action) throws ReflectiveOperationException {
        if (!eventAction.isInstance(action)) return null;
        Object value = eventFromAction.invoke(action);
        if (connected.isInstance(value)) {
            return new Event((String) connectedId.invoke(value), CallSession.Event.CONNECTED);
        }
        if (ended.isInstance(value)) return new Event((String) endedId.invoke(value), CallSession.Event.ENDED);
        if (ringing.isInstance(value)) return new Event((String) ringingId.invoke(value), CallSession.Event.RINGING);
        return null;
    }

    @Override public Message read(Object packet) throws ReflectiveOperationException {
        String id = (String) callId.invoke(packet);
        String transactionBranch = (String) branch.invoke(packet);
        Object seq = cseq.invoke(packet);
        if (id == null || transactionBranch == null || seq == null) return null;

        Transaction transaction = new Transaction((String) method.invoke(seq),
                ((Number) sequence.invoke(seq)).longValue(), transactionBranch);
        return new Message(id, (boolean) request.invoke(packet), (int) status.invoke(packet), transaction);
    }

    @Override public void requestHangup(Object client, String id, Runnable failed) throws ReflectiveOperationException {
        Object callback = Proxy.newProxyInstance(continuation.getClassLoader(), new Class<?>[] {continuation},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getContext" -> emptyContext;
                    case "resumeWith" -> {
                        Object result = args[0];
                        if (result != null && "kotlin.Result$Failure".equals(result.getClass().getName())) {
                            failed.run();
                        }
                        yield null;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "SIMHub call hangup continuation";
                    default -> throw new UnsupportedOperationException();
                });
        hangup.invoke(client, id, callback);
    }

    private static Class<?> load(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name.replace('/', '.'), false, loader);
    }
}
