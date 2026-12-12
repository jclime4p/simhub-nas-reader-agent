package callpolicy;

import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.net.JarURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class SimHubCallAllowlistAgent {
    private SimHubCallAllowlistAgent() {}

    public static void premain(String arguments, Instrumentation instrumentation) {
        Map<String, String> environment = System.getenv();

        Nas114Transformer transformer = null;
        try {
            Set<String> destinations = CallAllowlist.Configuration.parse(environment).destinations();
            if (destinations.isEmpty()) return;

            ClassLoader loader = ClassLoader.getSystemClassLoader();
            Path app = locateSample(loader);
            NasRelease release = NasRelease.forFingerprint(fingerprint(app));
            boolean compatibilityMatch = release == null;
            if (compatibilityMatch) release = NasRelease.forCompatibleClasses(app, loader);
            if (release == null) {
                log("application and call class fingerprints unmatched. Original policy active");
                return;
            }

            transformer = new Nas114Transformer(loader, app, release);
            instrumentation.addTransformer(transformer);
            var targets = new ArrayList<Class<?>>();
            for (String internalName : release.targetClasses().keySet()) {
                targets.add(Class.forName(internalName.replace('/', '.'), false, loader));
            }
            if (!transformer.complete()) {
                log("required classes unavailable; original policy active");
                return;
            }
            // Reading the method tables triggers linkage without running the application's initializer.
            for (Class<?> target : targets) target.getDeclaredMethods();

            install(environment, destinations, new Nas114Sip(loader, release));
            log((compatibilityMatch ? "compatible " : "") + release.version() + " adapter initialized");
        } catch (Exception | LinkageError e) {
            // Paths, configured numbers and application exception texts may contain private data.
            log("adapter initialization failed; original policy active");
        } finally {
            if (transformer != null) instrumentation.removeTransformer(transformer);
        }
    }

    private static void install(Map<String, String> environment, Set<String> destinations, Nas114Sip sip)
            throws Exception {
        if (CallAllowlist.signedProofConfigured(environment)) {
            UUID installation = UUID.fromString(required(environment, CallAllowlist.INSTALLATION_ID));
            UUID owner = UUID.fromString(required(environment, CallAllowlist.OWNER_ID));
            DailyQuota quota = new DailyQuota(Path.of(required(environment, "SIMHUB_CALL_STATE_DIR")), installation);
            VerifiedNumberProof proof = new VerifiedNumberProof(
                    Path.of(required(environment, CallAllowlist.PROOF_KEY)),
                    Path.of(required(environment, CallAllowlist.PROOF_FILE)));
            quota.verifyAvailable();
            Nas114Hooks.install(environment, quota, owner, proof, sip);
            log("mode=signed_proof");
            return;
        }

        Path directory = environment.containsKey("SIMHUB_CALL_STATE_DIR")
                ? Path.of(required(environment, "SIMHUB_CALL_STATE_DIR"))
                : Path.of(environment.getOrDefault("SIMHUB_DATA", "/data")).resolve("call-allowlist");
        if (!directory.isAbsolute()) throw new IllegalArgumentException("absolute quota path required");
        DailyQuota quota = DailyQuota.openPersonal(directory, Clock.systemUTC());
        UUID installation = quota.installation();
        // Personal mode trusts the destinations declared in the administrator's Docker configuration.
        Nas114Hooks.install(environment, quota, installation, (scope, owner, number, at) ->
                installation.equals(scope) && installation.equals(owner) && number != null && destinations.contains(number)
                        ? Optional.of(Instant.MAX) : Optional.empty(), sip);
        log("mode=personal_yaml");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !"--init-quota".equals(args[0])) {
            System.out.println("Usage: java -jar <allowlist-agent.jar> --init-quota <new-directory> <installation-uuid>");
            return;
        }
        DailyQuota.initialize(Path.of(args[1]), UUID.fromString(args[2]), Clock.systemUTC());
        log("quota initialized");
    }

    private static Path locateSample(ClassLoader loader) throws Exception {
        var resource = loader.getResource(NasRelease.NAS_DIAL + ".class");
        if (resource == null || !(resource.openConnection() instanceof JarURLConnection jar)) {
            throw new IllegalArgumentException("SIMHub NAS JAR unavailable");
        }
        return Path.of(jar.getJarFileURL().toURI()).toRealPath();
    }

    private static String fingerprint(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String required(Map<String, String> environment, String key) {
        String value = environment.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing allowlist configuration");
        return value;
    }

    private static void log(String message) {
        System.err.println("[simhub-call-allowlist] " + message);
    }
}
