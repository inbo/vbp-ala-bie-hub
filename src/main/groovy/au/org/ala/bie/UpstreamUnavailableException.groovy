package au.org.ala.bie

import java.time.Duration
import java.time.Instant

/**
 * An external service can't be called right now, because it is rate limiting us or our own
 * request budget for it is used up. Callers should answer 503 and not retry before {@link #retryAt}.
 */
class UpstreamUnavailableException extends IOException {
    final String service
    final Instant retryAt

    UpstreamUnavailableException(String service, String message, Instant retryAt) {
        super(message)
        this.service = service
        this.retryAt = retryAt
    }

    /** Seconds until a retry makes sense, at least 1, for a {@code Retry-After} header. */
    long getRetryAfterSeconds() {
        Math.max(1L, Duration.between(Instant.now(), retryAt).seconds)
    }
}
