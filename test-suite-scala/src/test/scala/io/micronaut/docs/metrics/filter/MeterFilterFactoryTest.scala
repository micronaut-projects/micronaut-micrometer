package io.micronaut.docs.metrics.filter

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.{assertEquals, assertNull}
import org.junit.jupiter.api.Test

@Property(name = "spec.name", value = "MeterFilterFactoryTest")
@MicronautTest
class MeterFilterFactoryTest(meterRegistry: MeterRegistry):

  @Test
  def theCommonTagIsAddedToEveryMeter(): Unit =
    assertEquals("demo", meterRegistry.counter("filter.test").getId.getTag("scope"))

  @Test
  def theMethodTagOfTheServerRequestsMeterIsRenamed(): Unit =
    val timer = meterRegistry.timer("http.server.requests", "method", "GET")
    assertEquals("GET", timer.getId.getTag("httpmethod"))
    assertNull(timer.getId.getTag("method"))
