import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { awaitServerCount } from "../timers";

@Requires({ property: "spec.name", value: "TenantTagProviderTest" })
@Controller("/tenants")
export class TenantController {

    @Get
    index(): string {
        return "ok";
    }
}

@Property({ name: "spec.name", value: "TenantTagProviderTest" })
@MicronautTest
export class TenantTagProviderTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private meterRegistry!: MeterRegistry;

    @Test
    async theTenantTagIsAddedToTheHttpMetrics(): Promise<void> {
        await this.client.retrieve(HttpRequest.GET("/tenants").header("X-Tenant", "acme"));
        // a tenant that is not known is reported as other
        await this.client.retrieve(HttpRequest.GET("/tenants").header("X-Tenant", "initech"));

        for (const tenant of ["acme", "other"]) {
            Assertions.assertEquals(1, this.meterRegistry.get("http.client.requests").tags("tenant", tenant).timer().count());
            Assertions.assertEquals(1, await awaitServerCount(this.meterRegistry, "uri", "/tenants", "tenant", tenant));
        }
    }
}
