import { NewRelicRegistry } from "java:com.newrelic.telemetry.micrometer";
import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "NewRelicThreadMetricsFilterTest" })
@Property({ name: "micronaut.metrics.export.newrelic.enabled", value: "true" })
@Property({ name: "micronaut.metrics.export.newrelic.apiKey", value: "test-api-key" })
@Property({ name: "micronaut.metrics.export.newrelic.uri", value: "http://localhost:1" })
@Property({ name: "micronaut.metrics.export.newrelic.step", value: "PT1H" })
@MicronautTest
export class NewRelicThreadMetricsFilterTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private newRelicRegistry!: NewRelicRegistry;

    @Test
    theThreadMetersAreOnlyExcludedFromNewRelic(): void {
        Assertions.assertNotNull(this.meterRegistry.find("jvm.threads.live").gauge());
        Assertions.assertNull(this.newRelicRegistry.find("jvm.threads.live").gauge());
        Assertions.assertNotNull(this.newRelicRegistry.find("jvm.memory.used").gauge());
    }
}
