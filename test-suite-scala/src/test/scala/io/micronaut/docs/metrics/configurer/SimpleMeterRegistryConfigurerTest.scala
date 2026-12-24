package io.micronaut.docs.metrics.configurer

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.{assertEquals, assertInstanceOf}
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters.*

@Property(name = "spec.name", value = "SimpleMeterRegistryConfigurerTest")
@MicronautTest
class SimpleMeterRegistryConfigurerTest(meterRegistry: MeterRegistry):

  @Test
  def theConfigurerIsAppliedToTheSimpleMeterRegistry(): Unit =
    // the SimpleMeterRegistry is the default registry of the composite when no other registry is configured
    val composite = assertInstanceOf(classOf[CompositeMeterRegistry], meterRegistry)
    val simpleMeterRegistry = composite.getRegistries.asScala
      .collectFirst { case registry: SimpleMeterRegistry => registry }
      .get

    meterRegistry.counter("configurer.test").increment()

    val counter = simpleMeterRegistry.get("configurer.test").tags("key", "value").counter()
    assertEquals(1.0, counter.count())
