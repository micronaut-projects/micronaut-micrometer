package io.micronaut.configuration.metrics.binder.system

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.TimeGauge
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.DefaultBeanDefinitionsProvider
import io.micronaut.context.event.StartupEvent
import io.micronaut.runtime.EmbeddedApplication
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.TimeUnit

class StartupTimeMetricsSpec extends Specification {

    void "started and ready time are registered when the server starts"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer)
        MeterRegistry registry = server.applicationContext.getBean(MeterRegistry)

        when:
        TimeGauge started = registry.find('application.started.time').timeGauge()
        TimeGauge ready = registry.find('application.ready.time').timeGauge()

        then:
        started
        ready
        started.value(TimeUnit.MILLISECONDS) > 0
        ready.value(TimeUnit.MILLISECONDS) >= started.value(TimeUnit.MILLISECONDS)
        started.id.description == 'Time taken to start the application'
        started.id.getTag('main.application.class') == ready.id.getTag('main.application.class')

        cleanup:
        server.close()
    }

    void "ready time is not registered before an embedded application starts"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        expect: 'the netty server is on the classpath but not started'
        registry.find('application.started.time').timeGauge()
        !registry.find('application.ready.time').timeGauge()

        cleanup:
        ctx.close()
    }

    void "ready time is the started time when the application has no embedded application"() {
        given:
        ApplicationContext ctx = ApplicationContext.builder()
                .beanDefinitionsProvider { ClassLoader classLoader ->
                    new DefaultBeanDefinitionsProvider().provide(classLoader)
                            .findAll { !EmbeddedApplication.isAssignableFrom(it.beanType) }
                }
                .start()
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        TimeGauge started = registry.find('application.started.time').timeGauge()
        TimeGauge ready = registry.find('application.ready.time').timeGauge()

        then:
        !ctx.containsBean(EmbeddedApplication)
        started
        ready
        started.value(TimeUnit.MILLISECONDS) > 0
        ready.value(TimeUnit.MILLISECONDS) == started.value(TimeUnit.MILLISECONDS)

        cleanup:
        ctx.close()
    }

    @Unroll
    void "the main class is read from the launch command: #command"() {
        expect:
        StartupTimeMetrics.mainApplicationClass(command, classPath) == expected

        where:
        command                              | classPath                         | expected
        'com.example.Application --port 80'  | 'build/classes:lib/core.jar'      | 'com.example.Application'
        'Application'                        | '.'                               | 'Application'
        'service --port 80'                  | 'service'                         | null
        'service'                            | 'service'                         | null
        'build/libs/service.jar --port 80'   | 'build/libs/service.jar'          | null
        'my app.jar --port 80'               | 'my app.jar'                      | null
        'my app.jar'                         | 'my app.jar'                      | null
        'my service --port 80'               | 'my service'                      | null
        'services --port 80'                 | 'service'                         | 'services'
        'service.jar'                        | null                              | null
        'app/com.example.Application'        | 'app'                             | null
        ''                                   | 'build/classes'                   | null
        null                                 | null                              | null
    }

    void "the main class tag is the class the application was launched with"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()
        MeterRegistry registry = ctx.getBean(MeterRegistry)
        String expected = System.getProperty('sun.java.command').trim().split(/\s+/)[0]

        expect: 'the test JVM is launched with a main class'
        registry.find('application.started.time').timeGauge().id.getTag('main.application.class') == expected

        cleanup:
        ctx.close()
    }

    void "gauges are registered whether the registry is bound before or after the events"() {
        given:
        ApplicationContext ctx = ApplicationContext.builder().start()
        StartupTimeMetrics metrics = new StartupTimeMetrics(ctx)
        MeterRegistry early = new SimpleMeterRegistry()
        MeterRegistry late = new SimpleMeterRegistry()

        when:
        metrics.bindTo(early)
        metrics.onApplicationEvent(new StartupEvent(ctx))

        then:
        early.find('application.started.time').timeGauge()
        !early.find('application.ready.time').timeGauge()

        when:
        metrics.ready(StartupTimeMetrics.uptimeMillis())
        metrics.bindTo(late)

        then:
        early.find('application.ready.time').timeGauge()
        late.find('application.started.time').timeGauge()
        late.find('application.ready.time').timeGauge()

        cleanup:
        ctx.close()
    }

    void "startup time metrics can be disabled: #config"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, config)

        expect:
        !server.applicationContext.containsBean(StartupTimeMetrics)
        !server.applicationContext.containsBean(ApplicationReadyTimeMetrics)
        server.applicationContext.findBean(MeterRegistry).map { it.find('application.started.time').timeGauge() == null }.orElse(true)

        cleanup:
        server.close()

        where:
        config << [['micronaut.metrics.binders.startup.enabled': false], ['micronaut.metrics.enabled': false]]
    }
}
