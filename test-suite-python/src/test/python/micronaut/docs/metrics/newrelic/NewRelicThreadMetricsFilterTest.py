from typing import Annotated

from com.newrelic.telemetry.micrometer import NewRelicRegistry
from io.micrometer.core.instrument import MeterRegistry
from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@Property(name="spec.name", value="NewRelicThreadMetricsFilterTest")
@Property(name="micronaut.metrics.export.newrelic.enabled", value="true")
@Property(name="micronaut.metrics.export.newrelic.apiKey", value="test-api-key")
@Property(name="micronaut.metrics.export.newrelic.uri", value="http://localhost:1")
@Property(name="micronaut.metrics.export.newrelic.step", value="PT1H")
@MicronautTest
class NewRelicThreadMetricsFilterTest:
    meterRegistry: Annotated[MeterRegistry, Inject]
    newRelicRegistry: Annotated[NewRelicRegistry, Inject]

    @Test
    def test_the_thread_meters_are_only_excluded_from_new_relic(self):
        assert self.meterRegistry.find("jvm.threads.live").gauge() is not None
        assert self.newRelicRegistry.find("jvm.threads.live").gauge() is None
        assert self.newRelicRegistry.find("jvm.memory.used").gauge() is not None
