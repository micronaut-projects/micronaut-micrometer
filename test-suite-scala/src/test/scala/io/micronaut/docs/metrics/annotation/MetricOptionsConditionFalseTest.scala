package io.micronaut.docs.metrics.annotation

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.search.MeterNotFoundException
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@Property(name = "property", value = "false")
@MicronautTest
class MetricOptionsConditionFalseTest(meterRegistry: MeterRegistry, conditionExample: MetricOptionsConditionExample):

  @Test
  def metricIsNotPublishedWhenTheConditionIsFalse(): Unit =
    conditionExample.doSomething()

    assertThrows(classOf[MeterNotFoundException], () => meterRegistry.get("do_something_conditionally").timer())
