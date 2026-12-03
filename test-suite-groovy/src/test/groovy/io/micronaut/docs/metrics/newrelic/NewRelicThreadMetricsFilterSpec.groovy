package io.micronaut.docs.metrics.newrelic

import com.newrelic.telemetry.micrometer.NewRelicRegistry
import io.micrometer.core.instrument.MeterRegistry
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@Property(name = "spec.name", value = "NewRelicThreadMetricsFilterSpec")
@Property(name = "micronaut.metrics.export.newrelic.enabled", value = "true")
@Property(name = "micronaut.metrics.export.newrelic.apiKey", value = "test-api-key")
@Property(name = "micronaut.metrics.export.newrelic.uri", value = "http://localhost:1")
@Property(name = "micronaut.metrics.export.newrelic.step", value = "PT1H")
@MicronautTest
class NewRelicThreadMetricsFilterSpec extends Specification {

    @Inject
    MeterRegistry meterRegistry

    @Inject
    NewRelicRegistry newRelicRegistry

    void "the thread meters are only excluded from New Relic"() {
        expect:
        meterRegistry.find("jvm.threads.live").gauge() != null
        newRelicRegistry.find("jvm.threads.live").gauge() == null
        newRelicRegistry.find("jvm.memory.used").gauge() != null
    }
}
