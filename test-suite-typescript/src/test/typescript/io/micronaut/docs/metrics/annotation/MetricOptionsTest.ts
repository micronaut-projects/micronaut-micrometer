import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MetricOptionsConditionExample } from "./MetricOptionsConditionExample";
import { MetricOptionsFilterTaggersExample } from "./MetricOptionsFilterTaggersExample";

@Property({ name: "property", value: "true" })
@MicronautTest
export class MetricOptionsTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private filterTaggersExample!: MetricOptionsFilterTaggersExample;

    @Inject
    private conditionExample!: MetricOptionsConditionExample;

    @Test
    onlyTheSelectedTaggersAreApplied(): void {
        this.filterTaggersExample.doSomething();

        const timer = this.meterRegistry.get("do_something").tags("method", "doSomething").timer();
        Assertions.assertEquals(1, timer.count());
        Assertions.assertNull(timer.getId().getTag("parameters"));
    }

    @Test
    metricIsPublishedWhenTheConditionIsTrue(): void {
        this.conditionExample.doSomething();

        const timer = this.meterRegistry.get("do_something_conditionally").timer();
        Assertions.assertEquals(1, timer.count());
    }
}
