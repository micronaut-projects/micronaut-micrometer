package io.micronaut.configuration.metrics.filter

import io.micrometer.core.instrument.DistributionSummary
import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.PropertySource
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.ConfigurationException
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.TimeUnit

class PropertiesMeterFilterSpec extends Specification {

    void "the filter does not exist when nothing is configured"() {
        given:
        ApplicationContext ctx = ApplicationContext.run()

        expect:
        !ctx.containsBean(PropertiesMeterFilter)

        cleanup:
        ctx.close()
    }

    void "the filter does not exist when metrics are disabled"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.enabled'           : false,
                'micronaut.metrics.enable.jvm'        : false
        ])

        expect:
        !ctx.containsBean(PropertiesMeterFilter)

        cleanup:
        ctx.close()
    }

    void "meters can be disabled by name prefix and the most specific prefix wins"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.enable.jvm'       : false,
                'micronaut.metrics.enable.jvm.memory': true,
                'micronaut.metrics.enable.custom.one': 'false'
        ])
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        registry.counter('custom.one').increment()
        registry.counter('custom.one.child').increment()
        registry.counter('custom.onemore').increment()
        registry.counter('custom.two').increment()

        then:
        ctx.containsBean(PropertiesMeterFilter)
        registry.find('jvm.memory.used').gauges()
        !registry.find('jvm.threads.live').gauges()
        !registry.find('jvm.classes.loaded').gauges()
        !registry.find('custom.one').counter()
        !registry.find('custom.one.child').counter()
        registry.find('custom.onemore').counter()
        registry.find('custom.two').counter()

        cleanup:
        ctx.close()
    }

    void "the all key disables every meter that is not enabled explicitly"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.enable.all'   : false,
                'micronaut.metrics.enable.custom': true
        ])
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        registry.counter('custom.one').increment()
        registry.counter('other.one').increment()

        then:
        registry.find('custom.one').counter()
        !registry.find('other.one').counter()
        !registry.find('jvm.memory.used').gauges()

        cleanup:
        ctx.close()
    }

    void "distribution settings are applied to timers by name prefix"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.percentiles-histogram.all'                   : true,
                'micronaut.metrics.distribution.percentiles-histogram.no.histogram'          : false,
                'micronaut.metrics.distribution.percentiles.my.timer'                        : '0.5,0.95',
                'micronaut.metrics.distribution.percentiles.my.timer.list'                   : [0.25, 0.75, 0.99],
                'micronaut.metrics.distribution.slo.my.timer'                                : '100ms,1s',
                'micronaut.metrics.distribution.slo.my.timer.list'                           : ['50', 'PT0.2S'],
                'micronaut.metrics.distribution.minimum-expected-value.my'                   : '5ms',
                'micronaut.metrics.distribution.maximum-expected-value.my'                   : '10s',
                'micronaut.metrics.distribution.expiry.my'                                   : '30s',
                'micronaut.metrics.distribution.buffer-length.my'                            : 7
        ])
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        DistributionStatisticConfig config = filter.configure(id('my.timer', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then:
        config.percentileHistogram
        config.percentiles == [0.5d, 0.95d] as double[]
        config.serviceLevelObjectiveBoundaries == [TimeUnit.MILLISECONDS.toNanos(100), TimeUnit.SECONDS.toNanos(1)] as double[]
        config.minimumExpectedValueAsDouble == TimeUnit.MILLISECONDS.toNanos(5) as double
        config.maximumExpectedValueAsDouble == TimeUnit.SECONDS.toNanos(10) as double
        config.expiry == Duration.ofSeconds(30)
        config.bufferLength == 7

        when: 'yaml style lists and plain numbers (milliseconds for timers) are used'
        config = filter.configure(id('my.timer.list', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then:
        config.percentiles == [0.25d, 0.75d, 0.99d] as double[]
        config.serviceLevelObjectiveBoundaries == [TimeUnit.MILLISECONDS.toNanos(50), TimeUnit.MILLISECONDS.toNanos(200)] as double[]

        when: 'a more specific key overrides all'
        config = filter.configure(id('no.histogram', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then:
        !config.percentileHistogram
        config.percentiles == null
        config.serviceLevelObjectiveBoundaries == null

        when: 'existing settings of the meter are kept when nothing is configured for them'
        config = filter.configure(id('other', Meter.Type.TIMER), DistributionStatisticConfig.builder().percentiles(0.9d).build())

        then:
        config.percentileHistogram
        config.percentiles == [0.9d] as double[]

        cleanup:
        ctx.close()
    }

    void "fractions of a millisecond are kept for timers"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.slo.frac.timer'                  : ['0.5', '1.5'],
                'micronaut.metrics.distribution.slo.frac.duration'               : ['PT0.0005S', 'PT0.0015S'],
                'micronaut.metrics.distribution.minimum-expected-value.frac'     : '0.25',
                'micronaut.metrics.distribution.maximum-expected-value.frac'     : '2.5'
        ])
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        DistributionStatisticConfig numbers = filter.configure(id('frac.timer', Meter.Type.TIMER), DistributionStatisticConfig.NONE)
        DistributionStatisticConfig durations = filter.configure(id('frac.duration', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then: 'a plain number is the same value as the equivalent duration'
        numbers.serviceLevelObjectiveBoundaries == [500_000d, 1_500_000d] as double[]
        durations.serviceLevelObjectiveBoundaries == numbers.serviceLevelObjectiveBoundaries
        numbers.minimumExpectedValueAsDouble == 250_000d
        numbers.maximumExpectedValueAsDouble == 2_500_000d

        when: 'a timer with a sub millisecond boundary is registered'
        Timer timer = registry.timer('frac.timer')
        timer.record(Duration.ofNanos(400_000))

        then:
        timer.takeSnapshot().histogramCounts()*.bucket() == [500_000d, 1_500_000d]

        cleanup:
        ctx.close()
    }

    void "distribution summaries use plain numbers and ignore durations"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.slo.my.summary'                  : '10,100,1s',
                'micronaut.metrics.distribution.minimum-expected-value.my.summary': '2',
                'micronaut.metrics.distribution.maximum-expected-value.my.summary': '1s'
        ])
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        DistributionStatisticConfig config = filter.configure(id('my.summary', Meter.Type.DISTRIBUTION_SUMMARY), DistributionStatisticConfig.NONE)

        then:
        config.serviceLevelObjectiveBoundaries == [10d, 100d] as double[]
        config.minimumExpectedValueAsDouble == 2d
        config.maximumExpectedValueAsDouble == null

        when: 'other meter types get no values'
        config = filter.configure(id('my.summary', Meter.Type.GAUGE), DistributionStatisticConfig.NONE)

        then:
        config.serviceLevelObjectiveBoundaries == null
        config.minimumExpectedValueAsDouble == null

        cleanup:
        ctx.close()
    }

    void "distribution settings are applied to meters registered in the registry"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.percentiles.my'  : '0.5,0.99',
                'micronaut.metrics.distribution.slo.my.summary'  : '10,20'
        ])
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        Timer timer = registry.timer('my.timer')
        timer.record(Duration.ofMillis(10))
        DistributionSummary summary = registry.summary('my.summary')
        summary.record(15)

        then:
        timer.takeSnapshot().percentileValues()*.percentile() == [0.5d, 0.99d]
        summary.takeSnapshot().histogramCounts()*.bucket() == [10d, 20d]

        cleanup:
        ctx.close()
    }

    void "the filter is applied after the http shortcut filter"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.binders.web.server.percentiles'                     : '0.9',
                'micronaut.metrics.distribution.percentiles.http.server.requests'      : '0.5',
                'micronaut.metrics.distribution.percentiles-histogram.http.server'     : true
        ])
        List<MeterFilter> filters = ctx.getBeansOfType(MeterFilter).toList()
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        Timer timer = registry.timer('http.server.requests')
        timer.record(Duration.ofMillis(10))

        then:
        filters.last() instanceof PropertiesMeterFilter
        timer.takeSnapshot().percentileValues()*.percentile() == [0.5d]

        cleanup:
        ctx.close()
    }

    void "invalid values fail fast"() {
        when:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.slo.my.timer': 'not-a-duration'
        ])
        ctx.getBean(PropertiesMeterFilter)

        then:
        BeanInstantiationException e = thrown()
        e.cause instanceof ConfigurationException || e.message.contains('not-a-duration')

        cleanup:
        ctx?.close()
    }

    void "meters can be configured with environment variables"() {
        given:
        ApplicationContext ctx = ApplicationContext.builder()
                .propertySources(PropertySource.of(
                        'env',
                        [
                                MICRONAUT_METRICS_ENABLE_JVM                                    : 'false',
                                MICRONAUT_METRICS_ENABLE_CUSTOM_ONE                             : 'false',
                                MICRONAUT_METRICS_DISTRIBUTION_PERCENTILES_HISTOGRAM_MY_TIMER   : 'true',
                                MICRONAUT_METRICS_DISTRIBUTION_PERCENTILES_MY_TIMER             : '0.5,0.95',
                                MICRONAUT_METRICS_DISTRIBUTION_SLO_MY_TIMER                     : '100ms,1s',
                                MICRONAUT_METRICS_DISTRIBUTION_MINIMUM_EXPECTED_VALUE_MY_TIMER  : '5ms',
                                MICRONAUT_METRICS_DISTRIBUTION_MAXIMUM_EXPECTED_VALUE_MY_TIMER  : '10s',
                                MICRONAUT_METRICS_DISTRIBUTION_EXPIRY_MY_TIMER                  : '30s',
                                MICRONAUT_METRICS_DISTRIBUTION_BUFFER_LENGTH_MY_TIMER           : '7'
                        ] as Map<String, Object>,
                        PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE,
                        PropertySource.Origin.of('env')))
                .properties(['micronaut.metrics.enable.jvm.memory': true, 'micronaut.metrics.enable.myApp': false])
                .start()
        MeterRegistry registry = ctx.getBean(MeterRegistry)
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        registry.counter('custom.one').increment()
        registry.counter('custom.two').increment()
        registry.counter('myApp.requests').increment()
        DistributionStatisticConfig config = filter.configure(id('my.timer', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then: 'environment variables are bound like dotted properties'
        !registry.find('jvm.threads.live').gauges()
        !registry.find('custom.one').counter()
        registry.find('custom.two').counter()
        config.percentileHistogram
        config.percentiles == [0.5d, 0.95d] as double[]
        config.serviceLevelObjectiveBoundaries == [TimeUnit.MILLISECONDS.toNanos(100), TimeUnit.SECONDS.toNanos(1)] as double[]
        config.minimumExpectedValueAsDouble == TimeUnit.MILLISECONDS.toNanos(5) as double
        config.maximumExpectedValueAsDouble == TimeUnit.SECONDS.toNanos(10) as double
        config.expiry == Duration.ofSeconds(30)
        config.bufferLength == 7

        and: 'explicit meter names from other sources are preserved'
        registry.find('jvm.memory.used').gauges()
        !registry.find('myApp.requests').counter()

        cleanup:
        ctx.close()
    }

    void "a day suffix is a duration and not a number with a type suffix"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.slo.day.suffix'                   : '1d',
                'micronaut.metrics.distribution.slo.day.iso'                      : 'PT24H',
                'micronaut.metrics.distribution.maximum-expected-value.day.suffix': '1d'
        ])
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        DistributionStatisticConfig suffix = filter.configure(id('day.suffix', Meter.Type.TIMER), DistributionStatisticConfig.NONE)
        DistributionStatisticConfig iso = filter.configure(id('day.iso', Meter.Type.TIMER), DistributionStatisticConfig.NONE)

        then:
        suffix.serviceLevelObjectiveBoundaries == [TimeUnit.DAYS.toNanos(1) as double] as double[]
        suffix.serviceLevelObjectiveBoundaries == iso.serviceLevelObjectiveBoundaries
        suffix.maximumExpectedValueAsDouble == TimeUnit.DAYS.toNanos(1) as double

        cleanup:
        ctx.close()
    }

    void "a percentile outside of 0 to 1 fails when the filter is created"() {
        when:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.distribution.percentiles.my.timer': '0.5,95'
        ])
        ctx.getBean(PropertiesMeterFilter)

        then:
        BeanInstantiationException e = thrown()
        e.cause instanceof ConfigurationException
        e.cause.message.contains('micronaut.metrics.distribution.percentiles.my.timer')
        e.cause.message.contains('95')

        cleanup:
        ctx?.close()
    }

    void "a value set with an environment variable that cannot be converted fails when the filter is created: #variable=#value"() {
        when:
        ApplicationContext ctx = ApplicationContext.builder()
                .propertySources(PropertySource.of(
                        'env',
                        [(variable): value] as Map<String, Object>,
                        PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE,
                        PropertySource.Origin.of('env')))
                .start()
        ctx.getBean(PropertiesMeterFilter)

        then:
        BeanInstantiationException e = thrown()
        e.cause instanceof ConfigurationException
        e.cause.message.contains(property)
        e.cause.message.contains(invalid)

        cleanup:
        ctx?.close()

        where:
        variable                                                       | value      | property                                                     | invalid
        'MICRONAUT_METRICS_DISTRIBUTION_PERCENTILES_MY_TIMER'          | '0.5,typo' | 'micronaut.metrics.distribution.percentiles.my.timer'        | 'typo'
        'MICRONAUT_METRICS_DISTRIBUTION_BUFFER_LENGTH_MY_TIMER'        | 'seven'    | 'micronaut.metrics.distribution.buffer-length.my.timer'      | 'seven'
        'MICRONAUT_METRICS_DISTRIBUTION_EXPIRY_MY_TIMER'               | 'soon'     | 'micronaut.metrics.distribution.expiry.my.timer'             | 'soon'
        'MICRONAUT_METRICS_DISTRIBUTION_PERCENTILES_HISTOGRAM_MY_TIMER'| 'maybe'    | 'micronaut.metrics.distribution.percentiles-histogram.my.timer' | 'maybe'
        'MICRONAUT_METRICS_ENABLE_MY_TIMER'                            | 'nope'     | 'micronaut.metrics.enable.my.timer'                          | 'nope'
        'MICRONAUT_METRICS_DISTRIBUTION_SLO_MY_TIMER'                  | '1s,typo'  | 'micronaut.metrics.distribution.slo.my.timer'                | 'typo'
        'MICRONAUT_METRICS_DISTRIBUTION_MAXIMUM_EXPECTED_VALUE_MY_TIMER'| 'typo'    | 'micronaut.metrics.distribution.maximum-expected-value.my.timer' | 'typo'
    }

    void "a configured value that cannot be converted fails when the filter is created: #property=#value"() {
        when:
        ApplicationContext ctx = ApplicationContext.run([(property): value])
        ctx.getBean(PropertiesMeterFilter)

        then:
        BeanInstantiationException e = thrown()
        e.cause instanceof ConfigurationException
        e.cause.message.contains(property)
        e.cause.message.contains(invalid)

        cleanup:
        ctx?.close()

        where:
        property                                                       | value           | invalid
        'micronaut.metrics.distribution.percentiles.my.timer'          | '0.5,typo'      | 'typo'
        'micronaut.metrics.distribution.percentiles.myApp.timer'       | [0.5d, 'typo']  | 'typo'
        'micronaut.metrics.distribution.buffer-length.myApp'           | 'seven'         | 'seven'
        'micronaut.metrics.distribution.buffer-length.my'              | '7.5'           | '7.5'
        'micronaut.metrics.distribution.expiry.my'                     | 'soon'          | 'soon'
        'micronaut.metrics.distribution.percentiles-histogram.my'      | 'maybe'         | 'maybe'
        'micronaut.metrics.enable.myApp'                               | 'nope'          | 'nope'
    }

    void "the boolean spellings Micronaut accepts are kept"() {
        given:
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.metrics.enable.custom.off'                     : 'off',
                'micronaut.metrics.enable.custom.no'                      : 'NO',
                'micronaut.metrics.distribution.percentiles-histogram.my' : 'yes'
        ])
        MeterRegistry registry = ctx.getBean(MeterRegistry)
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        registry.counter('custom.off').increment()
        registry.counter('custom.no').increment()

        then:
        !registry.find('custom.off').counter()
        !registry.find('custom.no').counter()
        filter.configure(id('my.timer', Meter.Type.TIMER), DistributionStatisticConfig.NONE).percentileHistogram

        cleanup:
        ctx.close()
    }

    void "meter prefixes that differ only in their spelling keep their own settings across property sources"() {
        given: 'a file disables my-app and a source of a higher precedence enables myApp'
        ApplicationContext ctx = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('file', ['micronaut.metrics.enable.my-app': false], 0),
                        PropertySource.of('override', ['micronaut.metrics.enable.myApp': true], 100))
                .start()
        MeterRegistry registry = ctx.getBean(MeterRegistry)

        when:
        registry.counter('my-app.requests').increment()
        registry.counter('myApp.requests').increment()

        then:
        !registry.find('my-app.requests').counter()
        registry.find('myApp.requests').counter()

        cleanup:
        ctx.close()
    }

    void "the source of the highest precedence wins for the same spelling and placeholders are resolved"() {
        given:
        ApplicationContext ctx = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('file', ['micronaut.metrics.enable.myApp': true,
                                                   'micronaut.metrics.distribution.buffer-length.my': '${spec.buffer-length}',
                                                   'spec.buffer-length': 3], 0),
                        PropertySource.of('override', ['micronaut.metrics.enable.myApp': false], 100))
                .start()
        MeterRegistry registry = ctx.getBean(MeterRegistry)
        PropertiesMeterFilter filter = ctx.getBean(PropertiesMeterFilter)

        when:
        registry.counter('myApp.requests').increment()

        then:
        !registry.find('myApp.requests').counter()
        filter.configure(id('my.timer', Meter.Type.TIMER), DistributionStatisticConfig.NONE).bufferLength == 3

        cleanup:
        ctx.close()
    }

    private static Meter.Id id(String name, Meter.Type type) {
        new Meter.Id(name, Tags.empty(), null, null, type)
    }
}
