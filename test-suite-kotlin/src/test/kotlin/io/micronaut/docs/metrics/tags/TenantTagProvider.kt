package io.micronaut.docs.metrics.tags

// tag::imports[]
import io.micrometer.core.instrument.Tag
import io.micronaut.configuration.metrics.binder.web.HttpMetricsTagProvider
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "TenantTagProviderTest")
// tag::class[]
@Singleton
class TenantTagProvider : HttpMetricsTagProvider {

    override fun getTags(request: HttpRequest<*>, response: HttpResponse<*>?, throwable: Throwable?): Iterable<Tag> {
        val tenant = request.headers["X-Tenant"]
        val value = when (tenant) {
            null -> "none"
            in TENANTS -> tenant
            else -> "other"
        }
        return listOf(Tag.of("tenant", value))
    }

    companion object {
        // a fixed set of values keeps the cardinality of the tag low
        private val TENANTS = setOf("acme", "globex")
    }
}
// end::class[]
