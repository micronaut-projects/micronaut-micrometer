package io.micronaut.docs.metrics.tags

import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.{Property, Requires}
import io.micronaut.docs.metrics.ServerTimers
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.{Controller, Get}
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Property(name = "spec.name", value = "TenantTagProviderTest")
@MicronautTest
class TenantTagProviderTest(@Client("/") client: HttpClient, meterRegistry: MeterRegistry):

  @Test
  def theTenantTagIsAddedToTheHttpMetrics(): Unit =
    client.toBlocking.exchange(HttpRequest.GET("/tenants").header("X-Tenant", "acme"), classOf[String])
    // a tenant that is not known is reported as other
    client.toBlocking.exchange(HttpRequest.GET("/tenants").header("X-Tenant", "initech"), classOf[String])

    for tenant <- List("acme", "other") do
      assertEquals(1, meterRegistry.get("http.client.requests").tags("tenant", tenant).timer().count())
      assertEquals(1, ServerTimers.awaitCount(meterRegistry, "uri", "/tenants", "tenant", tenant))

@Requires(property = "spec.name", value = "TenantTagProviderTest")
@Controller("/tenants")
class TenantController:

  @Get
  def index(): String = "ok"
