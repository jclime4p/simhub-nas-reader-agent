package callpolicy;

import java.io.IOException;
import java.io.PrintStream;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Admission policy shared by the adapter and offline tests. */
public final class CallAllowlist {
    static final String PROOF_KEY = "SIMHUB_CALL_VERIFICATION_KEY";
    static final String PROOF_FILE = "SIMHUB_CALL_VERIFICATION_PROOF";
    static final String INSTALLATION_ID = "SIMHUB_CALL_INSTALLATION_ID";
    static final String OWNER_ID = "SIMHUB_CALL_OWNER_ID";

    public enum Operation { VOICE, EMERGENCY, SMS, USSD, SIM, OTHER }

    public enum Outcome {
        ORIGINAL_POLICY, INVALID_CONFIGURATION, UNVERIFIED, STALE_ATTEMPT, DUPLICATE_ATTEMPT,
        SESSION_BUSY, CLOCK_UNAVAILABLE, STORAGE_UNAVAILABLE, APPROVED
    }

    /** The caller must retain both fields when retrying the same attempt. */
    public record Attempt(UUID id, LocalDate utcDay) {
        public Attempt {
            Objects.requireNonNull(id, "attempt id");
            Objects.requireNonNull(utcDay, "attempt UTC date");
        }
    }

    public record Admission(Outcome outcome, CallSession session) {}

    @FunctionalInterface
    public interface OwnershipVerifier {
        /** Returns the expiry of an active, unrevoked verification for this exact binding. */
        Optional<Instant> verificationExpiry(UUID installation, UUID owner, String normalizedNumber, Instant at);
    }

    record Configuration(Set<String> destinations, Duration duration) {
        static Configuration parse(Map<String, String> environment) {
            String input = environment.getOrDefault("SIMHUB_CALL_ALLOWLIST", "");
            boolean signed = signedProofConfigured(environment);
            String enabled = environment.getOrDefault("SIMHUB_CALL_ALLOWLIST_ENABLED",
                    !signed && !"".equals(input) ? "true" : "false");
            if ("false".equals(enabled)) return new Configuration(Set.of(), Duration.ofSeconds(60));
            if (!"true".equals(enabled)) throw new IllegalArgumentException("invalid switch");

            int seconds = positiveInteger(environment.getOrDefault("SIMHUB_CALL_MAX_DURATION", "60"));
            return new Configuration(parseDestinations(input, signed ? 1 : 3), Duration.ofSeconds(seconds));
        }

        private static Set<String> parseDestinations(String input, int maximum) {
            if (input == null) throw new IllegalArgumentException("invalid destination list");
            if (input.isEmpty()) return Set.of();
            String[] entries = input.split(",", -1);
            if (entries.length > maximum) throw new IllegalArgumentException("too many destinations");
            Set<String> destinations = new HashSet<>();
            for (String entry : entries) {
                String number = PhoneNumber.normalize(entry.strip());
                if (number == null || !destinations.add(number)) {
                    throw new IllegalArgumentException("invalid or duplicate destination");
                }
            }
            return Set.copyOf(destinations);
        }

        private static int positiveInteger(String input) {
            if (input == null || input.isEmpty() || !input.chars().allMatch(PhoneNumber::asciiDigit)) {
                throw new IllegalArgumentException("invalid numeric setting");
            }
            int value = Integer.parseInt(input);
            if (value <= 0) throw new IllegalArgumentException("invalid numeric setting");
            return value;
        }
    }

    static boolean signedProofConfigured(Map<String, String> environment) {
        return environment.containsKey(PROOF_KEY) || environment.containsKey(PROOF_FILE)
                || environment.containsKey(INSTALLATION_ID) || environment.containsKey(OWNER_ID);
    }

    private final Configuration config;
    private final DailyQuota quota;
    private final OwnershipVerifier verifier;
    private final Clock wallClock;
    private final LongSupplier monotonicNanos;
    private final CallSession.Hangup hangup;
    private final PrintStream audit;

    public CallAllowlist(Map<String, String> environment, DailyQuota quota, OwnershipVerifier verifier,
                         Clock wallClock, LongSupplier monotonicNanos, CallSession.Hangup hangup,
                         PrintStream audit) {
        this.quota = Objects.requireNonNull(quota);
        this.verifier = Objects.requireNonNull(verifier);
        this.wallClock = Objects.requireNonNull(wallClock);
        this.monotonicNanos = Objects.requireNonNull(monotonicNanos);
        this.hangup = Objects.requireNonNull(hangup);
        this.audit = Objects.requireNonNull(audit);

        Configuration parsed;
        try {
            parsed = Configuration.parse(environment);
        } catch (IllegalArgumentException e) {
            parsed = null;
        }
        config = parsed;
        log("enabled=" + (config != null && !config.destinations().isEmpty())
                + " settings=" + (config == null ? "invalid" : "valid"));
    }

    public Admission admit(Operation operation, UUID owner, String number, Attempt attempt) {
        if (operation != Operation.VOICE) return decision(Outcome.ORIGINAL_POLICY);
        if (config == null) return decision(Outcome.INVALID_CONFIGURATION);
        String destination = PhoneNumber.normalize(number);
        if (destination == null || !config.destinations().contains(destination)) {
            return decision(Outcome.ORIGINAL_POLICY);
        }
        if (attempt == null) return decision(Outcome.STALE_ATTEMPT);

        Instant checkedAt;
        try {
            checkedAt = wallClock.instant();
            if (!attempt.utcDay().equals(utcDay(checkedAt))) return decision(Outcome.STALE_ATTEMPT);
        } catch (RuntimeException e) {
            return decision(Outcome.CLOCK_UNAVAILABLE);
        }

        Optional<Instant> expiry;
        try {
            if (owner == null) return decision(Outcome.UNVERIFIED);
            expiry = verifier.verificationExpiry(quota.installation(), owner, destination, checkedAt);
            if (expiry.isEmpty()) return decision(Outcome.UNVERIFIED);
        } catch (RuntimeException e) {
            return decision(Outcome.UNVERIFIED);
        }

        Instant now;
        try {
            now = wallClock.instant();
            if (now.isBefore(checkedAt)) return decision(Outcome.CLOCK_UNAVAILABLE);
            if (!attempt.utcDay().equals(utcDay(now))) return decision(Outcome.STALE_ATTEMPT);
            if (!now.isBefore(expiry.orElseThrow())) return decision(Outcome.UNVERIFIED);
        } catch (RuntimeException e) {
            return decision(Outcome.CLOCK_UNAVAILABLE);
        }

        DailyQuota.Reservation reservation;
        try {
            reservation = quota.reserve(attempt, now);
        } catch (DateTimeException e) {
            return decision(Outcome.CLOCK_UNAVAILABLE);
        } catch (IOException | RuntimeException e) {
            return decision(Outcome.STORAGE_UNAVAILABLE);
        }

        log("outcome=" + reservation.outcome() + " used=" + reservation.used());
        CallSession session = null;
        if (reservation.outcome() == Outcome.APPROVED) {
            session = new CallSession(attempt, quota, config.duration(), monotonicNanos, hangup, this::log);
        }
        return new Admission(reservation.outcome(), session);
    }

    static LocalDate utcDay(Instant at) {
        return LocalDate.ofInstant(at, ZoneOffset.UTC);
    }

    Configuration activeConfiguration() {
        if (config == null || config.destinations().isEmpty()) {
            throw new IllegalArgumentException("no active allowlist configuration");
        }
        return config;
    }

    private Admission decision(Outcome outcome) {
        log("outcome=" + outcome);
        return new Admission(outcome, null);
    }

    private void log(String details) {
        audit.println("[simhub-call-allowlist] " + details);
    }
}
