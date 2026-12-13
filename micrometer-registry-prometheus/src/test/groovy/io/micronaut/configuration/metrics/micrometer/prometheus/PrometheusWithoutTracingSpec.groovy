package io.micronaut.configuration.metrics.micrometer.prometheus

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.micronaut.context.ApplicationContext
import io.prometheus.metrics.tracer.common.SpanContext
import spock.lang.Specification

/**
 * Run by the testWithoutTracing task, on a classpath without Micrometer Tracing.
 */
class PrometheusWithoutTracingSpec extends Specification {

    void "the Prometheus registry starts without Micrometer Tracing on the classpath"() {
        when:
        Class.forName('io.micrometer.tracing.Tracer')

        then:
        thrown(ClassNotFoundException)

        when:
        ApplicationContext context = ApplicationContext.run()

        then:
        context.getBean(PrometheusMeterRegistry)
        !context.containsBean(SpanContext)

        cleanup:
        context?.close()
    }
}
