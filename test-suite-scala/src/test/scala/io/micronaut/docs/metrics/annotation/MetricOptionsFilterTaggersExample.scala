package io.micronaut.docs.metrics.annotation

// tag::imports[]
import io.micrometer.core.annotation.Timed
import io.micronaut.configuration.metrics.annotation.MetricOptions
import jakarta.inject.Singleton
// end::imports[]

// tag::class[]
@Singleton
class MetricOptionsFilterTaggersExample:

  @MetricOptions(
    filterTaggers = true, // Specify that not all taggers should be applied
    taggers = Array(classOf[MethodNameTagger]) // Specific taggers to apply
  )
  @Timed("do_something")
  def doSomething(): Unit =
    // ...
    ()
// end::class[]
