package io.micronaut.docs.metrics.exception

import io.micronaut.context.annotation.Requires
import io.micronaut.http.{HttpRequest, HttpResponse}
import io.micronaut.http.server.exceptions.ExceptionHandler
import jakarta.inject.Singleton

@Requires(property = "spec.name", value = "OutOfStockExceptionTest")
@Singleton
class OutOfStockExceptionHandler extends ExceptionHandler[OutOfStockException, HttpResponse[?]]:

  override def handle(request: HttpRequest[?], exception: OutOfStockException): HttpResponse[?] =
    exception.getResponse
