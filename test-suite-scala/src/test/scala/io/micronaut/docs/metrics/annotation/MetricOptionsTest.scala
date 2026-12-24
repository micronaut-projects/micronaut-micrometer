package io.micronaut.docs.metrics.annotation

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.{assertEquals, assertNull}
import org.junit.jupiter.api.Test

@Property(name = "property", value = "true")
@MicronautTest
class MetricOptionsTest(
  meterRegistry: MeterRegistry,
  filterTaggersExample: MetricOptionsFilterTaggersExample,
  conditionExample: MetricOptionsConditionExample
):

  @Test
  def onlyTheSelectedTaggersAreApplied(): Unit =
    filterTaggersExample.doSomething()

    val timer = meterRegistry.get("do_something").tags("method", "doSomething").timer()
    assertEquals(1, timer.count())
    assertNull(timer.getId.getTag("parameters"))

  @Test
  def metricIsPublishedWhenTheConditionIsTrue(): Unit =
    conditionExample.doSomething()

    assertEquals(1, meterRegistry.get("do_something_conditionally").timer().count())
