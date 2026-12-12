package io.micronaut.configuration.metrics.binder.netty

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.ApplicationContext
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.Timer
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.http.HttpRequest as MicronautHttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient as MicronautHttpClient
import io.micronaut.http.server.netty.NettyHttpRequest
import io.micronaut.http.server.netty.NettyServerCustomizer
import io.micronaut.runtime.server.EmbeddedServer
import io.netty.channel.Channel
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.quic.QuicStreamChannel
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate

import static io.micronaut.configuration.metrics.micrometer.MeterRegistryFactory.MICRONAUT_METRICS_BINDERS

class NettyChannelMetricsHttpVersionSpec extends Specification {

    private static final String SPEC_NAME = 'NettyChannelMetricsHttpVersionSpec'

    PollingConditions conditions = new PollingConditions(timeout: 10)

    @AutoCleanup
    ApplicationContext context

    /**
     * Netty reports pipeline failures under {@code io.netty}, and the composite customizer that invokes the stream
     * callbacks catches and reports their failures under {@code io.micronaut.http.netty}.
     */
    private static final List<String> PIPELINE_LOGGERS = ['io.netty', 'io.micronaut.http.netty']

    def pipelineLogs = Class.forName("ch.qos.logback.core.read.ListAppender").getDeclaredConstructor().newInstance()

    def setup() {
        // the event loops append while the assertions iterate: each iteration reads a snapshot
        pipelineLogs.list = new java.util.concurrent.CopyOnWriteArrayList<>()
        pipelineLogs.start()
        PIPELINE_LOGGERS.each { org.slf4j.LoggerFactory.getLogger(it).addAppender(pipelineLogs) }
    }

    def cleanup() {
        PIPELINE_LOGGERS.each { org.slf4j.LoggerFactory.getLogger(it).detachAppender(pipelineLogs) }
    }

    private List<String> pipelineErrors() {
        pipelineLogs.list.collect { event -> event.formattedMessage + " " + (event.throwableProxy?.message ?: "") }
    }

    private boolean duplicateHandlerReported() {
        pipelineErrors().any { it.contains("Duplicate handler name: " + ChannelMetricsHandler.CHANNEL_METRICS) }
    }

    @Unroll
    void "HTTP/1.1 connections are accounted once each with #description"() {
        given:
        EmbeddedServer server = start(config)
        MeterRegistry registry = context.getBean(MeterRegistry)
        int connections = 3

        when: 'each request uses a new connection that the server closes'
        connections.times {
            assert http1Request(server) == 'pong'
        }

        then:
        conditions.eventually {
            assert activeChannels(registry) == 0
            assert channelCount(registry) == connections
            assert activeChannelTimer(registry) == connections
        }
        bytesRead(registry) > 0
        bytesWritten(registry) > 0

        where:
        description               | config
        'HTTP/1.1'                | [:]
        'h2c support (fallback)'  | ['micronaut.server.http-version': '2.0']
    }

    @Unroll
    void "HTTP/2 connections are accounted with #description"() {
        given:
        EmbeddedServer server = start(config)
        MeterRegistry registry = context.getBean(MeterRegistry)
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .sslContext(trustAll())
                .build()

        when: 'several requests share one connection'
        List<HttpResponse<String>> responses = (1..5).collect {
            client.send(HttpRequest.newBuilder(server.URI.resolve('/channel-metrics/ping')).GET().build(), HttpResponse.BodyHandlers.ofString())
        }

        then:
        responses.every { it.statusCode() == 200 && it.body() == 'pong' }
        responses.last().version() == HttpClient.Version.HTTP_2
        !duplicateHandlerReported()
        conditions.eventually {
            assert channelCount(registry) == 1
            assert activeChannels(registry) == 1
            assert bytesRead(registry) > 0
            assert bytesWritten(registry) > 0
        }

        when:
        client.close()

        then:
        conditions.eventually {
            assert activeChannels(registry) == 0
            assert activeChannelTimer(registry) == 1
        }
        channelCount(registry) == 1

        where:
        description                       | config
        'TLS and ALPN'                    | ssl()
        'TLS, ALPN and legacy multiplex'  | ssl() + ['micronaut.server.netty.legacy-multiplex-handlers': true]
        'h2c upgrade'                     | ['micronaut.server.http-version': '2.0']
        'h2c upgrade and legacy multiplex'| ['micronaut.server.http-version': '2.0', 'micronaut.server.netty.legacy-multiplex-handlers': true]
    }

    void "a second installation from a stream callback is reported"() {
        given: 'a customizer that installs the handler again for each HTTP/2 stream channel, as the binder used to'
        EmbeddedServer server = start(ssl() + [
                'micronaut.server.netty.legacy-multiplex-handlers': true,
                'spec.reinstall-per-stream'                        : true,
        ])
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .sslContext(trustAll())
                .build()

        when:
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(server.URI.resolve('/channel-metrics/ping')).GET().build(), HttpResponse.BodyHandlers.ofString())

        then: 'the request succeeds, so only the captured log reveals the failure'
        response.statusCode() == 200
        response.version() == HttpClient.Version.HTTP_2
        conditions.eventually {
            assert duplicateHandlerReported()
        }

        cleanup:
        client?.close()
    }

    void "HTTP/3 streams are accounted on the listener channel"() {
        given:
        EmbeddedServer server = start([
                'micronaut.server.ssl.enabled'                           : true,
                'micronaut.server.ssl.build-self-signed'                 : true,
                'micronaut.server.netty.listeners.h3.family'             : 'QUIC',
                'micronaut.server.netty.listeners.h3.port'               : -1,
                'micronaut.http.client.alpn-modes'                       : ['h3'],
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
        ])
        MeterRegistry registry = context.getBean(MeterRegistry)
        Counter channels = registry.get('netty.channel.count').tags('channel', 'count').counter()
        Gauge active = registry.get('netty.channel.count.active').gauge()
        Timer activeTime = registry.get('netty.channel.time').timer()

        expect: 'the idle UDP listener is accounted from startup, before any request'
        channels.count() == 1
        active.value() == 1
        activeTime.count() == 0

        when: 'several requests open and close streams on one QUIC connection'
        MicronautHttpClient client = context.createBean(MicronautHttpClient, server.URI)
        List<String> transports = (1..5).collect {
            client.toBlocking().retrieve('/channel-metrics/transport')
        }

        then:
        transports == ['quic'] * 5
        !duplicateHandlerReported()
        conditions.eventually {
            assert channels.count() == 1
            assert active.value() == 1
            assert bytesRead(registry) > 0
            assert bytesWritten(registry) > 0
        }

        when: 'the client closes its connection'
        client.close()

        then: 'the listener channel stays open and is not accounted again'
        channels.count() == 1
        active.value() == 1
        activeTime.count() == 0

        when: 'the listener is closed'
        server.stop()

        then:
        conditions.eventually {
            assert active.value() == 0
            assert activeTime.count() == 1
        }
        channels.count() == 1
    }

    private EmbeddedServer start(Map<String, Object> config) {
        context = ApplicationContext.run([
                'spec.name'                                           : SPEC_NAME,
                (MICRONAUT_METRICS_BINDERS + '.netty.channels.enabled'): true,
                (MICRONAUT_METRICS_BINDERS + '.jvm.enabled')           : false,
                'micronaut.server.port'                               : -1,
        ] + config)
        return context.getBean(EmbeddedServer).start()
    }

    private static Map<String, Object> ssl() {
        [
                'micronaut.server.http-version'         : '2.0',
                'micronaut.server.ssl.enabled'          : true,
                'micronaut.server.ssl.build-self-signed': true,
                'micronaut.server.ssl.port'             : -1,
        ]
    }

    private static String http1Request(EmbeddedServer server) {
        new Socket(server.host, server.port).withCloseable { socket ->
            socket.outputStream.write(("GET /channel-metrics/ping HTTP/1.1\r\n" +
                    "Host: localhost\r\n" +
                    "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII))
            socket.outputStream.flush()
            String response = new String(socket.inputStream.readAllBytes(), StandardCharsets.US_ASCII)
            assert response.startsWith('HTTP/1.1 200')
            return response.substring(response.indexOf('\r\n\r\n') + 4)
        }
    }

    private static SSLContext trustAll() {
        SSLContext sslContext = SSLContext.getInstance('TLS')
        sslContext.init(null, [new X509TrustManager() {
            @Override
            void checkClientTrusted(X509Certificate[] chain, String authType) {
                // the test only connects as a client, so client certificates are never checked
            }

            @Override
            void checkServerTrusted(X509Certificate[] chain, String authType) {
                // trust the self-signed certificate of the test server
            }

            @Override
            X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0]
            }
        }] as TrustManager[], new SecureRandom())
        return sslContext
    }

    private static double activeChannels(MeterRegistry registry) {
        registry.get('netty.channel.count.active').gauge().value()
    }

    private static double channelCount(MeterRegistry registry) {
        registry.get('netty.channel.count').tags('channel', 'count').counter().count()
    }

    private static long activeChannelTimer(MeterRegistry registry) {
        registry.get('netty.channel.time').timer().count()
    }

    private static double bytesRead(MeterRegistry registry) {
        registry.get('netty.channel.byte').tags('byte', 'read').counter().count()
    }

    private static double bytesWritten(MeterRegistry registry) {
        registry.get('netty.channel.byte').tags('byte', 'written').counter().count()
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Controller('/channel-metrics')
    static class PingController {
        @Get(uri = '/ping', produces = 'text/plain')
        String ping() {
            'pong'
        }

        /**
         * Reports the transport of the request; the request reports HTTP/3 as {@code HTTP_2_0}.
         */
        @Get(uri = '/transport', produces = 'text/plain')
        String transport(MicronautHttpRequest<?> request) {
            ((NettyHttpRequest<?>) request).channelHandlerContext.channel() instanceof QuicStreamChannel ? 'quic' : 'tcp'
        }
    }

    /**
     * Installs a handler under the channel metrics name on the connection for each stream, which fails because the
     * binder has already installed the metrics handler on the connection.
     */
    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Requires(property = 'spec.reinstall-per-stream', value = 'true')
    @Singleton
    static class ReinstallPerStream implements BeanCreatedEventListener<NettyServerCustomizer.Registry> {
        @Override
        NettyServerCustomizer.Registry onCreated(BeanCreatedEvent<NettyServerCustomizer.Registry> event) {
            event.bean.register(new StreamCustomizer(null))
            return event.bean
        }
    }

    static class StreamCustomizer implements NettyServerCustomizer {
        private final Channel connection

        StreamCustomizer(Channel connection) {
            this.connection = connection
        }

        @Override
        NettyServerCustomizer specializeForChannel(Channel channel, NettyServerCustomizer.ChannelRole role) {
            role == NettyServerCustomizer.ChannelRole.CONNECTION ? new StreamCustomizer(channel) : this
        }

        @Override
        void onStreamPipelineBuilt() {
            connection?.pipeline()?.addFirst(ChannelMetricsHandler.CHANNEL_METRICS, new ChannelInboundHandlerAdapter())
        }
    }
}
