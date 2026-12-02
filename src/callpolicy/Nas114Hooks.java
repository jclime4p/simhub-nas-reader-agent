package callpolicy;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Runtime for the version-checked SIMHub NAS 1.1.4 hooks. */
public final class Nas114Hooks {
    private static final Duration SIP_CONFIRMATION_TIMEOUT = Duration.ofSeconds(32);

    interface Transport {
        Nas114Sip.Message packet(Object action) throws ReflectiveOperationException;
        String packetCallId(Object action) throws ReflectiveOperationException;
        Nas114Sip.Event event(Object action) throws ReflectiveOperationException;
        Nas114Sip.Message read(Object packet) throws ReflectiveOperationException;
        void requestHangup(Object client, String callId, Runnable failed) throws ReflectiveOperationException;
    }

    private static volatile Nas114Hooks installed;

    private static final class Pending {
        final CallAllowlist.Attempt attempt;
        final CallSession session;
        final Object nasCall;
        final String number;
        Object client;
        Object engine;
        String callId;
        ScheduledFuture<?> timer;
        ScheduledFuture<?> confirmation;
        Nas114Sip.Transaction invite;
        Nas114Sip.Transaction bye;
        boolean connected;
        boolean localEnd;
        boolean peerEnd;

        Pending(CallAllowlist.Attempt attempt, CallSession session, Object nasCall, String number) {
            this.attempt = attempt;
            this.session = session;
            this.nasCall = nasCall;
            this.number = number;
        }
    }

    private final Clock clock = Clock.systemUTC();
    private final Transport sip;
    private final CallAllowlist.OwnershipVerifier verifier;
    private final UUID installation;
    private final UUID owner;
    private final CallAllowlist policy;
    private final Duration duration;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, runnable -> {
        Thread thread = new Thread(runnable, "simhub-call-allowlist-timer");
        thread.setDaemon(true);
        return thread;
    });

    private Pending active;
    private boolean healthy = true;
    private Object rejectedClient;
    private String rejectedCallId;

    private Nas114Hooks(Map<String, String> environment, DailyQuota quota, UUID owner,
                       CallAllowlist.OwnershipVerifier verifier, Transport sip) {
        this.sip = sip;
        this.verifier = verifier;
        this.installation = quota.installation();
        this.owner = owner;
        this.policy = new CallAllowlist(environment, quota, verifier, clock, System::nanoTime,
                this::enqueueHangup, System.err);
        var config = policy.activeConfiguration();
        duration = config.duration();
        var now = clock.instant();
        for (String destination : config.destinations()) {
            if (verifier.verificationExpiry(installation, owner, destination, now).isEmpty()) {
                throw new IllegalArgumentException("destination authorization unavailable");
            }
        }
        timer.setRemoveOnCancelPolicy(true);
        timer.prestartCoreThread();
    }

    static void install(Map<String, String> environment, DailyQuota quota, UUID owner,
                        CallAllowlist.OwnershipVerifier verifier, Transport sip) {
        installed = new Nas114Hooks(environment, quota, owner, verifier, sip);
    }

    public static boolean nasGate(boolean blocked, Object nasCall, String raw, String number) {
        Nas114Hooks runtime = installed;
        return !blocked || runtime == null ? blocked : runtime.admit(nasCall, raw, number);
    }

    public static void nasReturn(Object result, Object nasCall) {
        Nas114Hooks runtime = installed;
        if (runtime != null && result instanceof String) runtime.beforeSipFailure(nasCall);
    }

    public static boolean sipGate(boolean blocked, Object client, String number) {
        Nas114Hooks runtime = installed;
        return !blocked || runtime == null ? blocked : runtime.claim(client, number);
    }

    public static String outgoingNumber(String number, Object client, Object engine) {
        Nas114Hooks runtime = installed;
        return runtime == null ? number : runtime.dialDestination(number, client, engine);
    }

    public static void bindSip(Object client, String callId, String number, List<?> actions) {
        Nas114Hooks runtime = installed;
        if (runtime != null) runtime.bind(client, callId, number, actions);
    }

    public static void sipReturn(Object result, String number) {
        Nas114Hooks runtime = installed;
        if (runtime != null && result == null) runtime.beforeDispatchFailure(number);
    }

    public static List<?> outgoingActions(Object client, List<?> actions) {
        Nas114Hooks runtime = installed;
        return runtime == null ? actions : runtime.onActions(client, actions);
    }

    public static void inbound(List<?> actions, Object engine, Object packet) {
        Nas114Hooks runtime = installed;
        if (runtime != null) runtime.onInbound(actions, engine, packet);
    }

    private synchronized boolean admit(Object nasCall, String raw, String number) {
        if (!healthy || active != null || !number.equals(raw) || PhoneNumber.normalize(raw) == null) return true;

        CallAllowlist.Attempt attempt = new CallAllowlist.Attempt(UUID.randomUUID(),
                CallAllowlist.utcDay(clock.instant()));
        CallAllowlist.Admission admission = policy.admit(CallAllowlist.Operation.VOICE, owner, raw, attempt);
        if (admission.session() == null) return true;

        Pending pending = new Pending(attempt, admission.session(), nasCall, number);
        active = pending;
        pending.timer = schedule(duration, () -> setupExpired(pending));
        return false;
    }

    private synchronized boolean claim(Object client, String number) {
        if (!healthy || active == null || active.number != number || active.client != null) return true;
        String destination = PhoneNumber.normalize(number);
        if (verifier.verificationExpiry(installation, owner, destination, clock.instant()).isEmpty()) return true;
        active.client = client;
        return false;
    }

    private synchronized String dialDestination(String number, Object client, Object engine) {
        if (active == null || active.number != number || client == null || active.client != client) return number;
        active.engine = engine;
        return PhoneNumber.normalize(number);
    }

    private synchronized void bind(Object client, String callId, String number, List<?> actions) {
        if (active == null || active.number != number) return;
        if (active.callId != null) {
            throw new IllegalStateException("unbound allowlist call");
        }
        if (!healthy || active.client != client || active.engine == null || callId == null || callId.isBlank()) {
            rejectUnsentCall(client, callId);
            throw new IllegalStateException("unbound allowlist call");
        }
        Nas114Sip.Transaction invite = null;
        try {
            for (Object action : actions) {
                Nas114Sip.Message packet = sip.packet(action);
                if (packet != null && packet.request() && "INVITE".equals(packet.transaction().method())
                        && callId.equals(packet.callId())) {
                    if (invite != null) throw new IllegalStateException("ambiguous initial INVITE");
                    invite = packet.transaction();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            rejectUnsentCall(client, callId);
            throw new IllegalStateException("allowlist INVITE validation failed");
        }
        if (invite == null) {
            rejectUnsentCall(client, callId);
            throw new IllegalStateException("allowlist INVITE transaction unavailable");
        }
        active.invite = invite;
        active.callId = callId;
        active.session.observe(active.attempt.id(), CallSession.Event.DIALING);
    }

    private void rejectUnsentCall(Object client, String callId) {
        healthy = false;
        rejectedClient = client;
        rejectedCallId = callId;
        System.err.println("[simhub-call-allowlist] unsent dialog rejected");
        // The SIP engine may already keep a transaction for retransmission.
        finish(active);
    }

    private synchronized void beforeSipFailure(Object nasCall) {
        if (active != null && active.nasCall == nasCall && active.client == null) finish(active);
    }

    private synchronized void beforeDispatchFailure(String number) {
        if (active != null && active.number == number && active.callId == null) finish(active);
    }

    private synchronized List<?> onActions(Object client, List<?> actions) {
        if (rejectedClient != null && rejectedClient == client) {
            actions = withoutRejectedDialog(actions);
        }
        Pending pending = active;
        if (pending == null || pending.client != client || pending.callId == null) return actions;
        try {
            for (Object action : actions) {
                Nas114Sip.Message packet = sip.packet(action);
                if (packet != null && pending.callId.equals(packet.callId()) && packet.request()) {
                    String method = packet.transaction().method();
                    if ("INVITE".equals(method) && !pending.connected && !packet.transaction().equals(pending.invite)) {
                        pending.invite = packet.transaction();
                        pending.peerEnd = false;
                    }
                    if ("BYE".equals(method)) pending.bye = packet.transaction();
                }

                Nas114Sip.Event event = sip.event(action);
                if (event == null || !pending.callId.equals(event.callId())) continue;
                if (event.state() == CallSession.Event.CONNECTED && !pending.connected) {
                    pending.connected = true;
                    acceptConnection(pending);
                } else if (event.state() == CallSession.Event.ENDED) {
                    pending.localEnd = true;
                    pending.timer.cancel(false);
                    if (!pending.peerEnd) waitForConfirmation(pending);
                } else if (event.state() == CallSession.Event.RINGING) {
                    pending.session.observe(pending.attempt.id(), CallSession.Event.RINGING);
                }
            }
            releaseIfEnded(pending);
        } catch (ReflectiveOperationException | RuntimeException e) {
            failControl(pending);
        }
        return actions;
    }

    private List<?> withoutRejectedDialog(List<?> actions) {
        if (rejectedCallId == null || rejectedCallId.isBlank()) return List.of();
        try {
            List<Object> allowed = new ArrayList<>(actions.size());
            for (Object action : actions) {
                if (!rejectedCallId.equals(sip.packetCallId(action))) allowed.add(action);
            }
            return allowed;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return List.of();
        }
    }

    private synchronized void onInbound(List<?> actions, Object engine, Object message) {
        Pending pending = active;
        if (pending == null || pending.engine != engine || pending.callId == null) return;
        try {
            Nas114Sip.Message packet = sip.read(message);
            if (packet == null || !pending.callId.equals(packet.callId())) return;
            if (packet.request()) {
                if (!"BYE".equals(packet.transaction().method())) return;
                for (Object action : actions) {
                    Nas114Sip.Message response = sip.packet(action);
                    if (response != null && !response.request() && pending.callId.equals(response.callId())
                            && packet.transaction().equals(response.transaction()) && success(response.status())) {
                        pending.peerEnd = true;
                    }
                }
            } else if (pending.bye != null && pending.bye.equals(packet.transaction()) && success(packet.status())) {
                pending.peerEnd = true;
            } else if (!pending.connected && pending.invite != null && pending.invite.equals(packet.transaction())
                    && packet.status() >= 300 && !hasNewInvite(actions, pending)) {
                pending.peerEnd = true;
            }
            releaseIfEnded(pending);
        } catch (ReflectiveOperationException | RuntimeException e) {
            failControl(pending);
        }
    }

    private boolean hasNewInvite(List<?> actions, Pending pending) throws ReflectiveOperationException {
        for (Object action : actions) {
            Nas114Sip.Message packet = sip.packet(action);
            if (packet != null && packet.request() && "INVITE".equals(packet.transaction().method())
                    && pending.callId.equals(packet.callId()) && !pending.invite.equals(packet.transaction())) {
                return true;
            }
        }
        return false;
    }

    private void acceptConnection(Pending pending) {
        pending.timer.cancel(false);
        if (pending.localEnd) {
            if (!pending.peerEnd) enqueueHangup(pending.attempt.id());
            return;
        }
        CallSession.State state = pending.session.observe(pending.attempt.id(), CallSession.Event.CONNECTED);
        if (state == CallSession.State.CONNECTED) {
            pending.timer = schedule(duration, () -> connectedExpired(pending));
        } else if (!pending.peerEnd) {
            enqueueHangup(pending.attempt.id());
        }
    }

    private synchronized void setupExpired(Pending pending) {
        if (active != pending || pending.connected) return;
        if (pending.client == null) {
            finish(pending);
        } else {
            // The SIP call may be in flight. Keep the durable reservation until it is resolved.
            failControl(pending);
        }
    }

    private synchronized void connectedExpired(Pending pending) {
        if (active == pending) pending.session.tick(pending.attempt.id());
    }

    private boolean enqueueHangup(UUID id) {
        Pending pending = active;
        if (pending == null || pending.callId == null || !pending.attempt.id().equals(id)) return false;
        waitForConfirmation(pending);
        timer.execute(() -> {
            synchronized (this) {
                if (active != pending) return;
            }
            try {
                sip.requestHangup(pending.client, pending.callId, () -> hangupFailed(pending));
            } catch (ReflectiveOperationException | RuntimeException e) {
                hangupFailed(pending);
            }
        });
        return true;
    }

    private void waitForConfirmation(Pending pending) {
        if (pending.confirmation == null) {
            pending.confirmation = schedule(SIP_CONFIRMATION_TIMEOUT, () -> hangupFailed(pending));
        }
    }

    private synchronized void hangupFailed(Pending pending) {
        if (active == pending) failControl(pending);
    }

    private void failControl(Pending pending) {
        healthy = false;
        if (!pending.localEnd) pending.session.observe(pending.attempt.id(), CallSession.Event.EVENT_STREAM_LOST);
        System.err.println("[simhub-call-allowlist] call control unconfirmed");
    }

    private void releaseIfEnded(Pending pending) {
        if (pending.localEnd && pending.peerEnd) finish(pending);
    }

    private void finish(Pending pending) {
        pending.timer.cancel(false);
        if (pending.confirmation != null) pending.confirmation.cancel(false);
        if (pending.session.observe(pending.attempt.id(), CallSession.Event.ENDED) == CallSession.State.ENDED) {
            active = null;
        } else {
            healthy = false;
        }
    }

    private ScheduledFuture<?> schedule(Duration delay, Runnable task) {
        return timer.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
    }

    private static boolean success(int status) {
        return status >= 200 && status < 300;
    }
}
