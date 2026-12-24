package io.micronaut.docs.metrics.annotation

import io.micrometer.core.instrument.{MeterRegistry, Tag}
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.configuration.metrics.aggregator.AbstractMethodTagger
import io.micronaut.context.annotation.{Property, Requires}
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.{assertEquals, assertNull}
import org.junit.jupiter.api.Test

@Property(name = "spec.name", value = "MetricOptionsTest")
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

    // the condition example does not filter, so it has the tags of both taggers
    conditionExample.doSomething()
    val unfiltered = meterRegistry.get("do_something_conditionally").timer()
    assertEquals("0", unfiltered.getId.getTag("parameters"))

  @Test
  def metricIsPublishedWhenTheConditionIsTrue(): Unit =
    val before = count("do_something_conditionally")
    conditionExample.doSomething()

    assertEquals(before + 1, count("do_something_conditionally"))

  private def count(name: String): Long =
    Option(meterRegistry.find(name).timer()).fold(0L)(_.count())

/** A second tagger, which the example must leave out. */
@Singleton
@Requires(property = "spec.name", value = "MetricOptionsTest")
class ParametersTagger extends AbstractMethodTagger:

  override def buildTags(context: MethodInvocationContext[Object, Object]): java.util.List[Tag] =
    java.util.List.of(Tag.of("parameters", context.getParameterValues.length.toString))
