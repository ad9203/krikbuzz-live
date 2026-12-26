package krikbuzz_backend.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Lightweight, thread-safe, in-memory circuit breaker for single-instance AI provider routing.
 *
 * State machine:
 * - CLOSED: permits requests; consecutive availability failures open the circuit at threshold.
 * - OPEN: skips provider calls until cooldown elapses, then allows a single HALF_OPEN probe.
 * - HALF_OPEN: permits at most one concurrent probe; success closes, failure immediately reopens.
 *
 * Never logs secrets, headers, prompts, or user content.
 */
public class ProviderCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(ProviderCircuitBreaker.class);

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private final String providerName;
    private final String operationName;
    private final int failureThreshold;
    private final Duration cooldown;
    private final Clock clock;

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private Instant openedAt = null;
    private boolean probeInFlight = false;

    public ProviderCircuitBreaker(
            String providerName,
            String operationName,
            int failureThreshold,
            Duration cooldown,
            Clock clock) {
        this.providerName = Objects.requireNonNull(providerName, "providerName");
        this.operationName = Objects.requireNonNull(operationName, "operationName");
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldown = (cooldown == null || cooldown.isNegative() || cooldown.isZero())
                ? Duration.ofSeconds(30)
                : cooldown;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * Checks whether a call to the underlying provider is allowed right now.
     * In HALF_OPEN (or when OPEN cooldown elapses), grants permission to exactly one concurrent probe.
     */
    public synchronized boolean allowRequest() {
        if (state == State.CLOSED) {
            return true;
        }
        Instant now = clock.instant();
        if (state == State.OPEN) {
            if (openedAt != null && !now.isBefore(openedAt.plus(cooldown))) {
                state = State.HALF_OPEN;
                probeInFlight = true;
                log.info("AI circuit transition: provider={} operation={} from=OPEN to=HALF_OPEN action=probe",
                        providerName, operationName);
                return true;
            }
            return false;
        }
        // HALF_OPEN: strictly one probe in flight at a time
        if (!probeInFlight) {
            probeInFlight = true;
            return true;
        }
        return false;
    }

    /**
     * Records a valid provider response (e.g. ALLOW, BLOCK, or valid Ask answer).
     */
    public synchronized void recordSuccess() {
        if (state == State.HALF_OPEN) {
            state = State.CLOSED;
            consecutiveFailures = 0;
            openedAt = null;
            probeInFlight = false;
            log.info("AI circuit transition: provider={} operation={} from=HALF_OPEN to=CLOSED",
                    providerName, operationName);
            return;
        }
        if (state == State.CLOSED) {
            consecutiveFailures = 0;
        }
    }

    /**
     * Records a provider availability failure (timeout, connection error, 429, 5xx, invalid response).
     * Never invoke this for valid moderation BLOCK/ALLOW decisions or user validation errors.
     */
    public synchronized void recordFailure(String category) {
        String safeCategory = (category == null || category.isBlank()) ? "unavailable" : category;
        Instant now = clock.instant();
        if (state == State.HALF_OPEN) {
            state = State.OPEN;
            openedAt = now;
            probeInFlight = false;
            log.warn("AI circuit transition: provider={} operation={} from=HALF_OPEN to=OPEN category={} cooldownSeconds={}",
                    providerName, operationName, safeCategory, cooldown.toSeconds());
            return;
        }
        if (state == State.CLOSED) {
            consecutiveFailures++;
            if (consecutiveFailures >= failureThreshold) {
                state = State.OPEN;
                openedAt = now;
                probeInFlight = false;
                log.warn("AI circuit transition: provider={} operation={} from=CLOSED to=OPEN consecutiveFailures={} category={} cooldownSeconds={}",
                        providerName, operationName, consecutiveFailures, safeCategory, cooldown.toSeconds());
            }
        }
    }

    public synchronized State getState() {
        return state;
    }

    public synchronized int getConsecutiveFailures() {
        return consecutiveFailures;
    }

    public synchronized void reset() {
        state = State.CLOSED;
        consecutiveFailures = 0;
        openedAt = null;
        probeInFlight = false;
    }

    public String getProviderName() {
        return providerName;
    }

    public String getOperationName() {
        return operationName;
    }
}
