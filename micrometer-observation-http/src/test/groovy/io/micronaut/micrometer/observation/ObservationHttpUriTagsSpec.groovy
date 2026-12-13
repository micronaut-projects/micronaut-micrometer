package io.micronaut.micrometer.observation

import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.config.MeterFilterReply
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Order
import io.micronaut.http.HttpAttributes
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CopyOnWriteArrayList

class ObservationHttpUriTagsSpec extends Specification {

    private static final List<String> URIS = ['/observation-uri-tags/one', '/observation-uri-tags/two', '/observation-uri-tags/three']

    void "the uri tags guard applies to observation based http meters"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                                        : 'ObservationHttpUriTagsSpec',
                'micronaut.metrics.binders.web.server.max-uri-tags': 2,
                'micronaut.metrics.binders.web.client.max-uri-tags': 1
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
        MeterRegistry registry = server.applicationContext.getBean(MeterRegistry)
        RequestsRecorder recorder = server.applicationContext.getBean(RequestsRecorder)

        when: 'each client request has its own uri template, so it gets its own uri tag'
        URIS.each { uri ->
            client.toBlocking().retrieve(HttpRequest.GET(uri).setAttribute(HttpAttributes.URI_TEMPLATE, uri))
        }

        then: 'the meters of all three requests have been offered to the registry'
        new PollingConditions().eventually {
            assert recorder.uris('http.server.requests') == URIS as Set
            assert recorder.uris('http.client.requests') == URIS as Set
        }

        and: 'only the first uri values within the limits are registered'
        registry.find('http.server.requests').timers()*.id*.getTag('uri') as Set == URIS.take(2) as Set
        registry.find('http.client.requests').timers()*.id*.getTag('uri') == URIS.take(1)

        cleanup:
        client.close()
        server.close()
    }

    void "the uri tags guard applies to renamed observation based http meters"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name'                                         : 'ObservationHttpUriTagsSpec',
                'micronaut.metrics.binders.web.server.max-uri-tags' : 2,
                'micronaut.metrics.binders.web.client.max-uri-tags' : 1,
                'micrometer.observations.http.server.requests.name' : 'app.http.server',
                'micrometer.observations.http.client.requests.name' : 'app.http.client'
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
        MeterRegistry registry = server.applicationContext.getBean(MeterRegistry)
        RequestsRecorder recorder = server.applicationContext.getBean(RequestsRecorder)

        when: 'each client request has its own uri template, so it gets its own uri tag'
        URIS.each { uri ->
            client.toBlocking().retrieve(HttpRequest.GET(uri).setAttribute(HttpAttributes.URI_TEMPLATE, uri))
        }

        then: 'the meters of all three requests have been offered to the registry under the new names'
        new PollingConditions().eventually {
            assert recorder.uris('app.http.server') == URIS as Set
            assert recorder.uris('app.http.client') == URIS as Set
        }

        and: 'only the first uri values within the limits are registered'
        registry.find('app.http.server').timers()*.id*.getTag('uri') as Set == URIS.take(2) as Set
        registry.find('app.http.client').timers()*.id*.getTag('uri') == URIS.take(1)
        registry.find('http.server.requests').timers().isEmpty()
        registry.find('http.client.requests').timers().isEmpty()

        cleanup:
        client.close()
        server.close()
    }

    /**
     * Records the uri values of the request timers that are about to be registered. It runs before the guard,
     * so it also sees the meters that the guard denies.
     */
    @Singleton
    @Order(-100)
    @Requires(property = 'spec.name', value = 'ObservationHttpUriTagsSpec')
    static class RequestsRecorder implements MeterFilter {

        final List<Meter.Id> ids = new CopyOnWriteArrayList<>()

        @Override
        MeterFilterReply accept(Meter.Id id) {
            if (id.type == Meter.Type.TIMER) {
                ids << id
            }
            MeterFilterReply.NEUTRAL
        }

        Set<String> uris(String name) {
            ids.findAll { it.name == name }*.getTag('uri') as Set
        }
    }

    @Requires(property = 'spec.name', value = 'ObservationHttpUriTagsSpec')
    @Controller('/observation-uri-tags')
    static class UriTagsController {

        @Get('/one')
        String one() { 'one' }

        @Get('/two')
        String two() { 'two' }

        @Get('/three')
        String three() { 'three' }
    }
}
