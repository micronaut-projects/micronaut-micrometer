// tag::imports[]
import { NewRelicRegistry } from "java:com.newrelic.telemetry.micrometer";
import { MeterFilter } from "java:io.micrometer.core.instrument.config";
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { Requires } from "java:io.micronaut.context.annotation";

@Requires({ property: "spec.name", value: "NewRelicThreadMetricsFilterTest" })
// tag::class[]
@Singleton
export class NewRelicThreadMetricsFilter implements BeanCreatedEventListener<NewRelicRegistry> {

    onCreated(event: BeanCreatedEvent<NewRelicRegistry>): NewRelicRegistry {
        const registry = event.getBean();
        registry.config().meterFilter(MeterFilter.denyNameStartsWith("jvm.threads"));
        return registry;
    }
}
// end::class[]
