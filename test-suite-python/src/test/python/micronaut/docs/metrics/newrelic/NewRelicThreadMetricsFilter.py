from micronaut.context.annotation import Requires

# tag::imports[]
from com.newrelic.telemetry.micrometer import NewRelicRegistry
from io.micrometer.core.instrument.config import MeterFilter
from jakarta.inject import Singleton
from micronaut.context.event import BeanCreatedEvent, BeanCreatedEventListener
# end::imports[]


@Requires(property="spec.name", value="NewRelicThreadMetricsFilterTest")
# tag::class[]
@Singleton
class NewRelicThreadMetricsFilter(BeanCreatedEventListener[NewRelicRegistry]):

    def onCreated(self, event: BeanCreatedEvent[NewRelicRegistry]) -> NewRelicRegistry:
        registry = event.getBean()
        registry.config().meterFilter(MeterFilter.denyNameStartsWith("jvm.threads"))
        return registry
# end::class[]
