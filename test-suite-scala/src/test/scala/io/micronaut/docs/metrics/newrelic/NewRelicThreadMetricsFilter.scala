package io.micronaut.docs.metrics.newrelic

// tag::imports[]
import com.newrelic.telemetry.micrometer.NewRelicRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micronaut.context.event.{BeanCreatedEvent, BeanCreatedEventListener}
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "NewRelicThreadMetricsFilterTest")
// tag::class[]
@Singleton
class NewRelicThreadMetricsFilter extends BeanCreatedEventListener[NewRelicRegistry]:

  override def onCreated(event: BeanCreatedEvent[NewRelicRegistry]): NewRelicRegistry =
    val registry = event.getBean
    registry.config().meterFilter(MeterFilter.denyNameStartsWith("jvm.threads"))
    registry
// end::class[]
