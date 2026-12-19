package callpolicy;

import java.lang.reflect.Proxy;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static callpolicy.CallPolicyTestSupport.*;

public final class Nas114IntegrationTest {
    private static final UUID INSTALLATION = UUID.fromString("c692b882-cd2b-4b14-9c36-26c539b4ba3d");
    private static final UUID OWNER = UUID.fromString("1f03a3c7-5bd8-49e6-9b98-b80a198ae940");

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            switch (args[0]) {
                case "--fixture" -> writeLaunchFixture(Path.of(args[1]));
                case "--mismatch" -> writeMismatchedSample(Path.of(args[1]));
                case "--repacked", "--changed-call-class" ->
                        writeRepackedSample(Path.of(args[1]), "--changed-call-class".equals(args[0]));
                case "--loaded", "--loaded-multiple" -> checkLoadedAgent(true,
                        switch (args.length > 1 ? args[1] : "1.1.4") {
                            case "1.1.4" -> NasRelease.V114;
                            case "1.1.5" -> NasRelease.V115;
                            case "1.1.6" -> NasRelease.V116;
                            case "2.0.0" -> NasRelease.V200;
                            case "2.0.2" -> NasRelease.V202;
                            default -> throw new IllegalArgumentException("unsupported NAS test version");
                        },
                        "--loaded-multiple".equals(args[0]) ? List.of(EXAMPLE, OTHER_EXAMPLE, THIRD_EXAMPLE)
                                : List.of(EXAMPLE));
                case "--blocked" -> checkLoadedAgent(false, NasRelease.V114, List.of(EXAMPLE));
                default -> throw new IllegalArgumentException("unexpected test mode");
            }
            return;
        }

        try (var fixture = new Fixture()) {
            verifyProof(fixture);
            testBoundCallAndTiming(fixture);
        }
        try (var fixture = new Fixture()) {
            testRejectedDialogDoesNotRetransmit(fixture);
        }
        System.out.println("PASS Nas114IntegrationTest");
    }

    private static void testRejectedDialogDoesNotRetransmit(Fixture fixture) throws Exception {
        writeProof(fixture.root, fixture.installation, fixture.owner, Instant.now());
        var proof = new VerifiedNumberProof(fixture.root.resolve("issuer.der"), fixture.root.resolve("proof"));
        Nas114Hooks.install(ENABLED, new DailyQuota(fixture.directory, fixture.installation),
                fixture.owner, proof, new TestTransport());
        String number = new String(EXAMPLE);
        Object client = new Object();
        expect(false, Nas114Hooks.nasGate(true, new Object(), EXAMPLE, number));
        expect(false, Nas114Hooks.sipGate(true, client, number));
        expect(EXAMPLE, Nas114Hooks.outgoingNumber(number, client, new Object()));
        try {
            Nas114Hooks.bindSip(client, "rejected", number, List.of());
            throw new AssertionError("Missing INVITE failed open");
        } catch (IllegalStateException expected) {
            // Retry packets for the native dialog can arrive after the rejected first dispatch.
        }
        var tx = new Nas114Sip.Transaction("INVITE", 1, "branch");
        var rejected = new Nas114Sip.Message("rejected", true, 0, tx);
        var unrelated = new Nas114Sip.Message("unrelated", true, 0, tx);
        expect(List.of(unrelated), Nas114Hooks.outgoingActions(client, List.of(rejected, unrelated)));
        expect(List.of(unrelated), Nas114Hooks.outgoingActions(new Object(), List.of(unrelated)));
        expect(true, Nas114Hooks.nasGate(true, new Object(), EXAMPLE, new String(EXAMPLE)));
    }

    private static void verifyProof(Fixture fixture) throws Exception {
        Instant now = Instant.now();
        Path proofPath = fixture.root.resolve("proof");
        writeProof(fixture.root, fixture.installation, fixture.owner, now);
        var proof = new VerifiedNumberProof(fixture.root.resolve("issuer.der"), proofPath);
        require(proof.verificationExpiry(fixture.installation, fixture.owner, EXAMPLE, now).isPresent(),
                "valid signed proof rejected");
        expect(true, proof.verificationExpiry(fixture.installation, UUID.randomUUID(), EXAMPLE, now).isEmpty());
        expect(true, proof.verificationExpiry(UUID.randomUUID(), fixture.owner, EXAMPLE, now).isEmpty());
        expect(true, proof.verificationExpiry(fixture.installation, fixture.owner, OTHER_EXAMPLE, now).isEmpty());
        expect(true, proof.verificationExpiry(fixture.installation, fixture.owner, EXAMPLE, now.plusSeconds(601)).isEmpty());
        String original = Files.readString(proofPath);
        Files.writeString(proofPath, original.replace(EXAMPLE, OTHER_EXAMPLE));
        expect(true, proof.verificationExpiry(fixture.installation, fixture.owner, OTHER_EXAMPLE, now).isEmpty());
        Files.writeString(proofPath, original);
    }

    private static void testBoundCallAndTiming(Fixture fixture) throws Exception {
        Map<String, String> environment = new HashMap<>(ENABLED);
        environment.put("SIMHUB_CALL_MAX_DURATION", "2");
        var proof = new VerifiedNumberProof(fixture.root.resolve("issuer.der"), fixture.root.resolve("proof"));
        var transport = new TestTransport();
        Nas114Hooks.install(environment, new DailyQuota(fixture.directory, fixture.installation),
                fixture.owner, proof, transport);

        Object nasCall = new Object();
        String alternate = "00" + EXAMPLE.substring(1);
        String number = new String(alternate);
        Object client = new Object();
        Object engine = new Object();
        String callId = "synthetic-1";
        var invite = new Nas114Sip.Transaction("INVITE", 1, "invite");
        var inviteAction = new Nas114Sip.Message(callId, true, 0, invite);

        expect(true, Nas114Hooks.nasGate(true, nasCall, OTHER_EXAMPLE, OTHER_EXAMPLE));
        expect(true, Nas114Hooks.nasGate(true, nasCall, " " + alternate, number));
        expect(false, Nas114Hooks.nasGate(false, nasCall, alternate, number));
        expect(false, Nas114Hooks.nasGate(true, nasCall, alternate, number));
        expect(true, Nas114Hooks.sipGate(true, client, new String(number)));
        expect(false, Nas114Hooks.sipGate(true, client, number));
        expect(true, Nas114Hooks.sipGate(true, client, number));
        expect(EXAMPLE, Nas114Hooks.outgoingNumber(number, client, engine));

        Nas114Hooks.bindSip(client, callId, number, List.of(inviteAction));
        Nas114Hooks.outgoingActions(client, List.of(inviteAction, event(callId, CallSession.Event.RINGING)));
        Nas114Hooks.outgoingActions(new Object(), List.of(event(callId, CallSession.Event.CONNECTED)));
        expect(null, transport.requested.poll(100, TimeUnit.MILLISECONDS));
        Nas114Hooks.outgoingActions(client, List.of(event(callId, CallSession.Event.CONNECTED)));
        expect(null, transport.requested.poll(200, TimeUnit.MILLISECONDS));
        expect(callId, transport.requested.poll(5, TimeUnit.SECONDS));

        var bye = new Nas114Sip.Transaction("BYE", 2, "bye");
        var localEnd = event(callId, CallSession.Event.ENDED);
        Nas114Hooks.outgoingActions(client, List.of(new Nas114Sip.Message(callId, true, 0, bye), localEnd));
        expect(true, Nas114Hooks.nasGate(true, new Object(), alternate, new String(number)));
        Nas114Hooks.inbound(List.of(), new Object(), new Nas114Sip.Message(callId, false, 200, bye));
        var wrongBranch = new Nas114Sip.Transaction("BYE", 2, "another-branch");
        Nas114Hooks.inbound(List.of(), engine, new Nas114Sip.Message(callId, false, 200, wrongBranch));
        Nas114Hooks.inbound(List.of(), engine, new Nas114Sip.Message(callId, false, 481, bye));
        expect(true, Nas114Hooks.nasGate(true, new Object(), alternate, new String(number)));
        Nas114Hooks.inbound(List.of(), engine, new Nas114Sip.Message(callId, false, 200, bye));

        Object second = new Object();
        expect(false, Nas114Hooks.nasGate(true, second, alternate, new String(number)));
        Nas114Hooks.nasReturn("synthetic failure before SIP", second);
        Object third = new Object();
        expect(false, Nas114Hooks.nasGate(true, third, alternate, new String(number)));
        Nas114Hooks.nasReturn("synthetic failure before SIP", third);
        Object fourth = new Object();
        expect(false, Nas114Hooks.nasGate(true, fourth, alternate, new String(number)));
        Nas114Hooks.nasReturn("synthetic failure before SIP", fourth);
    }

    private static void checkLoadedAgent(boolean active, NasRelease release, List<String> destinations) throws Exception {
        String unlisted = destinations.contains(OTHER_EXAMPLE) ? UNLISTED_EXAMPLE : OTHER_EXAMPLE;
        expect(true, Nas114Hooks.nasGate(true, new Object(), unlisted, new String(unlisted)));
        if (active) {
            require(Nas114Hooks.class.getProtectionDomain().getCodeSource().getLocation().getPath()
                    .endsWith("simhub-call-allowlist-agent-" + release.version() + ".jar"),
                    "Smoke test did not load the packaged agent");
            checkNativeSipModel(release);
        }
        for (int index = 0; index < destinations.size(); index++) {
            String destination = destinations.get(index);
            String dialed = index == 1 ? "00" + destination.substring(1) : destination;
            String number = new String(dialed);
            expect(!active, Nas114Hooks.nasGate(true, new Object(), dialed, number));
            if (!active) continue;

            Object client = new Object();
            if (destinations.size() > 1) {
                String next = new String(destinations.get((index + 1) % destinations.size()));
                expect(true, Nas114Hooks.nasGate(true, new Object(), next, next));
                expect(true, Nas114Hooks.sipGate(true, client, next));
            }
            expect(false, Nas114Hooks.sipGate(true, client, number));
            expect(destination, Nas114Hooks.outgoingNumber(number, client, new Object()));
            Nas114Hooks.sipReturn(null, number);
        }
        System.out.println(active ? "PASS native class verification and adapter startup"
                                  : "PASS native adapter inactive");
    }

    private static void checkNativeSipModel(NasRelease release) throws Exception {
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        // Loading this class without linking its methods let the old SIP verifier error escape.
        Class.forName(release.sipEngineClass("P").replace('/', '.'), false, loader).getDeclaredMethods();
        Nas114Sip sip = new Nas114Sip(loader, release);
        Class<?> pair = Class.forName("kotlin.Pair", false, loader);
        var pairConstructor = pair.getConstructor(Object.class, Object.class);
        var headers = List.of(pairConstructor.newInstance("Call-ID", "native-fixture"),
                pairConstructor.newInstance("CSeq", "2 BYE"),
                pairConstructor.newInstance("Via", "SIP/2.0/TCP host.invalid;branch=z9hG4bK-test"));
        Class<?> packetType = Class.forName(release.imsClass("q").replace('/', '.'), false, loader);
        var constructor = packetType.getConstructor(boolean.class, String.class, String.class, int.class,
                String.class, List.class, byte[].class);
        Object response = constructor.newInstance(false, "", "", 200, "OK", headers, new byte[0]);
        expect(new Nas114Sip.Message("native-fixture", false, 200,
                new Nas114Sip.Transaction("BYE", 2, "z9hG4bK-test")), sip.read(response));
        var requestHeaders = List.of(pairConstructor.newInstance("Call-ID", "native-fixture"),
                pairConstructor.newInstance("CSeq", "1 CANCEL"),
                pairConstructor.newInstance("Via", "SIP/2.0/TCP host.invalid;branch=z9hG4bK-test"));
        Object request = constructor.newInstance(true, "CANCEL", "sip:fixture@host.invalid",
                0, "", requestHeaders, new byte[0]);
        checkInboundBridges(loader, release, packetType, request, response);

        Class<?> eventType = Class.forName(release.sipEngineClass("Q$a").replace('/', '.'), false, loader);
        Object connected = eventType.getConstructor(String.class).newInstance("native-fixture");
        Class<?> actionType = Class.forName(release.sipEngineClass("M$a").replace('/', '.'), false, loader);
        Object action = actionType.getConstructor(Class.forName(release.sipEngineClass("Q").replace('/', '.'), false, loader))
                .newInstance(connected);
        expect(event("native-fixture", CallSession.Event.CONNECTED), sip.event(action));
    }

    private static void checkInboundBridges(ClassLoader loader, NasRelease release, Class<?> packetType,
                                            Object request, Object response) throws Exception {
        Class<?> engine = Class.forName(release.sipEngineClass("P").replace('/', '.'), false, loader);
        Class<?> config = Class.forName(release.sipEngineClass("N").replace('/', '.'), false, loader);
        Class<?>[] parameterTypes = {String.class, int.class, String.class, String.class,
                String.class, String.class, List.class, List.class, List.class, boolean.class,
                boolean.class, boolean.class, boolean.class, List.class, boolean.class, boolean.class};
        Object[] arguments = {"127.0.0.1", 5060, "host.invalid", "fixture", "host.invalid", "fixture",
                List.of(), List.of(), List.of(), false, false, false, false, List.of(), false, false};
        if (release == NasRelease.V202) {
            // The two new optional configuration values both default to null.
            int originalLength = parameterTypes.length;
            parameterTypes = Arrays.copyOf(parameterTypes, originalLength + 2);
            parameterTypes[originalLength] = String.class;
            parameterTypes[originalLength + 1] = Class.forName(config.getName() + "$a", false, loader);
            arguments = Arrays.copyOf(arguments, parameterTypes.length);
        }
        Object settings = config.getConstructor(parameterTypes).newInstance(arguments);
        Class<?> function1 = Class.forName("kotlin.jvm.functions.Function1", false, loader);
        Class<?> function2 = Class.forName("kotlin.jvm.functions.Function2", false, loader);
        var rejectMedia = (java.lang.reflect.InvocationHandler) (proxy, method, args) -> {
            throw new AssertionError("Unmatched SIP fixture tried to process media");
        };
        Object one = Proxy.newProxyInstance(loader, new Class<?>[] { function1 }, rejectMedia);
        Object two = Proxy.newProxyInstance(loader, new Class<?>[] { function2 }, rejectMedia);
        Object sipEngine = engine.getConstructor(config, function2, function1, function1)
                .newInstance(settings, two, one, one);

        Class<?> client = Class.forName(release.imsClass("g").replace('/', '.'), false, loader);
        Class<?> route = Class.forName(release.imsClass("r").replace('/', '.'), false, loader);
        Object sipRoute = Class.forName(release.imsClass("r$a").replace('/', '.'), false, loader)
                .getConstructor(int.class).newInstance(5060);
        var requestBridge = client.getDeclaredMethod("simhubAllowlist$inbound", engine, packetType, route, double.class);
        var responseBridge = client.getDeclaredMethod("simhubAllowlist$inbound", engine, packetType, double.class);
        requestBridge.setAccessible(true);
        responseBridge.setAccessible(true);
        var originalRequest = engine.getMethod("a", packetType, route, double.class);
        var expectedRequest = (List<?>) originalRequest.invoke(sipEngine, request, sipRoute, 0.0);
        var actualRequest = (List<?>) requestBridge.invoke(null, sipEngine, request, sipRoute, 0.0);
        expect(expectedRequest.stream().map(Object::getClass).toList(),
                actualRequest.stream().map(Object::getClass).toList());

        var originalResponse = engine.getMethod("a", packetType, double.class);
        var expectedResponse = (List<?>) originalResponse.invoke(sipEngine, response, 0.0);
        expect(expectedResponse, responseBridge.invoke(null, sipEngine, response, 0.0));
    }

    private static void writeLaunchFixture(Path root) throws Exception {
        writeProof(root, INSTALLATION, OWNER, Instant.now());
        DailyQuota.initialize(root.resolve("state"), INSTALLATION, Clock.systemUTC());
        Files.writeString(root.resolve("personal-numbers"),
                EXAMPLE + ", 00" + OTHER_EXAMPLE.substring(1) + ", " + THIRD_EXAMPLE);
        Files.writeString(root.resolve("config"), """
                SIMHUB_CALL_ALLOWLIST_ENABLED=true
                SIMHUB_CALL_ALLOWLIST=%s
                SIMHUB_CALL_INSTALLATION_ID=%s
                SIMHUB_CALL_OWNER_ID=%s
                SIMHUB_CALL_STATE_DIR='%s'
                SIMHUB_CALL_VERIFICATION_KEY='%s'
                SIMHUB_CALL_VERIFICATION_PROOF='%s'
                """.formatted(EXAMPLE, INSTALLATION, OWNER, root.resolve("state"),
                              root.resolve("issuer.der"), root.resolve("proof")));
    }

    private static void writeMismatchedSample(Path path) throws Exception {
        String entry = NasRelease.NAS_DIAL + ".class";
        try (var source = ClassLoader.getSystemResourceAsStream(entry);
             var archive = new JarOutputStream(Files.newOutputStream(path))) {
            require(source != null, "Native JVM sample unavailable");
            archive.putNextEntry(new JarEntry(entry));
            source.transferTo(archive);
            archive.closeEntry();
        }
    }

    private static void writeRepackedSample(Path path, boolean changeCallClass) throws Exception {
        var resource = ClassLoader.getSystemResource(NasRelease.NAS_DIAL + ".class");
        require(resource != null, "Native JVM sample unavailable");
        var connection = (JarURLConnection) resource.openConnection();
        Path source = Path.of(connection.getJarFileURL().toURI());
        try (var original = new JarFile(source.toFile());
             var archive = new JarOutputStream(Files.newOutputStream(path))) {
            var entries = original.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                archive.putNextEntry(new JarEntry(entry.getName()));
                try (var input = original.getInputStream(entry)) {
                    if (changeCallClass && entry.getName().equals("cc/forserein/simhub/nas/f.class")) {
                        byte[] bytes = input.readAllBytes();
                        String marker = "\000\006SimHub";
                        int sourceName = new String(bytes, StandardCharsets.ISO_8859_1).lastIndexOf(marker);
                        require(sourceName >= 0, "Missing SourceFile name in NAS call fixture");
                        bytes[sourceName + marker.length() - 1] = 'x';
                        archive.write(bytes);
                    } else {
                        input.transferTo(archive);
                    }
                }
                archive.closeEntry();
            }
            archive.putNextEntry(new JarEntry("META-INF/agent-compatibility-fixture.txt"));
            archive.closeEntry();
        }
    }

    private static void writeProof(Path root, UUID installation, UUID owner, Instant now) throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.write(root.resolve("issuer.der"), key.getPublic().getEncoded());
        String body = """
                simhub-call-number-proof-v1
                %s
                %s
                %s
                %s
                %s
                """.formatted(installation, owner, EXAMPLE, now.minusSeconds(5), now.plusSeconds(600));
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(body.getBytes(StandardCharsets.US_ASCII));
        Files.writeString(root.resolve("proof"), body + Base64.getEncoder().encodeToString(signer.sign()) + "\n");
    }

    private static Nas114Sip.Event event(String id, CallSession.Event state) {
        return new Nas114Sip.Event(id, state);
    }

    private static final class TestTransport implements Nas114Hooks.Transport {
        private final LinkedBlockingQueue<String> requested = new LinkedBlockingQueue<>();

        @Override public Nas114Sip.Message packet(Object action) {
            return action instanceof Nas114Sip.Message message ? message : null;
        }

        @Override public String packetCallId(Object action) {
            Nas114Sip.Message message = packet(action);
            return message == null ? null : message.callId();
        }

        @Override public Nas114Sip.Event event(Object action) {
            return action instanceof Nas114Sip.Event event ? event : null;
        }

        @Override public Nas114Sip.Message read(Object packet) {
            return packet(packet);
        }

        @Override public void requestHangup(Object client, String callId, Runnable failed) {
            requested.add(callId);
        }
    }
}
