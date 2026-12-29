package io.micronaut.docs.metrics.exception

import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.{Controller, Get}

@Requires(property = "spec.name", value = "OutOfStockExceptionTest")
@Controller("/stock")
class StockController:

  @Get("/{name}")
  def stock(name: String): Int = throw OutOfStockException()
