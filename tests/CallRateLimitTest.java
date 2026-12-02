package callpolicy;

import static callpolicy.CallAllowlist.Operation.VOICE;
import static callpolicy.CallAllowlist.Outcome.*;
import static callpolicy.CallPolicyTestSupport.*;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class CallRateLimitTest {
    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            probe(args);
            return;
        }
        attemptHistoryAndRollover();
        parallelRequests();
        processRestartAndLock();
        personalQuotaInitialization();
        storeErrors();
        System.out.println("PASS CallRateLimitTest");
    }

    private static void attemptHistoryAndRollover() throws Exception {
        try (var fixture = new Fixture()) {
            CallAllowlist policy = fixture.policy();
            CallAllowlist.Attempt first = fixture.attempt();
            var result = fixture.admit(policy, first);
            expect(APPROVED, result.outcome());
            expect(DUPLICATE_ATTEMPT, fixture.admit(fixture.policy(), first).outcome());
            expect(SESSION_BUSY, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            // An attempt that failed before connecting still has a recorded ID.
            expect(CallSession.State.ENDED, result.session().observe(first.id(), CallSession.Event.ENDED));
            expect(DUPLICATE_ATTEMPT, fixture.admit(fixture.policy(), first).outcome());

            for (int i = 0; i < 5; i++) complete(fixture, policy, fixture.attempt());
            for (String removedSetting : List.of("1", "invalid")) {
                var config = new HashMap<>(ENABLED);
                config.put("SIMHUB_CALL_DAILY_LIMIT", removedSetting);
                var legacyConfig = fixture.policy(config,
                        (scope, owner, number, at) -> Optional.of(at.plusSeconds(1)), ignored -> true);
                complete(fixture, legacyConfig, fixture.attempt());
            }

            fixture.clock.set(START.plusSeconds(1));
            expect(STALE_ATTEMPT, fixture.admit(fixture.policy(), first).outcome());
            complete(fixture, fixture.policy(), fixture.attempt());

            fixture.clock.set(START);
            expect(CLOCK_UNAVAILABLE, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            fixture.clock.set(START.plusMillis(1100));
            complete(fixture, fixture.policy(), fixture.attempt());
            fixture.clock.set(START.plusMillis(1050));
            expect(CLOCK_UNAVAILABLE, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
        }

        try (var fixture = new Fixture()) {
            CallAllowlist.Attempt previous = fixture.attempt();
            var active = fixture.admit(fixture.policy(), previous);
            fixture.clock.set(START.plusSeconds(1));
            expect(SESSION_BUSY, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            expect(CallSession.State.ENDED, active.session().observe(previous.id(), CallSession.Event.ENDED));
            complete(fixture, fixture.policy(), fixture.attempt());
        }
    }

    private static void parallelRequests() throws Exception {
        record Request(CallAllowlist.Attempt attempt, CallAllowlist.Admission admission) {}
        try (var fixture = new Fixture(); var threads = Executors.newFixedThreadPool(8)) {
            var release = new CountDownLatch(1);
            List<Future<Request>> results = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                results.add(threads.submit(() -> {
                    release.await();
                    CallAllowlist.Attempt attempt = fixture.attempt();
                    return new Request(attempt, fixture.admit(fixture.policy(), attempt));
                }));
            }
            release.countDown();
            Request approved = null;
            for (var result : results) {
                Request request = result.get(10, TimeUnit.SECONDS);
                if (request.admission().outcome() == APPROVED) {
                    require(approved == null, "More than one simultaneous call was admitted");
                    approved = request;
                } else {
                    expect(SESSION_BUSY, request.admission().outcome());
                }
            }
            require(approved != null, "No call was admitted");
            expect(CallSession.State.ENDED, approved.admission().session()
                    .observe(approved.attempt().id(), CallSession.Event.ENDED));
            complete(fixture, fixture.policy(), fixture.attempt());
        }
    }

    private static void processRestartAndLock() throws Exception {
        try (var fixture = new Fixture()) {
            try (var channel = FileChannel.open(fixture.directory.resolve("lock"), StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                require(lock.isValid(), "Failed to lock quota store");
                probeInFreshJvm(fixture, STORAGE_UNAVAILABLE);
            }
            CallAllowlist.Attempt attempt = fixture.attempt();
            var pending = fixture.admit(fixture.policy(), attempt);
            expect(APPROVED, pending.outcome());
            probeInFreshJvm(fixture, SESSION_BUSY);
            expect(CallSession.State.ENDED, pending.session().observe(attempt.id(), CallSession.Event.ENDED));
            complete(fixture, fixture.policy(), fixture.attempt());
            complete(fixture, fixture.policy(), fixture.attempt());
            probeInFreshJvm(fixture, APPROVED);
            probeInFreshJvm(fixture, SESSION_BUSY);
        }
        try (var fixture = new Fixture()) {
            // The first JVM exits while its approved attempt is still unconfirmed.
            probeInFreshJvm(fixture, APPROVED);
            probeInFreshJvm(fixture, SESSION_BUSY);
        }
    }

    private static void personalQuotaInitialization() throws Exception {
        try (var fixture = new Fixture()) {
            Path directory = fixture.root.resolve("personal-quota");
            DailyQuota first = DailyQuota.openPersonal(directory, fixture.clock);
            var attempt = fixture.attempt();
            expect(APPROVED, first.reserve(attempt, fixture.clock.instant()).outcome());
            first.confirmEnd(attempt);
            DailyQuota reopened = DailyQuota.openPersonal(directory, fixture.clock);
            expect(first.installation(), reopened.installation());
            var next = fixture.attempt();
            expect(APPROVED, reopened.reserve(next, fixture.clock.instant()).outcome());
            reopened.confirmEnd(next);

            Files.move(directory, fixture.root.resolve("previous-quota"));
            try {
                DailyQuota.openPersonal(directory, fixture.clock);
                throw new AssertionError("Personal quota recreated a missing ledger");
            } catch (IOException expected) {
                require(!Files.exists(directory), "Personal quota altered missing ledger");
            }

            DailyQuota legacy = new DailyQuota(fixture.directory, fixture.installation);
            var previous = fixture.attempt();
            expect(APPROVED, legacy.reserve(previous, fixture.clock.instant()).outcome());
            legacy.confirmEnd(previous);
            DailyQuota migrated = DailyQuota.openPersonal(fixture.directory, fixture.clock);
            expect(fixture.installation, migrated.installation());
            var afterMigration = fixture.attempt();
            expect(APPROVED, migrated.reserve(afterMigration, fixture.clock.instant()).outcome());
            migrated.confirmEnd(afterMigration);
        }
    }

    private static void storeErrors() throws Exception {
        try (var fixture = new Fixture()) {
            Path state = fixture.directory.resolve("state");
            String saved = Files.readString(state);
            String changed = (saved.startsWith("0") ? "1" : "0") + saved.substring(1);
            Files.writeString(state, changed);
            expect(STORAGE_UNAVAILABLE, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            Files.delete(state);
            expect(STORAGE_UNAVAILABLE, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            require(!Files.exists(state), "Admission silently initialized missing state");
            try {
                DailyQuota.initialize(fixture.directory, fixture.installation, fixture.clock);
                throw new AssertionError("Initialize silently reset a preexisting store");
            } catch (IOException expected) {
                require(!Files.exists(state), "Initialize modified a preexisting store");
            }
        }
    }

    private static void complete(Fixture fixture, CallAllowlist policy, CallAllowlist.Attempt attempt) {
        var result = fixture.admit(policy, attempt);
        expect(APPROVED, result.outcome());
        expect(CallSession.State.ENDED, result.session().observe(attempt.id(), CallSession.Event.ENDED));
    }

    private static void probeInFreshJvm(Fixture fixture, CallAllowlist.Outcome outcome) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                CallRateLimitTest.class.getName(), fixture.directory.toString(), fixture.installation.toString(),
                fixture.clock.instant().toString(), outcome.name()).inheritIO().start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Independent JVM quota check timed out");
        }
        expect(0, process.exitValue());
    }

    private static void probe(String[] args) {
        Clock clock = Clock.fixed(Instant.parse(args[2]), ZoneOffset.UTC);
        var policy = new CallAllowlist(ENABLED, new DailyQuota(Path.of(args[0]), UUID.fromString(args[1])),
                (scope, user, number, at) -> Optional.of(at.plusSeconds(1)), clock,
                () -> 0, ignored -> true, System.out);
        var attempt = new CallAllowlist.Attempt(UUID.randomUUID(), CallAllowlist.utcDay(clock.instant()));
        expect(CallAllowlist.Outcome.valueOf(args[3]),
                policy.admit(VOICE, UUID.randomUUID(), EXAMPLE, attempt).outcome());
    }
}
