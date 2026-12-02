package callpolicy;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Session state driven by call events and monotonic clock ticks. */
public final class CallSession {
    public enum Event { DIALING, RINGING, CONNECTED, ENDED, EVENT_STREAM_LOST }

    public enum State {
        RESERVED, DIALING, RINGING, CONNECTED, END_REQUESTED, END_UNCONFIRMED, ENDED
    }

    @FunctionalInterface
    public interface Hangup {
        /** Reports acceptance of the request. Completion arrives as a separate event. */
        boolean request(UUID attemptId);
    }

    private final CallAllowlist.Attempt attempt;
    private final DailyQuota quota;
    private final long durationNanos;
    private final LongSupplier monotonicNanos;
    private final Hangup hangup;
    private final Consumer<String> audit;
    private State state = State.RESERVED;
    private long connectedAt;

    CallSession(CallAllowlist.Attempt attempt, DailyQuota quota, Duration duration,
                LongSupplier monotonicNanos, Hangup hangup, Consumer<String> audit) {
        this.attempt = attempt;
        this.quota = quota;
        this.durationNanos = duration.toNanos();
        this.monotonicNanos = monotonicNanos;
        this.hangup = hangup;
        this.audit = audit;
    }

    public synchronized State observe(UUID attemptId, Event event) {
        if (!attempt.id().equals(attemptId) || state == State.ENDED) return state;

        switch (event) {
            case DIALING -> {
                if (state == State.RESERVED) setState(State.DIALING);
            }
            case RINGING -> {
                if (state == State.RESERVED || state == State.DIALING) setState(State.RINGING);
            }
            case CONNECTED -> {
                if (state == State.RESERVED || state == State.DIALING || state == State.RINGING) {
                    try {
                        connectedAt = monotonicNanos.getAsLong();
                        setState(State.CONNECTED);
                    } catch (RuntimeException e) {
                        requestEnd();
                    }
                }
            }
            case ENDED -> confirmEnd();
            case EVENT_STREAM_LOST -> {
                if (state != State.END_REQUESTED && state != State.END_UNCONFIRMED) requestEnd();
                if (state == State.END_REQUESTED) setState(State.END_UNCONFIRMED);
            }
        }
        return state;
    }

    /** Checks the deadline for the attempt that owns this timer. */
    public synchronized State tick(UUID attemptId) {
        if (!attempt.id().equals(attemptId) || state != State.CONNECTED) return state;

        long elapsed;
        try {
            elapsed = monotonicNanos.getAsLong() - connectedAt;
        } catch (RuntimeException e) {
            requestEnd();
            return state;
        }
        if (elapsed < 0 || elapsed >= durationNanos) requestEnd();
        return state;
    }

    private void requestEnd() {
        setState(State.END_REQUESTED);
        boolean accepted;
        try {
            accepted = hangup.request(attempt.id());
        } catch (RuntimeException e) {
            accepted = false;
        }
        if (!accepted && state == State.END_REQUESTED) setState(State.END_UNCONFIRMED);
    }

    private void confirmEnd() {
        try {
            quota.confirmEnd(attempt);
            setState(State.ENDED);
        } catch (IOException | RuntimeException e) {
            setState(State.END_UNCONFIRMED);
        }
    }

    private void setState(State next) {
        state = next;
        audit.accept("session_state=" + state);
    }
}
