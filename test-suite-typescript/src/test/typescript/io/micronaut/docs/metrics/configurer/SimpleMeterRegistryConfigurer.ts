import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { SimpleMeterRegistry } from "java:io.micrometer.core.instrument.simple";
import { MeterRegistryConfigurer } from "java:io.micronaut.configuration.metrics.aggregator";
import { RequiresMetrics } from "java:io.micronaut.configuration.metrics.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import type { JavaClassOf } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "SimpleMeterRegistryConfigurerTest" })
// tag::class[]
@Order(Integer.MAX_VALUE)
@Singleton
@RequiresMetrics
export class SimpleMeterRegistryConfigurer implements MeterRegistryConfigurer.Required<SimpleMeterRegistry> {

    configure(meterRegistry: SimpleMeterRegistry): void {
        meterRegistry.config().commonTags("key", "value");
    }

    getType(): JavaClassOf<SimpleMeterRegistry> {
        return SimpleMeterRegistry;
    }
}
// end::class[]
