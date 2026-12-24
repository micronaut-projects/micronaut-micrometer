package io.micronaut.docs.metrics.exception

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.docs.metrics.ServerTimers
import io.micronaut.http.{HttpRequest, HttpStatus}
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Property(name = "spec.name", value = "OutOfStockExceptionTest")
@MicronautTest
class OutOfStockExceptionTest(@Client("/") client: HttpClient, meterRegistry: MeterRegistry):

  @Test
  def theHandledExceptionIsReportedWithTheStatusOfItsResponse(): Unit =
    val response = client.toBlocking.exchange(HttpRequest.GET("/stock/apples"), classOf[Integer])
    assertEquals(HttpStatus.OK, response.getStatus)
    assertEquals(0, response.body())

    assertEquals(1, ServerTimers.awaitCount(meterRegistry,
      "uri", "/stock/{name}", "exception", "OutOfStockException", "status", "200"))
