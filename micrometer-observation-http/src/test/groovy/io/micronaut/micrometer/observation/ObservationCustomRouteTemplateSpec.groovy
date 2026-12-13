package io.micronaut.micrometer.observation

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class ObservationCustomRouteTemplateSpec extends Specification {

    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ObservationCustomRouteTemplateSpec'])

    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "the uri tag of a route with a template of another language is the expression of the template"() {
        when:
        String body = client.toBlocking().retrieve('/custom-template/a/b')

        then:
        body == 'custom'
        new PollingConditions(timeout: 5).eventually {
            assert server.applicationContext.getBean(MeterRegistry)
                .find('http.server.requests').tag('uri', 'prefix:/custom-template').timer()?.count() == 1
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ObservationCustomRouteTemplateSpec')
    static class CustomRoutes implements HttpRoutes {
        @Override
        void routes(HttpRouteBuilder routes) {
            routes.route(HttpMethod.GET, new PrefixRouteTemplate('/custom-template')).respond(HttpResponse.ok('custom'))
        }
    }
}
