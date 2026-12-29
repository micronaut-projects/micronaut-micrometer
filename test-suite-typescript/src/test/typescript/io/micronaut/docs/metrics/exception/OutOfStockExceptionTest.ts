import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { awaitServerCount } from "../timers";

@Property({ name: "spec.name", value: "OutOfStockExceptionTest" })
@MicronautTest
export class OutOfStockExceptionTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private meterRegistry!: MeterRegistry;

    @Test
    async theHandledExceptionIsReportedWithTheStatusOfItsResponse(): Promise<void> {
        const response = (await this.client.exchange(HttpRequest.GET("/stock/apples"), Integer))!;

        Assertions.assertEquals(HttpStatus.OK, response.getStatus());
        Assertions.assertEquals(0, response.body());
        Assertions.assertEquals(1, await awaitServerCount(this.meterRegistry,
            "uri", "/stock/{name}", "exception", "OutOfStockException", "status", "200"));
    }
}
