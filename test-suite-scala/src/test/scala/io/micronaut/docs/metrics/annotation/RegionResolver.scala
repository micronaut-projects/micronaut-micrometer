package io.micronaut.docs.metrics.annotation

// tag::imports[]
import io.micrometer.common.annotation.ValueResolver
import jakarta.inject.Singleton
// end::imports[]

// tag::class[]
@Singleton
class RegionResolver extends ValueResolver:

  override def resolve(parameter: Object): String =
    parameter match
      case Order(region) => region
      case _ => ""
// end::class[]
