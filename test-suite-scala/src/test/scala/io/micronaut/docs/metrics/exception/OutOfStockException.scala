package io.micronaut.docs.metrics.exception

// tag::imports[]
import io.micronaut.http.{HttpResponse, HttpResponseProvider}
// end::imports[]

// tag::class[]
class OutOfStockException extends RuntimeException, HttpResponseProvider:

  override def getResponse: HttpResponse[?] = HttpResponse.ok(0)
// end::class[]
