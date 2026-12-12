package io.micronaut.docs.metrics.tags;

// tag::imports[]
import io.micrometer.core.instrument.Tag;
import io.micronaut.configuration.metrics.binder.web.HttpMetricsTagProvider;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Set;
// end::imports[]

import io.micronaut.context.annotation.Requires;

@Requires(property = "spec.name", value = "TenantTagProviderTest")
// tag::class[]
@Singleton
public class TenantTagProvider implements HttpMetricsTagProvider {

    // a fixed set of values keeps the cardinality of the tag low
    private static final Set<String> TENANTS = Set.of("acme", "globex");

    @Override
    public Iterable<Tag> getTags(HttpRequest<?> request, HttpResponse<?> response, Throwable throwable) {
        String tenant = request.getHeaders().get("X-Tenant");
        String value;
        if (tenant == null) {
            value = "none";
        } else if (TENANTS.contains(tenant)) {
            value = tenant;
        } else {
            value = "other";
        }
        return List.of(Tag.of("tenant", value));
    }
}
// end::class[]
