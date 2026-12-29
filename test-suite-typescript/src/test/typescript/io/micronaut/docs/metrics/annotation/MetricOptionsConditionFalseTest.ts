import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MetricOptionsConditionExample } from "./MetricOptionsConditionExample";

@Property({ name: "property", value: "false" })
@MicronautTest
export class MetricOptionsConditionFalseTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private conditionExample!: MetricOptionsConditionExample;

    @Test
    metricIsNotPublishedWhenTheConditionIsFalse(): void {
        this.conditionExample.doSomething();

        Assertions.assertNull(this.meterRegistry.find("do_something_conditionally").timer());
    }
}
