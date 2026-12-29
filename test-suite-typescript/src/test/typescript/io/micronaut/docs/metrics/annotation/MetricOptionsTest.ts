import { MeterRegistry, Tag } from "java:io.micrometer.core.instrument";
import { MethodInvocationContext } from "java:io.micronaut.aop";
import { AbstractMethodTagger } from "java:io.micronaut.configuration.metrics.aggregator";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { List } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MetricOptionsConditionExample } from "./MetricOptionsConditionExample";
import { MetricOptionsFilterTaggersExample } from "./MetricOptionsFilterTaggersExample";

/** Applies to every metric whose options do not select other taggers. */
@Requires({ property: "spec.name", value: "MetricOptionsTest" })
@Singleton
export class ParametersTagger extends AbstractMethodTagger {

    protected override buildTags(context: MethodInvocationContext<any, any>): List<Tag> {
        return List.of(Tag.of("parameters", `${context.getParameterValues().length}`));
    }
}

@Property({ name: "spec.name", value: "MetricOptionsTest" })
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

        // no tagger is selected here, so both apply
        const timer = this.meterRegistry.get("do_something_conditionally").tags("method", "doSomething", "parameters", "0").timer();
        Assertions.assertEquals(1, timer.count());
    }
}
