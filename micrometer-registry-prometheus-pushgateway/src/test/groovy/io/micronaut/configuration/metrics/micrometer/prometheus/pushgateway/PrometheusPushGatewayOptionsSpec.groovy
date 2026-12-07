package io.micronaut.configuration.metrics.micrometer.prometheus.pushgateway

import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.prometheus.metrics.exporter.pushgateway.PushGateway
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import static io.micronaut.configuration.metrics.micrometer.prometheus.pushgateway.PrometheusPushGatewayFactory.PROMETHEUS_PUSHGATEWAY_CONFIG

class PrometheusPushGatewayOptionsSpec extends Specification {

    List<Map<String, String>> requests = new CopyOnWriteArrayList<>()

    // when set, a PUT is held until it is released
    CountDownLatch putArrived = new CountDownLatch(1)
    volatile CountDownLatch releasePut

    // a held request does not block the others
    ExecutorService pushGatewayExecutor = Executors.newCachedThreadPool()
    HttpServer pushGateway = startPushGateway()

    def cleanup() {
        releasePut?.countDown()
        pushGateway.stop(0)
        pushGatewayExecutor.shutdownNow()
        pushGatewayExecutor.awaitTermination(10, TimeUnit.SECONDS)
    }

    void "metrics are #description on shutdown when shutdown-operation is #operation"() {
        given:
        ApplicationContext context = ApplicationContext.run(config((PROMETHEUS_PUSHGATEWAY_CONFIG + '.shutdown-operation'): operation))

        expect:
        context.getBean(PrometheusPushGatewayConfig).shutdownOperation.name().equalsIgnoreCase(operation)
        requests.isEmpty()

        when:
        context.close()

        then:
        requests*.method == methods
        requests.every { it.path == '/metrics/job/test' }

        where:
        operation | methods    | description
        'none'    | []         | 'left'
        'push'    | ['PUT']    | 'pushed'
        'delete'  | ['DELETE'] | 'deleted'
    }

    void "the shutdown delete waits for a scheduled push in flight, so that the push cannot recreate the group"() {
        given: 'a scheduled push held in flight'
        releasePut = new CountDownLatch(1)
        ApplicationContext context = ApplicationContext.run(config([
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.shutdown-operation'): 'delete',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.initial-delay')     : '10ms',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.interval')          : '1h'
        ]))
        assert putArrived.await(10, TimeUnit.SECONDS)

        when: 'the context closes while the push is in flight'
        Thread closing = Thread.start { context.close() }
        closing.join(500)

        then: 'nothing is deleted yet'
        closing.alive
        requests.isEmpty()

        when:
        releasePut.countDown()
        closing.join(10_000)

        then: 'the group is deleted after the push'
        !closing.alive
        requests*.method == ['PUT', 'DELETE']
    }

    void "with shutdown-operation none, the shutdown does not wait for a scheduled push in flight"() {
        given: 'a scheduled push held in flight'
        releasePut = new CountDownLatch(1)
        ApplicationContext context = ApplicationContext.run(config([
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.shutdown-operation'): 'none',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.initial-delay')     : '10ms',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.interval')          : '1h'
        ]))
        assert putArrived.await(10, TimeUnit.SECONDS)

        when: 'the context closes while the push is in flight'
        CompletableFuture<Void> closing = CompletableFuture.runAsync { context.close() }
        // fails the spec if the close throws, or waits for the held push
        closing.get(5, TimeUnit.SECONDS)

        then: 'the context closed without waiting for the push'
        closing.done

        when:
        releasePut.countDown()

        then: 'only the scheduled push reached the Pushgateway'
        new PollingConditions(timeout: 5).eventually {
            assert requests*.method == ['PUT']
        }
    }

    void "nothing is done on shutdown by default"() {
        given:
        ApplicationContext context = ApplicationContext.run(config([:]))

        when:
        context.close()

        then:
        requests.isEmpty()
    }

    void "the metrics are pushed with a bearer token in the #format format"() {
        given:
        Map<String, Object> properties = [(PROMETHEUS_PUSHGATEWAY_CONFIG + '.bearer-token'): 'secret-token']
        if (format) {
            properties[PROMETHEUS_PUSHGATEWAY_CONFIG + '.format'] = format
        }
        ApplicationContext context = ApplicationContext.run(config(properties))

        when:
        context.getBean(PushGateway).push()

        then:
        requests.size() == 1
        requests[0].authorization == 'Bearer secret-token'
        requests[0].contentType.startsWith(contentType)

        cleanup:
        context.close()

        where:
        format            | contentType
        null              | 'application/vnd.google.protobuf'
        'PROMETHEUS_TEXT' | 'text/plain'
        'prometheus-text' | 'text/plain'
    }

    void "the metrics are pushed with the configured scheme"() {
        given:
        ApplicationContext context = ApplicationContext.run(config([
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.scheme')      : 'https',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.read-timeout'): '5s'
        ]))

        when: 'the Pushgateway only accepts HTTP'
        context.getBean(PushGateway).push()

        then:
        thrown(IOException)
        requests.isEmpty()

        cleanup:
        context.close()
    }

    private Map<String, Object> config(Map<String, Object> properties) {
        [
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.address')      : "127.0.0.1:${pushGateway.address.port}".toString(),
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.job')          : 'test',
                (PROMETHEUS_PUSHGATEWAY_CONFIG + '.initial-delay'): '1h'
        ] + properties
    }

    private HttpServer startPushGateway() {
        HttpServer server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        server.createContext('/') { exchange ->
            exchange.requestBody.bytes
            CountDownLatch release = releasePut
            if (release != null && exchange.requestMethod == 'PUT') {
                putArrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            requests << [
                    method       : exchange.requestMethod,
                    path         : exchange.requestURI.path,
                    authorization: exchange.requestHeaders.getFirst('Authorization'),
                    contentType  : exchange.requestHeaders.getFirst('Content-Type')
            ]
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.executor = pushGatewayExecutor
        server.start()
        server
    }
}
