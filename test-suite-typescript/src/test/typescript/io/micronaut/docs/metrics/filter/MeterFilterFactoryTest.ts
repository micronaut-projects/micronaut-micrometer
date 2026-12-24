import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "MeterFilterFactoryTest" })
@MicronautTest
export class MeterFilterFactoryTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Test
    theCommonTagIsAddedToEveryMeter(): void {
        const counter = this.meterRegistry.counter("filter.test");
        Assertions.assertEquals("demo", counter.getId().getTag("scope"));
    }

    @Test
    theMethodTagOfTheServerRequestsMeterIsRenamed(): void {
        const timer = this.meterRegistry.timer("http.server.requests", "method", "GET");

        Assertions.assertEquals("GET", timer.getId().getTag("httpmethod"));
        Assertions.assertNull(timer.getId().getTag("method"));
    }
}
