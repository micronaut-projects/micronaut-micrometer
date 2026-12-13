package io.micronaut.micrometer.observation

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.atomic.AtomicInteger

class ObservationServerFilterErrorHandlerSpec extends Specification {

    static final String SPEC_NAME = 'ObservationServerFilterErrorHandlerSpec'

    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
        'micronaut.application.name': 'test-app',
        'spec.name'                 : SPEC_NAME
    ])

    @AutoCleanup
    HttpClient httpClient = HttpClient.create(embeddedServer.URL)

    void 'a failing error handler does not keep the observation of a failed request running'() {
        given:
        MeterRegistry meterRegistry = embeddedServer.applicationContext.getBean(MeterRegistry)
        FailingErrorHandler errorHandler = embeddedServer.applicationContext.getBean(FailingErrorHandler)

        when:
        httpClient.toBlocking().exchange(HttpRequest.GET('/error-handler/fail'))

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.INTERNAL_SERVER_ERROR

        and: 'the failing handler ran for the error of the server observation'
        new PollingConditions(timeout: 5).eventually {
            assert errorHandler.serverErrors.get() == 1
        }

        and: 'the observation is stopped, so its request is not active any more'
        new PollingConditions(timeout: 5).eventually {
            assert meterRegistry.find('http.server.requests')
                .tags('uri', '/error-handler/fail', 'status', '500')
                .timer()?.count() == 1
        }
        def active = meterRegistry.find('http.server.requests.active').tags('uri', '/error-handler/fail').longTaskTimers()
        !active.empty
        active.every { it.activeTasks() == 0 }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Controller('/error-handler')
    static class FailingController {
        @Get('/fail')
        String fail() {
            throw new IllegalStateException('request failure')
        }
    }

    /**
     * Fails on the error of every server observation.
     */
    @Singleton
    @Requires(property = 'spec.name', value = SPEC_NAME)
    static class FailingErrorHandler implements ObservationHandler<Observation.Context> {
        final AtomicInteger serverErrors = new AtomicInteger()

        @Override
        void onError(Observation.Context context) {
            if (context.name == 'http.server.requests') {
                serverErrors.incrementAndGet()
            }
            throw new IllegalStateException('error handler failure')
        }

        @Override
        boolean supportsContext(Observation.Context context) {
            true
        }
    }
}
