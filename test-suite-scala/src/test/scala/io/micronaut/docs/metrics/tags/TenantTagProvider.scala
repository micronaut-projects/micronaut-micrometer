package io.micronaut.docs.metrics.tags

// tag::imports[]
import io.micrometer.core.instrument.Tag
import io.micronaut.configuration.metrics.binder.web.HttpMetricsTagProvider
import io.micronaut.http.{HttpRequest, HttpResponse}
import jakarta.inject.Singleton
// end::imports[]
import io.micronaut.context.annotation.Requires

@Requires(property = "spec.name", value = "TenantTagProviderTest")
// tag::class[]
@Singleton
class TenantTagProvider extends HttpMetricsTagProvider:

  // a fixed set of values keeps the cardinality of the tag low
  private val tenants = Set("acme", "globex")

  override def getTags(request: HttpRequest[?], response: HttpResponse[?], throwable: Throwable): java.lang.Iterable[Tag] =
    val tenant = Option(request.getHeaders.get("X-Tenant")) match
      case None => "none"
      case Some(name) if tenants.contains(name) => name
      case Some(_) => "other"
    java.util.List.of(Tag.of("tenant", tenant))
// end::class[]
