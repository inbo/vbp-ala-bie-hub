package au.org.ala.bie

import com.google.common.util.concurrent.RateLimiter
import groovy.util.logging.Slf4j

import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * A small HTTP GET client for one external service, written to be polite to that service.
 * <ul>
 *     <li>Every outgoing request takes a permit from a shared rate limiter. If no permit is free
 *     within {@link #maxWaitMillis}, the request is not sent.</li>
 *     <li>A 429 or 503 response starts a cooldown. The cooldown lasts as long as the upstream's
 *     {@code Retry-After} header asks, or otherwise follows a capped exponential backoff. During the
 *     cooldown, requests fail immediately without contacting the upstream. The next successful
 *     response resets the backoff.</li>
 * </ul>
 * Instances are thread-safe and are meant to be shared by every request thread.
 */
@Slf4j
class ThrottledHttpClient {
    final String name
    final RateLimiter rateLimiter
    final long maxWaitMillis
    final Duration initialBackoff
    final Duration maxBackoff
    int connectTimeoutMillis = 10000
    int readTimeoutMillis = 20000
    String userAgent = 'ala-bie-hub'

    private volatile Instant blockedUntil = Instant.EPOCH
    private Duration currentBackoff

    ThrottledHttpClient(String name, double permitsPerSecond, long maxWaitMillis = 2000,
                        Duration initialBackoff = Duration.ofSeconds(30), Duration maxBackoff = Duration.ofMinutes(15)) {
        this.name = name
        this.rateLimiter = RateLimiter.create(permitsPerSecond)
        this.maxWaitMillis = maxWaitMillis
        this.initialBackoff = initialBackoff
        this.maxBackoff = maxBackoff
        this.currentBackoff = initialBackoff
    }

    /**
     * GET a URL and return the response body.
     *
     * @throws UpstreamUnavailableException if the call was not made (cooldown, or no rate limiter permit) or the upstream answered 429/503
     * @throws IOException for any other failure, including other non-2xx statuses
     */
    String get(String url, Map<String, String> headers = [:]) throws IOException {
        Instant now = Instant.now()
        Instant until = blockedUntil
        if (now.isBefore(until)) {
            throw new UpstreamUnavailableException(name, "${name} is cooling down after a rate limit response", until)
        }
        if (!rateLimiter.tryAcquire(maxWaitMillis, TimeUnit.MILLISECONDS)) {
            throw new UpstreamUnavailableException(name, "${name} request budget exhausted", now.plusSeconds(1))
        }

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection()
        try {
            conn.connectTimeout = connectTimeoutMillis
            conn.readTimeout = readTimeoutMillis
            conn.setRequestProperty('User-Agent', userAgent)
            headers?.each { k, v -> conn.setRequestProperty(k, v) }
            int status = conn.responseCode
            if (status == 429 || status == 503) {
                Instant retryAt = backOff(conn.getHeaderField('Retry-After'))
                drain(conn.errorStream)
                throw new UpstreamUnavailableException(name, "${name} answered HTTP ${status}", retryAt)
            }
            if (status < 200 || status >= 300) {
                drain(conn.errorStream)
                throw new IOException("${name} answered HTTP ${status}")
            }
            String body = conn.inputStream.getText('UTF-8')
            recovered()
            return body
        } finally {
            conn.disconnect()
        }
    }

    /** The instant until which requests are refused, or {@link Instant#EPOCH} if none. */
    Instant getBlockedUntil() {
        blockedUntil
    }

    private synchronized Instant backOff(String retryAfter) {
        Duration wait = parseRetryAfter(retryAfter)
        if (wait == null) {
            wait = currentBackoff
            currentBackoff = [currentBackoff.multipliedBy(2), maxBackoff].min()
        }
        Instant until = Instant.now().plus(wait)
        if (until.isAfter(blockedUntil)) {
            blockedUntil = until
        }
        log.warn("{} rate limited us; pausing requests for {}s", name, wait.seconds)
        return blockedUntil
    }

    private synchronized void recovered() {
        currentBackoff = initialBackoff
    }

    private Duration parseRetryAfter(String value) {
        if (!value) {
            return null
        }
        Duration wait = null
        try {
            wait = Duration.ofSeconds(Long.parseLong(value.trim()))
        } catch (NumberFormatException ignored) {
            try {
                wait = Duration.between(Instant.now(), ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
            } catch (Exception ignored2) {
                return null
            }
        }
        if (wait.isNegative() || wait.isZero()) {
            return Duration.ofSeconds(1)
        }
        return [wait, maxBackoff].min()
    }

    private static void drain(InputStream stream) {
        try {
            stream?.withStream { it.bytes }
        } catch (IOException ignored) {
        }
    }
}
