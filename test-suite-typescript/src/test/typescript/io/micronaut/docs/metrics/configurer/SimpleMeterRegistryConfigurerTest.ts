import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { CompositeMeterRegistry } from "java:io.micrometer.core.instrument.composite";
import { SimpleMeterRegistry } from "java:io.micrometer.core.instrument.simple";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "SimpleMeterRegistryConfigurerTest" })
@MicronautTest
export class SimpleMeterRegistryConfigurerTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Test
    theConfigurerIsAppliedToTheSimpleMeterRegistry(): void {
        // the SimpleMeterRegistry is the default registry of the composite when no other registry is configured
        const composite = this.meterRegistry as CompositeMeterRegistry;
        const simpleMeterRegistry = [...composite.getRegistries()].find(registry => registry instanceof SimpleMeterRegistry);

        this.meterRegistry.counter("configurer.test").increment();

        const counter = simpleMeterRegistry!.get("configurer.test").tags("key", "value").counter();
        Assertions.assertEquals(1.0, counter.count());
    }
}
