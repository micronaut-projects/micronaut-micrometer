package io.micronaut.configuration.metrics.binder.logging

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.LoggerContextListener
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.logging.LogbackMetrics
import io.micrometer.core.instrument.cumulative.CumulativeCounter
import io.micrometer.core.instrument.simple.SimpleConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import org.slf4j.LoggerFactory
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

import static io.micronaut.configuration.metrics.micrometer.MeterRegistryFactory.MICRONAUT_METRICS_BINDERS
import static io.micronaut.configuration.metrics.micrometer.MeterRegistryFactory.MICRONAUT_METRICS_ENABLED

class LogbackMeterRegistryBinderFactorySpec extends Specification {

    void "test getting the beans manually"() {
        when:
        def binder = new LogbackMeterRegistryBinderFactory()

        then:
        binder.logbackMetrics()
    }

    void "logback metrics do not recurse when counter emits an async log event"() {
        given:
        def logger = LoggerFactory.getLogger("logback-binder-recursion-test")
        LogbackMetrics binder = new LogbackMeterRegistryBinderFactory().logbackMetrics()
        def registry = new AsyncLoggingCounterRegistry()
        binder.bindTo(registry)

        when:
        logger.info("primary event")

        then:
        !registry.awaitAsyncLog()
        registry.get("logback.events").tags("level", "info").functionCounter().count() == 1d

        cleanup:
        binder.close()
        registry.close()
    }

    void "test getting the beans"() {
        when:
        ApplicationContext context = ApplicationContext.run()

        then:
        context.containsBean(LogbackMeterRegistryBinderFactory)
        context.containsBean(LogbackMetrics)

        cleanup:
        context.close()
    }

    void "closing the context removes the turbo filter and the reset listeners"() {
        given:
        def loggerContext = LoggerFactory.getILoggerFactory()
        def filtersBefore = loggerContext.turboFilterList.toList()
        def listenersBefore = loggerContext.copyOfListenerList
        ApplicationContext context = ApplicationContext.run()
        context.getBean(MeterRegistry)
        MicronautLogbackMetrics logbackMetrics = (MicronautLogbackMetrics) context.getBean(LogbackMetrics)
        def added = loggerContext.turboFilterList.findAll { !filtersBefore.contains(it) }

        expect:
        added.size() == 1
        added[0] instanceof MicronautLogbackMetrics.MetricsTurboFilter
        loggerContext.copyOfListenerList.contains(logbackMetrics.@resetListener)

        when:
        context.close()

        then: 'the Logback context holds the same filters and listeners as before the start, the superclass listener included'
        !loggerContext.turboFilterList.contains(added[0])
        loggerContext.turboFilterList.toList() == filtersBefore
        loggerContext.copyOfListenerList == listenersBefore
    }

    void "restarting the context does not add listeners to the Logback context"() {
        given:
        def loggerContext = LoggerFactory.getILoggerFactory()
        def listenersBefore = loggerContext.copyOfListenerList

        when:
        3.times {
            ApplicationContext context = ApplicationContext.run()
            context.getBean(MeterRegistry)
            context.close()
        }

        then:
        loggerContext.copyOfListenerList == listenersBefore
    }

    @Unroll
    void "test getting the beans #cfg #setting"() {
        when:
        ApplicationContext context = ApplicationContext.run([(cfg): setting])

        then:
        context.findBean(LogbackMeterRegistryBinderFactory).isPresent() == setting
        context.findBean(LogbackMetrics).isPresent() == setting

        cleanup:
        context.close()

        where:
        cfg                                            | setting
        MICRONAUT_METRICS_ENABLED                      | true
        MICRONAUT_METRICS_ENABLED                      | false
        MICRONAUT_METRICS_BINDERS + ".logback.enabled" | true
        MICRONAUT_METRICS_BINDERS + ".logback.enabled" | false
    }

    void "logback metrics close removes filters and reset listener"() {
        given:
        def loggerContext = newLoggerContext()
        def binder = new MicronautLogbackMetrics([], loggerContext)
        def registry = new SimpleMeterRegistry()

        when:
        binder.bindTo(registry)

        then: 'only the listener of this class is registered, not the one of the LogbackMetrics constructor'
        binder.@metricsTurboFilters.size() == 1
        loggerContext.getTurboFilterList().size() == 1
        loggerContext.getCopyOfListenerList() == [binder.@resetListener]

        when:
        binder.close()
        loggerContext.reset()

        then:
        binder.@metricsTurboFilters.isEmpty()
        loggerContext.getTurboFilterList().isEmpty()
        loggerContext.getCopyOfListenerList().isEmpty()

        cleanup:
        registry.close()
        loggerContext.stop()
    }

    void "closing a binder keeps the reset listener of a binder created alongside it"() {
        given: 'two binders created on the same Logback context, which records the listeners added and removed'
        def loggerContext = new RecordingLoggerContext()
        def logger = loggerContext.getLogger("logback-binder-overlap-test")
        def first = new MicronautLogbackMetrics([], loggerContext)
        def firstChanges = loggerContext.takeChanges()
        def second = new MicronautLogbackMetrics([], loggerContext)
        def secondChanges = loggerContext.takeChanges()
        def firstRegistry = new SimpleMeterRegistry()
        def secondRegistry = new SimpleMeterRegistry()
        first.bindTo(firstRegistry)
        second.bindTo(secondRegistry)

        expect: 'each binder adds only its own reset listener to the shared context, and removes none'
        firstChanges == [['add', first.@resetListener]]
        secondChanges == [['add', second.@resetListener]]
        loggerContext.getCopyOfListenerList() == [first.@resetListener, second.@resetListener]

        when: 'the second binder is closed and the context is reset'
        second.close()
        loggerContext.reset()
        logger.info("after reset")

        then: 'the first binder re-added its turbo filter and still counts'
        loggerContext.getCopyOfListenerList() == [first.@resetListener]
        loggerContext.getTurboFilterList().toList() == first.@metricsTurboFilters.values().toList()
        firstRegistry.get("logback.events").tags("level", "info").functionCounter().count() == 1d
        secondRegistry.get("logback.events").tags("level", "info").functionCounter().count() == 0d

        cleanup:
        first.close()
        firstRegistry.close()
        secondRegistry.close()
        loggerContext.stop()
    }

    void "logback metrics bind same registry once"() {
        given:
        def loggerContext = newLoggerContext()
        def logger = loggerContext.getLogger("logback-binder-repeat-bind-test")
        def binder = new MicronautLogbackMetrics([], loggerContext)
        def registry = new SimpleMeterRegistry()

        when:
        binder.bindTo(registry)
        binder.bindTo(registry)
        logger.info("primary event")

        then:
        binder.@metricsTurboFilters.size() == 1
        loggerContext.getTurboFilterList().findAll { it instanceof MicronautLogbackMetrics.MetricsTurboFilter }.size() == 1
        registry.get("logback.events").tags("level", "info").functionCounter().count() == 1d

        cleanup:
        binder.close()
        registry.close()
        loggerContext.stop()
    }

    private static newLoggerContext() {
        LoggerFactory.getILoggerFactory().class.getDeclaredConstructor().newInstance()
    }

    /**
     * A Logback context that records the listeners added to and removed from it.
     */
    private static final class RecordingLoggerContext extends LoggerContext {
        private final List<List<Object>> changes = []

        @Override
        void addListener(LoggerContextListener listener) {
            changes << ['add', listener]
            super.addListener(listener)
        }

        @Override
        void removeListener(LoggerContextListener listener) {
            changes << ['remove', listener]
            super.removeListener(listener)
        }

        List<List<Object>> takeChanges() {
            def taken = new ArrayList<>(changes)
            changes.clear()
            taken
        }
    }

    private static final class AsyncLoggingCounterRegistry extends SimpleMeterRegistry {
        private final AtomicBoolean asyncLogged = new AtomicBoolean()
        private final CountDownLatch asyncLogLatch = new CountDownLatch(1)

        AsyncLoggingCounterRegistry() {
            super(SimpleConfig.DEFAULT, io.micrometer.core.instrument.Clock.SYSTEM)
        }

        @Override
        protected Counter newCounter(Meter.Id id) {
            return new CumulativeCounter(id) {
                @Override
                void increment(double amount) {
                    super.increment(amount)
                    if (asyncLogged.compareAndSet(false, true)) {
                        Thread.start {
                            LoggerFactory.getLogger("logback-binder-recursion-test").info("counter emitted event")
                            asyncLogLatch.countDown()
                        }
                    }
                }
            }
        }

        boolean awaitAsyncLog() {
            asyncLogLatch.await(5, TimeUnit.SECONDS)
        }
    }
}
