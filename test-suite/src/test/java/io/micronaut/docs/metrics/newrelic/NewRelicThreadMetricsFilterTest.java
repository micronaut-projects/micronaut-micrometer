package io.micronaut.docs.metrics.newrelic;

import com.newrelic.telemetry.micrometer.NewRelicRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@Property(name = "spec.name", value = "NewRelicThreadMetricsFilterTest")
@Property(name = "micronaut.metrics.export.newrelic.enabled", value = "true")
@Property(name = "micronaut.metrics.export.newrelic.apiKey", value = "test-api-key")
@Property(name = "micronaut.metrics.export.newrelic.uri", value = "http://localhost:1")
@Property(name = "micronaut.metrics.export.newrelic.step", value = "PT1H")
@MicronautTest
class NewRelicThreadMetricsFilterTest {

    @Inject
    MeterRegistry meterRegistry;

    @Inject
    NewRelicRegistry newRelicRegistry;

    @Test
    void theThreadMetersAreOnlyExcludedFromNewRelic() {
        assertNotNull(meterRegistry.find("jvm.threads.live").gauge());
        assertNull(newRelicRegistry.find("jvm.threads.live").gauge());
        assertNotNull(newRelicRegistry.find("jvm.memory.used").gauge());
    }
}
