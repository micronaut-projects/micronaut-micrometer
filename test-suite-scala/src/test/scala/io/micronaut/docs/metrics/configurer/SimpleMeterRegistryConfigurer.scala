package io.micronaut.docs.metrics.configurer

// tag::imports[]
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.configuration.metrics.aggregator.MeterRegistryConfigurer
import io.micronaut.configuration.metrics.annotation.RequiresMetrics
import io.micronaut.core.annotation.Order
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "SimpleMeterRegistryConfigurerTest")
// tag::class[]
@Order(Int.MaxValue)
@Singleton
@RequiresMetrics
class SimpleMeterRegistryConfigurer extends MeterRegistryConfigurer[SimpleMeterRegistry]:

  override def configure(meterRegistry: SimpleMeterRegistry): Unit =
    meterRegistry.config().commonTags("key", "value")

  override def getType: Class[SimpleMeterRegistry] = classOf[SimpleMeterRegistry]
// end::class[]
