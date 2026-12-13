package io.micronaut.configuration.metrics.micrometer

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import javax.management.ListenerNotFoundException
import javax.management.NotificationEmitter
import javax.management.NotificationListener
import java.lang.management.ManagementFactory
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicInteger

import static io.micronaut.core.util.StringUtils.FALSE

class CompositeMeterRegistryConfigurationSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
            'spec.name'                 : 'CompositeMeterRegistryConfigurationSpec',
            'micronaut.metrics.tags.app': 'test-app'
    ])

    void "the composite registry is configured once when there are several registries"() {
        given:
        CompositeMeterRegistry composite = context.getBean(CompositeMeterRegistry)
        EventBinder binder = context.getBean(EventBinder)

        expect:
        composite.registries.size() == 2
        binder.bindCount.get() == 1
    }

    void "meter filters are applied once when there are several registries"() {
        given:
        CompositeMeterRegistry composite = context.getBean(CompositeMeterRegistry)

        expect:
        composite.find('prefix.test.events').counter()
        !composite.find('prefix.prefix.test.events').counter()
        composite.registries.every { MeterRegistry registry ->
            registry.find('prefix.test.events').tag('app', 'test-app').counter() &&
                    !registry.find('prefix.prefix.test.events').counter()
        }
    }

    void "a listener based binder records each event once when there are several registries"() {
        given:
        CompositeMeterRegistry composite = context.getBean(CompositeMeterRegistry)
        EventBinder binder = context.getBean(EventBinder)

        when:
        3.times { binder.fire() }

        then: 'each event is counted once across all the meters the binder registered'
        eventCount(composite) == 3
        composite.registries.every { MeterRegistry registry -> eventCount(registry) == 3 }
    }

    void "closing a context with several registries removes the JVM GC listener, which is registered once"() {
        given: 'a context that binds the JVM GC metrics, whose listeners outlive it, to a composite of two registries'
        ApplicationContext gcContext = ApplicationContext.run([
                'spec.name'                                : 'CompositeMeterRegistryConfigurationSpec',
                'spec.record-gc-listeners'                 : true,
                'micronaut.metrics.binders.logback.enabled': false
        ])
        CompositeMeterRegistry composite = gcContext.getBean(CompositeMeterRegistry)
        RecordingJvmGcMetrics gcMetrics = (RecordingJvmGcMetrics) gcContext.getBean(JvmGcMetrics)
        List<NotificationEmitter> emitters = ManagementFactory.garbageCollectorMXBeans
                .findAll { it instanceof NotificationEmitter } as List<NotificationEmitter>

        expect: 'the composite bound the GC metrics once, so one listener was registered on each GC bean'
        composite.registries.size() == 2
        !emitters.isEmpty()
        gcMetrics.listeners.size() == 1

        when:
        gcContext.close()

        then: 'closing JvmGcMetrics removed every listener it registered, so none keeps the composite reachable'
        gcMetrics.listeners.every { NotificationListener listener ->
            emitters.every { NotificationEmitter emitter -> !isRegistered(emitter, listener) }
        }

        cleanup: 'a failed assertion leaves neither the context nor its JVM-wide GC listeners behind for later tests'
        if (gcContext?.running) {
            gcContext.close()
        }
        gcMetrics?.listeners?.each { NotificationListener listener ->
            emitters?.each { NotificationEmitter emitter -> isRegistered(emitter, listener) }
        }
    }

    /**
     * Checks whether a listener is still registered on an emitter. A listener that is found is removed.
     *
     * @param emitter The GC bean
     * @param listener The listener
     * @return Whether the listener was still registered
     */
    private static boolean isRegistered(NotificationEmitter emitter, NotificationListener listener) {
        try {
            emitter.removeNotificationListener(listener)
            true
        } catch (ListenerNotFoundException ignored) {
            false
        }
    }

    private static double eventCount(MeterRegistry registry) {
        registry.meters
                .findAll { it.id.name.endsWith('test.events') }
                .sum(0d) { ((Counter) it).count() } as double
    }

    /**
     * A binder that, like JvmGcMetrics, registers a listener on each call to bindTo.
     */
    static class EventBinder implements MeterBinder {
        final AtomicInteger bindCount = new AtomicInteger()
        final List<Runnable> listeners = []

        @Override
        void bindTo(MeterRegistry registry) {
            bindCount.incrementAndGet()
            Counter counter = Counter.builder('test.events').register(registry)
            listeners << ({ counter.increment() } as Runnable)
        }

        void fire() {
            listeners*.run()
        }
    }

    /**
     * JvmGcMetrics that records the GC notification listener registered by each call to bindTo.
     */
    static class RecordingJvmGcMetrics extends JvmGcMetrics {
        final List<NotificationListener> listeners = []

        @Override
        void bindTo(MeterRegistry registry) {
            super.bindTo(registry)
            Field field = JvmGcMetrics.getDeclaredField('gcNotificationListener')
            field.accessible = true
            listeners << (NotificationListener) field.get(this)
        }
    }

    /**
     * Replaces the JvmGcMetrics bean by one that records its listeners, keeping the bean's preDestroy close.
     */
    @Singleton
    @Requires(property = 'spec.record-gc-listeners', value = 'true', defaultValue = FALSE)
    static class RecordGcListeners implements BeanCreatedEventListener<JvmGcMetrics> {
        @Override
        JvmGcMetrics onCreated(BeanCreatedEvent<JvmGcMetrics> event) {
            new RecordingJvmGcMetrics()
        }
    }

    @Factory
    @Requires(property = 'spec.name', value = 'CompositeMeterRegistryConfigurationSpec', defaultValue = FALSE)
    static class CompositeMeterRegistryConfigurationSpecFactory {

        @Singleton
        @Named('first')
        SimpleMeterRegistry firstRegistry() {
            new SimpleMeterRegistry()
        }

        @Singleton
        @Named('second')
        SimpleMeterRegistry secondRegistry() {
            new SimpleMeterRegistry()
        }

        @Singleton
        EventBinder eventBinder() {
            new EventBinder()
        }

        @Singleton
        MeterFilter prefixFilter() {
            new MeterFilter() {
                @Override
                Meter.Id map(Meter.Id id) {
                    id.withName('prefix.' + id.name)
                }
            }
        }
    }
}
