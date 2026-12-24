// tag::imports[]
import { Tag } from "java:io.micrometer.core.instrument";
import { HttpMetricsTagProvider } from "java:io.micronaut.configuration.metrics.binder.web";
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
import { Throwable } from "java:java.lang";
// end::imports[]
import { Requires } from "java:io.micronaut.context.annotation";

@Requires({ property: "spec.name", value: "TenantTagProviderTest" })
// tag::class[]
@Singleton
export class TenantTagProvider implements HttpMetricsTagProvider {

    // a fixed set of values keeps the cardinality of the tag low
    private static readonly TENANTS = new Set(["acme", "globex"]);

    getTags(request: HttpRequest<any>, response: HttpResponse<any> | null, throwable: Throwable | null): Tag[] {
        const tenant = request.getHeaders().get("X-Tenant");
        let value: string;
        if (tenant === null) {
            value = "none";
        } else if (TenantTagProvider.TENANTS.has(tenant)) {
            value = tenant;
        } else {
            value = "other";
        }
        return [Tag.of("tenant", value)];
    }
}
// end::class[]
