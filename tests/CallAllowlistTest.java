package callpolicy;

import static callpolicy.CallAllowlist.Operation.VOICE;
import static callpolicy.CallAllowlist.Outcome.*;
import static callpolicy.CallPolicyTestSupport.*;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CallAllowlistTest {
    public static void main(String[] args) throws Exception {
        configurationAndScope();
        personalConfiguration();
        verificationAndPrivacy();
        verificationAcrossTimeChanges();
        System.out.println("PASS CallAllowlistTest");
    }

    private static void personalConfiguration() {
        expect(Set.of(EXAMPLE), CallAllowlist.Configuration.parse(
                Map.of("SIMHUB_CALL_ALLOWLIST", EXAMPLE)).destinations());
        expect(Set.of(EXAMPLE), CallAllowlist.Configuration.parse(
                Map.of("SIMHUB_CALL_ALLOWLIST", "00" + EXAMPLE.substring(1))).destinations());
        expect(Set.of(EXAMPLE, OTHER_EXAMPLE, THIRD_EXAMPLE), CallAllowlist.Configuration.parse(
                Map.of("SIMHUB_CALL_ALLOWLIST", EXAMPLE + ", 00" + OTHER_EXAMPLE.substring(1)
                        + ", " + THIRD_EXAMPLE)).destinations());
        expect(Set.of(), CallAllowlist.Configuration.parse(
                Map.of("SIMHUB_CALL_ALLOWLIST", EXAMPLE, "SIMHUB_CALL_ALLOWLIST_ENABLED", "false")).destinations());
        expect(Set.of(), CallAllowlist.Configuration.parse(
                Map.of("SIMHUB_CALL_ALLOWLIST", EXAMPLE, CallAllowlist.PROOF_KEY, "")).destinations());
        require(CallAllowlist.signedProofConfigured(Map.of(CallAllowlist.OWNER_ID, "")),
                "Legacy signed deployment should require complete credentials");
    }

    private static void configurationAndScope() throws Exception {
        try (var fixture = new Fixture()) {
            CallAllowlist.OwnershipVerifier unexpected = (scope, user, number, at) -> {
                throw new AssertionError("Verifier must not be called before the scope check");
            };
            for (Map<String, String> config : java.util.List.of(
                    Map.<String, String>of(), Map.of("SIMHUB_CALL_ALLOWLIST_ENABLED", "true"))) {
                expect(ORIGINAL_POLICY, fixture.admit(fixture.policy(config, unexpected, ignored -> true),
                                                      fixture.attempt()).outcome());
            }

            String[][] invalid = {
                {"SIMHUB_CALL_ALLOWLIST_ENABLED", "yes"},
                {"SIMHUB_CALL_ALLOWLIST", "+86"},
                {"SIMHUB_CALL_ALLOWLIST", "+8613*"},
                {"SIMHUB_CALL_ALLOWLIST", "+8613[0-9]+"},
                {"SIMHUB_CALL_ALLOWLIST", String.join(",", EXAMPLE, OTHER_EXAMPLE, THIRD_EXAMPLE, UNLISTED_EXAMPLE)},
                {"SIMHUB_CALL_ALLOWLIST", EXAMPLE + ",00" + EXAMPLE.substring(1)},
                {"SIMHUB_CALL_ALLOWLIST", EXAMPLE + ",,+86"},
                {"SIMHUB_CALL_ALLOWLIST", EXAMPLE + ","},
                {"SIMHUB_CALL_ALLOWLIST", EXAMPLE + ",+86"},
                {"SIMHUB_CALL_MAX_DURATION", "-1"},
                {"SIMHUB_CALL_MAX_DURATION", " 60"},
                {"SIMHUB_CALL_MAX_DURATION", ""}
            };
            for (String[] entry : invalid) {
                Map<String, String> config = new HashMap<>(ENABLED);
                config.put(entry[0], entry[1]);
                CallAllowlist policy = fixture.policy(config, unexpected, ignored -> true);
                expect(INVALID_CONFIGURATION, fixture.admit(policy, fixture.attempt()).outcome());
                expect(ORIGINAL_POLICY, policy.admit(CallAllowlist.Operation.SMS, fixture.owner,
                        EXAMPLE, fixture.attempt()).outcome());
            }

            var signed = new HashMap<>(ENABLED);
            signed.put(CallAllowlist.PROOF_KEY, "issuer.der");
            signed.put("SIMHUB_CALL_ALLOWLIST", EXAMPLE + "," + OTHER_EXAMPLE);
            expect(INVALID_CONFIGURATION, fixture.admit(
                    fixture.policy(signed, unexpected, ignored -> true), fixture.attempt()).outcome());

            CallAllowlist policy = fixture.policy(ENABLED, unexpected, ignored -> true);
            for (CallAllowlist.Operation operation : CallAllowlist.Operation.values()) {
                if (operation != VOICE) {
                    expect(ORIGINAL_POLICY, policy.admit(operation, fixture.owner, EXAMPLE, fixture.attempt()).outcome());
                }
            }
            for (String destination : new String[] {OTHER_EXAMPLE, "+86", "110", EXAMPLE + "*"}) {
                expect(ORIGINAL_POLICY, policy.admit(VOICE, fixture.owner, destination, fixture.attempt()).outcome());
            }
        }
    }

    private static void verificationAndPrivacy() throws Exception {
        try (var fixture = new Fixture()) {
            AtomicBoolean revoked = new AtomicBoolean();
            CallAllowlist policy = fixture.policy(ENABLED, (scope, user, number, at) -> {
                expect(fixture.installation, scope);
                expect(EXAMPLE, number);
                return !revoked.get() && fixture.owner.equals(user) ? Optional.of(at.plusSeconds(1)) : Optional.empty();
            }, ignored -> true);
            expect(UNVERIFIED, policy.admit(VOICE, UUID.randomUUID(), EXAMPLE, fixture.attempt()).outcome());
            expect(UNVERIFIED, policy.admit(VOICE, null, EXAMPLE, fixture.attempt()).outcome());

            CallAllowlist.Attempt attempt = fixture.attempt();
            var admitted = policy.admit(VOICE, fixture.owner, "00" + EXAMPLE.substring(1), attempt);
            expect(APPROVED, admitted.outcome());
            expect(CallSession.State.ENDED, admitted.session().observe(attempt.id(), CallSession.Event.ENDED));
            revoked.set(true);
            expect(UNVERIFIED, fixture.admit(policy, fixture.attempt()).outcome());

            CallAllowlist unavailable = fixture.policy(ENABLED, (scope, user, number, at) -> {
                throw new IllegalStateException(number);
            }, ignored -> true);
            expect(UNVERIFIED, fixture.admit(unavailable, fixture.attempt()).outcome());
            String output = fixture.messages();
            require(output.contains("[simhub-call-allowlist] enabled=true"), "Enabled state is missing from audit");
            require(output.contains("outcome=APPROVED used=1"), "Quota is missing from audit");
            require(output.contains("outcome=UNVERIFIED"), "Rejected decision is missing from audit");
            require(!output.contains(EXAMPLE) && !output.contains(fixture.owner.toString())
                    && !output.contains(attempt.id().toString()), "Audit contains private inputs");
        }
    }

    private static void verificationAcrossTimeChanges() throws Exception {
        try (var fixture = new Fixture()) {
            var expired = fixture.policy(ENABLED, (scope, user, number, at) -> Optional.of(at), ignored -> true);
            expect(UNVERIFIED, fixture.admit(expired, fixture.attempt()).outcome());

            var expiryDuringVerification = fixture.policy(ENABLED, (scope, user, number, at) -> {
                fixture.clock.set(at.plusMillis(500));
                return Optional.of(at.plusMillis(500));
            }, ignored -> true);
            expect(UNVERIFIED, fixture.admit(expiryDuringVerification, fixture.attempt()).outcome());

            var dayChange = fixture.policy(ENABLED, (scope, user, number, at) -> {
                fixture.clock.set(at.plusSeconds(1));
                return Optional.of(at.plusSeconds(10));
            }, ignored -> true);
            expect(STALE_ATTEMPT, fixture.admit(dayChange, fixture.attempt()).outcome());
            expect(APPROVED, fixture.admit(fixture.policy(), fixture.attempt()).outcome());
        }
    }
}
