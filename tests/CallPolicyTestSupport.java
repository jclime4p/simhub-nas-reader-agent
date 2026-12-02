package callpolicy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

final class CallPolicyTestSupport {
    static final String EXAMPLE = "+86130" + "0".repeat(8);
    static final String OTHER_EXAMPLE = EXAMPLE.substring(0, EXAMPLE.length() - 1) + "9";
    static final String THIRD_EXAMPLE = EXAMPLE.substring(0, EXAMPLE.length() - 1) + "8";
    static final String UNLISTED_EXAMPLE = EXAMPLE.substring(0, EXAMPLE.length() - 1) + "7";
    static final Instant START = Instant.parse("2026-11-30T23:59:59Z");
    static final Map<String, String> ENABLED = Map.of(
            "SIMHUB_CALL_ALLOWLIST_ENABLED", "true", "SIMHUB_CALL_ALLOWLIST", EXAMPLE);

    private CallPolicyTestSupport() {}

    static void expect(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("Unexpected result (values omitted)");
        }
    }

    static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    static final class Fixture implements AutoCloseable {
        final Path root;
        final Path directory;
        final UUID installation = UUID.randomUUID();
        final UUID owner = UUID.randomUUID();
        final MutableClock clock = new MutableClock(START);
        final AtomicLong nanos = new AtomicLong();
        final ByteArrayOutputStream messages = new ByteArrayOutputStream();
        final PrintStream audit = new PrintStream(messages, true, StandardCharsets.UTF_8);

        Fixture() throws IOException {
            root = Files.createTempDirectory("simhub-callpolicy-test-");
            directory = root.resolve("quota");
            DailyQuota.initialize(directory, installation, clock);
        }

        CallAllowlist policy() {
            return policy(ENABLED, (scope, user, number, at) -> Optional.of(at.plusSeconds(10)),
                          ignored -> true);
        }

        CallAllowlist policy(Map<String, String> config, CallAllowlist.OwnershipVerifier verifier,
                             CallSession.Hangup hangup) {
            return new CallAllowlist(config, new DailyQuota(directory, installation), verifier,
                    clock.withZone(ZoneId.of("Asia/Shanghai")), nanos::get, hangup, audit);
        }

        CallAllowlist.Attempt attempt() {
            return new CallAllowlist.Attempt(UUID.randomUUID(), CallAllowlist.utcDay(clock.instant()));
        }

        CallAllowlist.Admission admit(CallAllowlist policy, CallAllowlist.Attempt attempt) {
            return policy.admit(CallAllowlist.Operation.VOICE, owner, EXAMPLE, attempt);
        }

        String messages() {
            return messages.toString(StandardCharsets.UTF_8);
        }

        @Override public void close() throws IOException {
            audit.close();
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> time;
        private final ZoneId zone;

        MutableClock(Instant start) {
            this(new AtomicReference<>(start), ZoneOffset.UTC);
        }

        private MutableClock(AtomicReference<Instant> time, ZoneId zone) {
            this.time = time;
            this.zone = zone;
        }

        void set(Instant value) {
            time.set(value);
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(time, zone); }
        @Override public Instant instant() { return time.get(); }
    }
}
