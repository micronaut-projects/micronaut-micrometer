package io.micronaut.configuration.metrics.binder.logging

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.logging.Log4j2Metrics
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.impl.Log4jContextFactory
import org.apache.logging.log4j.spi.LoggerContextFactory
import org.apache.logging.slf4j.SLF4JLoggerContextFactory
import spock.lang.Specification

class Log4j2MeterRegistryBinderFactorySpec extends Specification {

    // both Log4j Core and log4j-to-slf4j are on the test classpath: each test selects the Log4j API implementation
    LoggerContextFactory originalFactory = LogManager.factory

    void cleanup() {
        LogManager.factory = originalFactory
    }

    void "log4j2 events are counted when log4j core is the log4j api implementation"() {
        given:
        LogManager.factory = new Log4jContextFactory()
        ApplicationContext ctx = ApplicationContext.run()
        MeterRegistry registry = ctx.getBean(MeterRegistry)
        Logger logger = LogManager.getLogger('log4j2-metrics-test')
        double before = registry.get('log4j2.events').tag('level', 'error').counter().count()

        when:
        logger.error('an error')
        logger.error('another error')

        then:
        ctx.containsBean(Log4j2Metrics)
        ctx.getBeanDefinition(Log4j2Metrics).stringValue(Bean, 'preDestroy').get() == 'close'
        registry.get('log4j2.events').tag('level', 'error').counter().count() == before + 2

        cleanup:
        ctx.close()
    }

    void "log4j2 metrics are not created when the log4j api is routed to slf4j"() {
        given:
        LogManager.factory = new SLF4JLoggerContextFactory()
        ApplicationContext ctx = ApplicationContext.run()

        when:
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        then:
        ctx.isRunning()
        // Log4j Core is on the classpath, but the logger context is not a Log4j Core one
        !(LogManager.getContext(false) instanceof LoggerContext)
        registry != null
        !ctx.containsBean(Log4j2Metrics)
        !registry.find('log4j2.events').meter()

        cleanup:
        ctx.close()
    }

    void "log4j2 metrics can be disabled: #config"() {
        given: 'Log4j Core is the Log4j API implementation, so only the flag keeps the bean out'
        LogManager.factory = new Log4jContextFactory()
        ApplicationContext ctx = ApplicationContext.run(config)

        expect:
        LogManager.getContext(false) instanceof LoggerContext
        !ctx.containsBean(Log4j2Metrics)

        cleanup:
        ctx.close()

        where:
        config << [['micronaut.metrics.binders.log4j2.enabled': false], ['micronaut.metrics.enabled': false]]
    }
}
