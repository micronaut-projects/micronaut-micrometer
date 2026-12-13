package io.micronaut.micrometer.observation.grpc

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.ClientCalls
import io.grpc.stub.ServerCalls
import io.grpc.stub.StreamObserver
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.binder.grpc.DefaultGrpcClientObservationConvention
import io.micrometer.core.instrument.binder.grpc.DefaultGrpcServerObservationConvention
import io.micrometer.core.instrument.binder.grpc.ObservationGrpcClientInterceptor
import io.micrometer.core.instrument.binder.grpc.ObservationGrpcServerInterceptor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.PropertySource
import io.micronaut.core.order.Ordered
import io.micronaut.grpc.annotation.GrpcChannel
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class GrpcObservationSpec extends Specification {

    static final String SERVICE = 'test.Observed'

    static final MethodDescriptor<String, String> ECHO = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, 'Echo'))
            .setRequestMarshaller(new StringMarshaller())
            .setResponseMarshaller(new StringMarshaller())
            .build()

    void "successful and failed calls are timed on the server and the client"() {
        given:
        EmbeddedServer server = start([:])
        def context = server.applicationContext
        Channel channel = context.getBean(Client).channel
        MeterRegistry registry = context.getBean(SimpleMeterRegistry)

        when:
        String reply = ClientCalls.blockingUnaryCall(channel, ECHO, options(), 'hello')
        ClientCalls.blockingUnaryCall(channel, ECHO, options(), 'fail')

        then:
        StatusRuntimeException e = thrown()
        e.status.code == Status.Code.UNAVAILABLE
        reply == 'hello'

        and: 'the server observation stops after the call closes, so allow it a moment'
        new PollingConditions(timeout: 5).eventually {
            assert count(registry, 'grpc.server', 'OK') == 1
            assert count(registry, 'grpc.server', 'UNAVAILABLE') == 1
            assert count(registry, 'grpc.client', 'OK') == 1
            assert count(registry, 'grpc.client', 'UNAVAILABLE') == 1
        }

        cleanup:
        server?.close()
    }

    void "the interceptors run ahead of interceptors with the default order"() {
        given:
        EmbeddedServer server = start([:])
        def context = server.applicationContext

        when:
        ServerInterceptor serverInterceptor = context.getBean(ObservationGrpcServerInterceptor)
        ClientInterceptor clientInterceptor = context.getBean(ObservationGrpcClientInterceptor)

        then:
        (serverInterceptor as Ordered).order == ObservationGrpcInterceptorFactory.ORDER
        (clientInterceptor as Ordered).order == ObservationGrpcInterceptorFactory.ORDER
        ObservationGrpcInterceptorFactory.ORDER < 0

        cleanup:
        server?.close()
    }

    void "calls rejected by an interceptor with the default order are observed"() {
        given:
        EmbeddedServer server = start(['spec.reject': true])
        def context = server.applicationContext
        Channel channel = context.getBean(Client).channel
        MeterRegistry registry = context.getBean(SimpleMeterRegistry)

        when:
        ClientCalls.blockingUnaryCall(channel, ECHO, options(), 'hello')

        then:
        StatusRuntimeException e = thrown()
        e.status.code == Status.Code.PERMISSION_DENIED

        and:
        new PollingConditions(timeout: 5).eventually {
            assert count(registry, 'grpc.server', 'PERMISSION_DENIED') == 1
            assert count(registry, 'grpc.client', 'PERMISSION_DENIED') == 1
        }

        cleanup:
        server?.close()
    }

    void "calls short-circuited on the client by an interceptor with the default order are observed"() {
        given:
        EmbeddedServer server = start(['spec.client-reject': true])
        def context = server.applicationContext
        Channel channel = context.getBean(Client).channel
        MeterRegistry registry = context.getBean(SimpleMeterRegistry)

        when:
        ClientCalls.blockingUnaryCall(channel, ECHO, options(), 'hello')

        then:
        StatusRuntimeException e = thrown()
        e.status.code == Status.Code.UNAUTHENTICATED
        e.status.description == 'rejected on the client'

        and: 'the client observation wraps the rejecting interceptor, and the call never reaches the server'
        new PollingConditions(timeout: 5).eventually {
            assert count(registry, 'grpc.client', 'UNAUTHENTICATED') == 1
        }
        registry.find('grpc.server').timer() == null

        cleanup:
        server?.close()
    }

    void "custom observation conventions declared as beans are used"() {
        given:
        EmbeddedServer server = start(['spec.convention': true])
        def context = server.applicationContext
        Channel channel = context.getBean(Client).channel
        MeterRegistry registry = context.getBean(SimpleMeterRegistry)

        when:
        ClientCalls.blockingUnaryCall(channel, ECHO, options(), 'hello')

        then:
        new PollingConditions(timeout: 5).eventually {
            assert count(registry, 'custom.grpc.server', 'OK') == 1
            assert count(registry, 'custom.grpc.client', 'OK') == 1
        }
        registry.find('grpc.server').timer() == null
        registry.find('grpc.client').timer() == null

        cleanup:
        server?.close()
    }

    void "server and client observations can be turned off separately"() {
        given:
        EmbeddedServer server = start([
                (ObservationGrpcInterceptorFactory.SERVER_ENABLED): serverEnabled,
                (ObservationGrpcInterceptorFactory.CLIENT_ENABLED): clientEnabled,
        ])
        def context = server.applicationContext

        expect:
        context.containsBean(ObservationGrpcServerInterceptor) == serverEnabled
        context.containsBean(ObservationGrpcClientInterceptor) == clientEnabled

        cleanup:
        server?.close()

        where:
        serverEnabled | clientEnabled
        false         | true
        true          | false
        true          | true
        false         | false
    }

    private static EmbeddedServer start(Map<String, Object> extra) {
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                      : 'GrpcObservationSpec',
                'grpc.server.port'               : 0,
                'grpc.channels.observed.plaintext': true,
        ] + extra)
        // the channel is configured when the Client bean is first created, after the server has bound its port
        server.applicationContext.environment.addPropertySource(PropertySource.of('spec-channel',
                ['grpc.channels.observed.address': "localhost:${server.port}".toString()]))
        server
    }

    private static CallOptions options() {
        CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS)
    }

    private static long count(MeterRegistry registry, String name, String statusCode) {
        Timer timer = registry.find(name)
                .tag('rpc.service', SERVICE)
                .tag('rpc.method', 'Echo')
                .tag('grpc.status_code', statusCode)
                .timer()
        timer == null ? 0 : timer.count()
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    static class Client {
        final Channel channel

        Client(@GrpcChannel('observed') Channel channel) {
            this.channel = channel
        }
    }

    @Factory
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    static class Beans {

        @Singleton
        SimpleMeterRegistry simpleMeterRegistry() {
            new SimpleMeterRegistry()
        }

        @Singleton
        ServerServiceDefinition echoService() {
            ServerServiceDefinition.builder(SERVICE)
                    .addMethod(ECHO, ServerCalls.asyncUnaryCall { String request, StreamObserver<String> responses ->
                        if (request == 'fail') {
                            responses.onError(Status.UNAVAILABLE.withDescription('failing on purpose').asRuntimeException())
                        } else {
                            responses.onNext(request)
                            responses.onCompleted()
                        }
                    })
                    .build()
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    @Requires(property = 'spec.reject', value = 'true')
    static class RejectingInterceptor implements ServerInterceptor {
        @Override
        <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                                                              Metadata headers,
                                                              ServerCallHandler<ReqT, RespT> next) {
            call.close(Status.PERMISSION_DENIED.withDescription('rejected on purpose'), new Metadata())
            new ServerCall.Listener<ReqT>() {}
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    @Requires(property = 'spec.client-reject', value = 'true')
    static class RejectingClientInterceptor implements ClientInterceptor {
        @Override
        <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method,
                                                            CallOptions callOptions,
                                                            Channel next) {
            new RejectedCall<ReqT, RespT>()
        }
    }

    /**
     * A call that fails with UNAUTHENTICATED as soon as it starts, without reaching the next channel.
     */
    static class RejectedCall<ReqT, RespT> extends ClientCall<ReqT, RespT> {
        @Override
        void start(ClientCall.Listener<RespT> listener, Metadata headers) {
            listener.onClose(Status.UNAUTHENTICATED.withDescription('rejected on the client'), new Metadata())
        }

        @Override
        void request(int numMessages) {
            // The call is already closed when it starts, so there is nothing to do.
        }

        @Override
        void cancel(String message, Throwable cause) {
            // The call is already closed when it starts, so there is nothing to do.
        }

        @Override
        void halfClose() {
            // The call is already closed when it starts, so there is nothing to do.
        }

        @Override
        void sendMessage(ReqT message) {
            // The call is already closed when it starts, so there is nothing to do.
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    @Requires(property = 'spec.convention', value = 'true')
    static class CustomServerConvention extends DefaultGrpcServerObservationConvention {
        @Override
        String getName() {
            'custom.grpc.server'
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'GrpcObservationSpec')
    @Requires(property = 'spec.convention', value = 'true')
    static class CustomClientConvention extends DefaultGrpcClientObservationConvention {
        @Override
        String getName() {
            'custom.grpc.client'
        }
    }

    static class StringMarshaller implements MethodDescriptor.Marshaller<String> {
        @Override
        InputStream stream(String value) {
            new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8))
        }

        @Override
        String parse(InputStream stream) {
            new String(stream.readAllBytes(), StandardCharsets.UTF_8)
        }
    }
}
