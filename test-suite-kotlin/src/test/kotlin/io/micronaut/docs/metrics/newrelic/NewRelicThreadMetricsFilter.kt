package io.micronaut.docs.metrics.newrelic

// tag::imports[]
import com.newrelic.telemetry.micrometer.NewRelicRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "NewRelicThreadMetricsFilterTest")
// tag::class[]
@Singleton
class NewRelicThreadMetricsFilter : BeanCreatedEventListener<NewRelicRegistry> {

    override fun onCreated(event: BeanCreatedEvent<NewRelicRegistry>): NewRelicRegistry {
        val registry = event.bean
        registry.config().meterFilter(MeterFilter.denyNameStartsWith("jvm.threads"))
        return registry
    }
}
// end::class[]
