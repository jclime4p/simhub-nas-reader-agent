package callpolicy;

import static callpolicy.CallAllowlist.Outcome.*;
import static callpolicy.CallPolicyTestSupport.*;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class CallDurationTest {
    public static void main(String[] args) throws Exception {
        deadlineAndStaleEvents();
        unconfirmedEndAndRecovery();
        configuredDurationAndClockFault();
        System.out.println("PASS CallDurationTest");
    }

    private static void deadlineAndStaleEvents() throws Exception {
        try (var fixture = new Fixture()) {
            List<UUID> requests = new ArrayList<>();
            CallAllowlist policy = fixture.policy(ENABLED, (scope, owner, number, at) -> Optional.of(at.plusSeconds(1)),
                                                 requests::add);
            CallAllowlist.Attempt first = fixture.attempt();
            CallSession session = start(fixture, policy, first);
            expect(CallSession.State.DIALING, session.observe(first.id(), CallSession.Event.DIALING));
            expect(CallSession.State.RINGING, session.observe(first.id(), CallSession.Event.RINGING));

            fixture.nanos.set(SECONDS.toNanos(90));
            expect(CallSession.State.RINGING, session.tick(first.id()));
            expect(List.of(), requests);
            expect(CallSession.State.CONNECTED, session.observe(first.id(), CallSession.Event.CONNECTED));
            fixture.nanos.addAndGet(SECONDS.toNanos(60) - 1);
            expect(CallSession.State.CONNECTED, session.observe(first.id(), CallSession.Event.CONNECTED));
            expect(CallSession.State.CONNECTED, session.observe(first.id(), CallSession.Event.DIALING));
            expect(CallSession.State.CONNECTED, session.tick(first.id()));

            fixture.nanos.incrementAndGet();
            expect(CallSession.State.END_REQUESTED, session.tick(first.id()));
            expect(CallSession.State.END_REQUESTED, session.tick(first.id()));
            expect(List.of(first.id()), requests);
            expect(SESSION_BUSY, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            expect(CallSession.State.END_REQUESTED, session.observe(UUID.randomUUID(), CallSession.Event.ENDED));
            expect(CallSession.State.ENDED, session.observe(first.id(), CallSession.Event.ENDED));

            CallAllowlist.Attempt second = fixture.attempt();
            CallSession next = start(fixture, policy, second);
            expect(CallSession.State.CONNECTED, next.observe(second.id(), CallSession.Event.CONNECTED));
            fixture.nanos.addAndGet(SECONDS.toNanos(61));
            expect(CallSession.State.CONNECTED, next.tick(first.id()));
            expect(CallSession.State.CONNECTED, next.observe(first.id(), CallSession.Event.ENDED));
            expect(CallSession.State.ENDED, next.observe(second.id(), CallSession.Event.ENDED));
            expect(CallSession.State.ENDED, next.tick(second.id()));
            expect(List.of(first.id()), requests);
        }
    }

    private static void unconfirmedEndAndRecovery() throws Exception {
        try (var fixture = new Fixture()) {
            List<UUID> requests = new ArrayList<>();
            CallAllowlist policy = fixture.policy(ENABLED, (scope, owner, number, at) -> Optional.of(at.plusSeconds(1)),
                    id -> {
                        requests.add(id);
                        throw new IllegalStateException(EXAMPLE);
                    });
            CallAllowlist.Attempt attempt = fixture.attempt();
            CallSession session = start(fixture, policy, attempt);
            expect(CallSession.State.DIALING, session.observe(attempt.id(), CallSession.Event.DIALING));
            expect(CallSession.State.END_UNCONFIRMED, session.observe(attempt.id(), CallSession.Event.EVENT_STREAM_LOST));
            expect(CallSession.State.END_UNCONFIRMED, session.observe(attempt.id(), CallSession.Event.EVENT_STREAM_LOST));
            expect(CallSession.State.END_UNCONFIRMED, session.observe(attempt.id(), CallSession.Event.CONNECTED));
            expect(List.of(attempt.id()), requests);
            expect(SESSION_BUSY, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            expect(CallSession.State.ENDED, session.observe(attempt.id(), CallSession.Event.ENDED));
            expect(APPROVED, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            require(!fixture.messages().contains(EXAMPLE), "Hangup exception leaked test data");
        }

        try (var fixture = new Fixture()) {
            var attempt = fixture.attempt();
            var session = start(fixture, fixture.policy(), attempt);
            var state = fixture.directory.resolve("state");
            byte[] snapshot = java.nio.file.Files.readAllBytes(state);
            java.nio.file.Files.writeString(state, "invalid");
            expect(CallSession.State.END_UNCONFIRMED, session.observe(attempt.id(), CallSession.Event.ENDED));
            expect(STORAGE_UNAVAILABLE, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
            java.nio.file.Files.write(state, snapshot);
            expect(CallSession.State.ENDED, session.observe(attempt.id(), CallSession.Event.ENDED));
        }
    }

    private static void configuredDurationAndClockFault() throws Exception {
        try (var fixture = new Fixture()) {
            var config = new HashMap<>(ENABLED);
            config.put("SIMHUB_CALL_MAX_DURATION", "2");
            var policy = fixture.policy(config, (scope, owner, number, at) -> Optional.of(at.plusSeconds(1)),
                    ignored -> false);
            CallAllowlist.Attempt first = fixture.attempt();
            var session = start(fixture, policy, first);
            session.observe(first.id(), CallSession.Event.CONNECTED);
            fixture.nanos.set(SECONDS.toNanos(1));
            expect(CallSession.State.CONNECTED, session.tick(first.id()));
            fixture.nanos.set(SECONDS.toNanos(2));
            expect(CallSession.State.END_UNCONFIRMED, session.tick(first.id()));
            expect(CallSession.State.ENDED, session.observe(first.id(), CallSession.Event.ENDED));

            CallAllowlist.Attempt second = fixture.attempt();
            session = start(fixture, policy, second);
            session.observe(second.id(), CallSession.Event.CONNECTED);
            fixture.nanos.decrementAndGet();
            expect(CallSession.State.END_UNCONFIRMED, session.tick(second.id()));
            expect(CallSession.State.ENDED, session.observe(second.id(), CallSession.Event.ENDED));
        }
    }

    private static CallSession start(Fixture fixture, CallAllowlist policy, CallAllowlist.Attempt attempt) {
        var admitted = fixture.admit(policy, attempt);
        expect(APPROVED, admitted.outcome());
        return admitted.session();
    }
}
