package au.org.ala.bie

import com.stehno.ersatz.ContentType
import com.stehno.ersatz.ErsatzServer
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class ThrottledHttpClientSpec extends Specification {
    @AutoCleanup
    ErsatzServer server = new ErsatzServer()

    void "429 with Retry-After stops calls to the upstream until it expires"() {
        given:
        server.expectations {
            get('/limited') {
                called(1)
                responder {
                    code(429)
                    header('Retry-After', '120')
                    body('{"error":"API rate limit exceeded"}', ContentType.APPLICATION_JSON)
                }
            }
        }
        server.start()
        def client = new ThrottledHttpClient('test', 100.0d)

        when:
        client.get(server.httpUrl + '/limited')

        then:
        def first = thrown(UpstreamUnavailableException)
        first.retryAfterSeconds > 100

        when: 'called again during the cooldown'
        client.get(server.httpUrl + '/limited')

        then: 'it fails fast and the upstream sees no second request'
        thrown(UpstreamUnavailableException)
        server.verify()
        client.blockedUntil.isAfter(Instant.now().plusSeconds(100))
    }

    void "429 without Retry-After backs off exponentially, capped"() {
        given:
        server.expectations {
            get('/limited') {
                responder {
                    code(429)
                }
            }
        }
        server.start()
        def client = new ThrottledHttpClient('test', 100.0d, 100, Duration.ofSeconds(10), Duration.ofSeconds(25))

        when:
        def waits = (1..3).collect {
            client.@blockedUntil = Instant.EPOCH
            try {
                client.get(server.httpUrl + '/limited')
            } catch (UpstreamUnavailableException e) {
                return (int) e.retryAfterSeconds
            }
            return -1
        }

        then:
        waits[0] in 9..10
        waits[1] in 19..20
        waits[2] in 24..25
    }

    void "other error statuses throw IOException without a cooldown"() {
        given:
        server.expectations {
            get('/broken') {
                called(2)
                responder {
                    code(500)
                }
            }
        }
        server.start()
        def client = new ThrottledHttpClient('test', 100.0d)

        when:
        client.get(server.httpUrl + '/broken')

        then:
        def e = thrown(IOException)
        !(e instanceof UpstreamUnavailableException)

        when:
        client.get(server.httpUrl + '/broken')

        then:
        thrown(IOException)
        server.verify()
    }

    void "successful responses return the body and send the user agent and headers"() {
        given:
        server.expectations {
            get('/ok') {
                header('User-Agent', 'test-agent')
                header('Authorization', 'Basic abc')
                called(1)
                responder {
                    code(200)
                    body('{"ok":true}', ContentType.APPLICATION_JSON)
                }
            }
        }
        server.start()
        def client = new ThrottledHttpClient('test', 100.0d)
        client.userAgent = 'test-agent'

        expect:
        client.get(server.httpUrl + '/ok', ['Authorization': 'Basic abc']) == '{"ok":true}'
        server.verify()
    }

    void "requests beyond the rate limit are not sent when no permit is free in time"() {
        given:
        server.expectations {
            get('/ok') {
                called(1)
                responder {
                    code(200)
                    body('ok', ContentType.TEXT_PLAIN)
                }
            }
        }
        // One permit per 100 seconds; do not wait for one
        server.start()
        def client = new ThrottledHttpClient('test', 0.01d, 0)

        when:
        client.get(server.httpUrl + '/ok')
        client.get(server.httpUrl + '/ok')

        then:
        thrown(UpstreamUnavailableException)
        server.verify()
    }
}
