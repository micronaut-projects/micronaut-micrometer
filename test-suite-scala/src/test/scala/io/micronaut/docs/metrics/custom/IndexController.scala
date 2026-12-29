package io.micronaut.docs.metrics.custom

// tag::imports[]
import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.http.annotation.{Controller, Get}
import jakarta.validation.constraints.NotBlank
import reactor.core.publisher.Mono
// end::imports[]

// tag::class[]
@Controller
class IndexController(meterRegistry: MeterRegistry):

  @Get("/hello/{name}")
  def hello(@NotBlank name: String): Mono[String] =
    meterRegistry
      .counter("web.access", "controller", "index", "action", "hello")
      .increment()
    Mono.just(s"Hello $name")
// end::class[]
