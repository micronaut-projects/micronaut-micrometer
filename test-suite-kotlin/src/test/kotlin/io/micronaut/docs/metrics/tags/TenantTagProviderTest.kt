package io.micronaut.docs.metrics.tags

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

@Property(name = "spec.name", value = "TenantTagProviderTest")
@MicronautTest
class TenantTagProviderTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var meterRegistry: MeterRegistry

    @Test
    fun theTenantTagIsAddedToTheHttpMetrics() {
        client.toBlocking().retrieve(HttpRequest.GET<Any>("/tenants").header("X-Tenant", "acme"))
        // a tenant that is not known is reported as other
        client.toBlocking().retrieve(HttpRequest.GET<Any>("/tenants").header("X-Tenant", "initech"))

        assertEquals(1, meterRegistry.get("http.client.requests").tags("tenant", "acme").timer().count())
        assertEquals(1, meterRegistry.get("http.client.requests").tags("tenant", "other").timer().count())
        assertEquals(1, awaitServerCount("acme"))
        assertEquals(1, awaitServerCount("other"))
    }

    private fun awaitServerCount(tenant: String): Long {
        // the server timer is recorded once the response was written, and a timer is visible before its first sample
        val search = meterRegistry.find("http.server.requests").tags("uri", "/tenants", "tenant", tenant)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while ((search.timer()?.count() ?: 0L) == 0L && System.nanoTime() < deadline) {
            Thread.onSpinWait()
        }
        val timer = search.timer()
        assertNotNull(timer)
        return timer!!.count()
    }

    @Requires(property = "spec.name", value = "TenantTagProviderTest")
    @Controller("/tenants")
    class TenantController {

        @Get
        fun index() = "ok"
    }
}
