import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class IndexControllerTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private meterRegistry!: MeterRegistry;

    @Test
    async theCustomCounterIsIncrementedOnEveryRequest(): Promise<void> {
        Assertions.assertEquals("Hello Fred", await this.client.retrieve("/hello/Fred"));

        const counter = this.meterRegistry.get("web.access")
            .tags("controller", "index", "action", "hello")
            .counter();
        Assertions.assertEquals(1.0, counter.count());
    }
}
