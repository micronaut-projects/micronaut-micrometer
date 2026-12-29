package io.micronaut.docs.metrics.annotation

// tag::imports[]
import io.micrometer.core.annotation.Timed
import io.micrometer.core.aop.MeterTag
import jakarta.inject.Singleton
// end::imports[]

// tag::class[]
@Singleton
class OrderService:

  @Timed("orders.lookup")
  @MeterTag("status") // <1>
  @MeterTag(key = "label", expression = "#{ 'tenant-' + #tenant }") // <2>
  def lookup(
    @MeterTag("tenant") tenant: String, // <3>
    @MeterTag(key = "region", resolver = classOf[RegionResolver]) order: Order // <4>
  ): String =
    "shipped"
// end::class[]
