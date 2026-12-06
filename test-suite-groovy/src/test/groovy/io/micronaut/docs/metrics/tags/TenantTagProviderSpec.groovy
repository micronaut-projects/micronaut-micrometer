package io.micronaut.docs.metrics.tags

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

@Property(name = "spec.name", value = "TenantTagProviderSpec")
@MicronautTest
class TenantTagProviderSpec extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    MeterRegistry meterRegistry

    void "the tenant tag is added to the HTTP metrics"() {
        when: 'a known tenant, and one that is reported as other'
        client.toBlocking().retrieve(HttpRequest.GET("/tenants").header("X-Tenant", "acme"))
        client.toBlocking().retrieve(HttpRequest.GET("/tenants").header("X-Tenant", "initech"))

        then:
        meterRegistry.get("http.client.requests").tags("tenant", "acme").timer().count() == 1
        meterRegistry.get("http.client.requests").tags("tenant", "other").timer().count() == 1

        and: 'the server timers are recorded once the responses were written'
        new PollingConditions(timeout: 5).eventually {
            assert meterRegistry.find("http.server.requests").tags("uri", "/tenants", "tenant", "acme").timer()?.count() == 1
            assert meterRegistry.find("http.server.requests").tags("uri", "/tenants", "tenant", "other").timer()?.count() == 1
        }
    }

    @Requires(property = "spec.name", value = "TenantTagProviderSpec")
    @Controller("/tenants")
    static class TenantController {

        @Get
        String index() {
            "ok"
        }
    }
}
