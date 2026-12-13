package io.micronaut.configuration.metrics.micrometer.otlp

import io.micrometer.registry.otlp.ExemplarContextProvider
import io.micrometer.registry.otlp.OtlpMeterRegistry
import io.micronaut.context.ApplicationContext
import spock.lang.Specification

/**
 * Run by the testWithoutTracing task, on a classpath without Micrometer Tracing.
 */
class OtlpWithoutTracingSpec extends Specification {

    void "the OTLP registry starts without Micrometer Tracing on the classpath"() {
        when:
        Class.forName('io.micrometer.tracing.Tracer')

        then:
        thrown(ClassNotFoundException)

        when:
        ApplicationContext context = ApplicationContext.run()

        then:
        context.getBean(OtlpMeterRegistry)
        !context.containsBean(ExemplarContextProvider)

        cleanup:
        context?.close()
    }
}
