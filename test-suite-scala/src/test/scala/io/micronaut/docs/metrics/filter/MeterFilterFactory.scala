package io.micronaut.docs.metrics.filter

// tag::imports[]
import io.micrometer.core.instrument.Tag
import io.micrometer.core.instrument.config.MeterFilter
import io.micronaut.context.annotation.{Bean, Factory}
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "MeterFilterFactoryTest")
// tag::class[]
@Factory
class MeterFilterFactory:

  /**
   * Add global tags to all metrics.
   *
   * @return meter filter
   */
  @Bean
  @Singleton
  def addCommonTagFilter(): MeterFilter =
    MeterFilter.commonTags(java.util.List.of(Tag.of("scope", "demo")))

  /**
   * Rename a tag key for every metric beginning with a given prefix.
   *
   * This will rename the metric name http.server.requests tag value called `method` to `httpmethod`
   *
   * OLD: http.server.requests ['method':'GET", ...]
   * NEW: http.server.requests ['httpmethod':'GET", ...]
   *
   * @return meter filter
   */
  @Bean
  @Singleton
  def renameFilter(): MeterFilter =
    MeterFilter.renameTag("http.server.requests", "method", "httpmethod")
// end::class[]
