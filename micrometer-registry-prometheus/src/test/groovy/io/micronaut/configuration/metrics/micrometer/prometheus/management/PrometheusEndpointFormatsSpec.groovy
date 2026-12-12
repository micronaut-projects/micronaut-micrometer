package io.micronaut.configuration.metrics.micrometer.prometheus.management

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class PrometheusEndpointFormatsSpec extends Specification {

    // the Accept header that Prometheus sends by default
    static final String PROMETHEUS_ACCEPT = 'application/openmetrics-text;version=1.0.0,application/openmetrics-text;version=0.0.1;q=0.75,text/plain;version=0.0.4;q=0.5,*/*;q=0.1'
    static final String PROMETHEUS_3_ACCEPT = 'application/openmetrics-text;version=1.0.0;escaping=allow-utf-8;q=0.6,application/openmetrics-text;version=0.0.1;q=0.5,text/plain;version=1.0.0;escaping=allow-utf-8;q=0.4,text/plain;version=0.0.4;q=0.3,*/*;q=0.2'
    static final String PROTOBUF_ACCEPT = 'application/vnd.google.protobuf;proto=io.prometheus.client.MetricFamily;encoding=delimited;q=0.7,text/plain;version=0.0.4;q=0.3'

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            'endpoints.prometheus.sensitive': false
    ])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    def setupSpec() {
        Counter.builder('test.formats.counter').register(server.applicationContext.getBean(MeterRegistry)).increment()
    }

    void "the Prometheus text format is returned by default"() {
        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus'), String)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.TEXT_FORMAT
        response.body().contains('test_formats_counter_total 1.0')
        !response.body().contains('# EOF')
    }

    void "the Prometheus text format is returned when it is asked for"() {
        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, 'text/plain'), String)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.TEXT_FORMAT
        response.body().contains('test_formats_counter_total 1.0')
    }

    void "the OpenMetrics format is returned for #accept"() {
        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, accept), String)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.OPENMETRICS_FORMAT
        response.body().contains('test_formats_counter_total 1.0')
        response.body().endsWith('# EOF\n')

        where:
        accept << ['application/openmetrics-text', PROMETHEUS_ACCEPT]
    }

    void "the quality of the accepted formats selects #expected for #accept"() {
        when:
        HttpResponse<byte[]> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, accept), byte[])

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == expected
        response.headers.getAll(HttpHeaders.VARY).contains(HttpHeaders.ACCEPT)

        where:
        accept                                                                                                      | expected
        // a quoted parameter value can contain the separators of the ranges and of the parameters
        'text/plain;foo="a,b";q=0.1, application/openmetrics-text;q=0.5'                                           | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/plain;foo="a;q=1";q=0.1, application/openmetrics-text;q=0.5'                                         | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/plain;foo="a\\",b";q=0.1, application/openmetrics-text;q=0.5'                                        | PrometheusEndpoint.OPENMETRICS_FORMAT
        // a format with q=0 is not acceptable
        'text/plain;q=1, application/openmetrics-text;q=0'                                                          | PrometheusEndpoint.TEXT_FORMAT
        'application/openmetrics-text;q=0, text/plain'                                                              | PrometheusEndpoint.TEXT_FORMAT
        'application/vnd.google.protobuf;proto=io.prometheus.client.MetricFamily;encoding=delimited;q=0, */*;q=0.1' | PrometheusEndpoint.TEXT_FORMAT
        // the format with the highest quality wins, whatever its position in the header
        'text/plain;q=1, application/openmetrics-text;q=0.1'                                                        | PrometheusEndpoint.TEXT_FORMAT
        'text/plain;q=0.2, application/openmetrics-text;q=0.9'                                                      | PrometheusEndpoint.OPENMETRICS_FORMAT
        'application/openmetrics-text;q=1, text/plain;q=0.5'                                                        | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/plain;q=0.3, application/vnd.google.protobuf;proto=io.prometheus.client.MetricFamily;encoding=delimited;q=0.7' | PrometheusEndpoint.PROTOBUF_FORMAT
        // the quality of a format is that of the most specific range that matches it
        'text/plain;q=0, */*;q=1'                                                                                   | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/*;q=1, text/plain;q=0.1, application/openmetrics-text;q=0.8'                                          | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/plain;version=0.0.4;q=0.2, text/plain;q=0.9, application/openmetrics-text;q=0.5'                      | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/*;q=0.5, application/openmetrics-text;q=0.2'                                                          | PrometheusEndpoint.TEXT_FORMAT
        'application/*;q=0.9, application/openmetrics-text;q=0, text/plain;q=0.5'                                   | PrometheusEndpoint.PROTOBUF_FORMAT
        '*/*'                                                                                                       | PrometheusEndpoint.TEXT_FORMAT
        // the parameters of a range must match those of the representation
        'text/plain;charset=utf-16;q=1, application/openmetrics-text;q=0.5'                                        | PrometheusEndpoint.OPENMETRICS_FORMAT
        'text/plain;charset=UTF-8;q=1, application/openmetrics-text;q=0.5'                                         | PrometheusEndpoint.TEXT_FORMAT
        // the name of the quality parameter is case-insensitive
        'application/openmetrics-text;Q=0, text/plain;q=0.5'                                                       | PrometheusEndpoint.TEXT_FORMAT
        'application/openmetrics-text;Q=0.1, Text/Plain;q=0.5'                                                     | PrometheusEndpoint.TEXT_FORMAT
        // the Accept header of Prometheus 3: the escaping parameter does not select a representation
        PROMETHEUS_3_ACCEPT                                                                                         | PrometheusEndpoint.OPENMETRICS_FORMAT
    }

    void "separate Accept fields negotiate as a single list: #fields"() {
        given:
        MutableHttpRequest<?> separate = HttpRequest.GET('/prometheus')
        fields.each { separate.header(HttpHeaders.ACCEPT, it) }

        when:
        HttpResponse<byte[]> separateResponse = client.toBlocking().exchange(separate, byte[])
        HttpResponse<byte[]> combinedResponse = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, fields.join(', ')), byte[])

        then:
        separateResponse.header(HttpHeaders.CONTENT_TYPE) == expected
        combinedResponse.header(HttpHeaders.CONTENT_TYPE) == expected

        where:
        fields                                                              | expected
        ['text/plain;q=0.2', 'application/openmetrics-text;q=0.9']          | PrometheusEndpoint.OPENMETRICS_FORMAT
        ['application/openmetrics-text;q=0.2', 'text/plain;q=0.9']          | PrometheusEndpoint.TEXT_FORMAT
        ['text/plain;q=0.3', PROTOBUF_ACCEPT.replace(',text/plain;version=0.0.4;q=0.3', '')] | PrometheusEndpoint.PROTOBUF_FORMAT
    }

    void "a request that accepts none of the produced media types is not acceptable: #accept"() {
        when: 'the router rejects the request before the endpoint runs'
        client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, accept), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.NOT_ACCEPTABLE

        where:
        accept << ['application/json', 'text/plain;q=0', 'text/plain;q=0, application/json', '*/*;q=0']
    }

    void "a format the endpoint produces with other parameters falls back to the text format"() {
        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, 'application/openmetrics-text;version=9.9.9'), String)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.TEXT_FORMAT
        response.headers.getAll(HttpHeaders.VARY).contains(HttpHeaders.ACCEPT)
    }

    void "the protobuf format is returned when it is asked for"() {
        when:
        HttpResponse<byte[]> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, PROTOBUF_ACCEPT), byte[])
        String body = new String(response.body(), StandardCharsets.UTF_8)
        Map<String, List<Map<Integer, List<Object>>>> families = metricFamilies(response.body())

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.PROTOBUF_FORMAT
        !body.contains('# TYPE')

        and: 'the whole response decodes, and the counter has its value'
        families.containsKey('test_formats_counter_total')
        families['test_formats_counter_total'].size() == 1
        counterValue(families['test_formats_counter_total'][0]) == 1d
    }

    /**
     * Decodes the length-delimited {@code MetricFamily} messages of a protobuf scrape through the end of the
     * response: a message cut short fails the decoding.
     *
     * @return the {@code Metric} messages of each family, by name
     */
    private static Map<String, List<Map<Integer, List<Object>>>> metricFamilies(byte[] bytes) {
        Map<String, List<Map<Integer, List<Object>>>> families = [:]
        int[] position = [0] as int[]
        while (position[0] < bytes.length) {
            int length = (int) varint(bytes, position)
            assert position[0] + length <= bytes.length: 'truncated MetricFamily'
            Map<Integer, List<Object>> family = fields(Arrays.copyOfRange(bytes, position[0], position[0] + length))
            position[0] += length
            String name = new String((byte[]) family[1][0], StandardCharsets.UTF_8)
            families[name] = family[4].collect { fields((byte[]) it) }
        }
        families
    }

    /**
     * @return the value of the {@code Counter} of a {@code Metric} message
     */
    private static double counterValue(Map<Integer, List<Object>> metric) {
        Map<Integer, List<Object>> counter = fields((byte[]) metric[3][0])
        Double.longBitsToDouble((long) counter[1][0])
    }

    /**
     * Reads the fields of a protobuf message: varint and fixed fields as longs, length-delimited fields as bytes.
     */
    private static Map<Integer, List<Object>> fields(byte[] message) {
        Map<Integer, List<Object>> fields = [:].withDefault { [] }
        int[] position = [0] as int[]
        while (position[0] < message.length) {
            long key = varint(message, position)
            int field = (int) (key >>> 3)
            switch ((int) (key & 7)) {
                case 0:
                    fields[field] << varint(message, position)
                    break
                case 1:
                    assert position[0] + 8 <= message.length: 'truncated fixed64 field'
                    long fixed64 = 0
                    for (int i = 7; i >= 0; i--) {
                        fixed64 = (fixed64 << 8) | (message[position[0] + i] & 0xff)
                    }
                    position[0] += 8
                    fields[field] << fixed64
                    break
                case 2:
                    int length = (int) varint(message, position)
                    assert position[0] + length <= message.length: 'truncated length-delimited field'
                    fields[field] << Arrays.copyOfRange(message, position[0], position[0] + length)
                    position[0] += length
                    break
                case 5:
                    assert position[0] + 4 <= message.length: 'truncated fixed32 field'
                    position[0] += 4
                    break
                default:
                    throw new AssertionError("unexpected wire type in field $field")
            }
        }
        fields
    }

    private static long varint(byte[] bytes, int[] position) {
        long value = 0
        for (int shift = 0; shift < 64; shift += 7) {
            assert position[0] < bytes.length: 'truncated varint'
            byte b = bytes[position[0]++]
            value |= ((long) (b & 0x7f)) << shift
            if ((b & 0x80) == 0) {
                return value
            }
        }
        throw new AssertionError('malformed varint')
    }

    void "the scrape is filtered with includedNames"() {
        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET("/prometheus?$query"), String)

        then:
        body.contains('test_formats_counter_total 1.0')
        body.contains('jvm_memory_used_bytes') == includesJvm
        !body.contains('process_cpu_usage')

        where:
        query                                                              | includesJvm
        'includedNames=test_formats_counter'                         | false
        'includedNames=test_formats_counter,jvm_memory_used_bytes'   | true
        'includedNames=test_formats_counter&includedNames=jvm_memory_used_bytes' | true
    }

    void "the Prometheus text format is returned when OpenMetrics is disabled"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'endpoints.prometheus.sensitive'                                : false,
                (PrometheusEndpoint.OPENMETRICS_ENABLED)                        : false
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

        when:
        HttpResponse<String> openMetrics = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, PROMETHEUS_ACCEPT), String)
        HttpResponse<byte[]> protobuf = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, PROTOBUF_ACCEPT), byte[])

        then:
        !server.applicationContext.getBean(PrometheusOpenMetricsConfiguration).enabled()
        openMetrics.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.TEXT_FORMAT
        !openMetrics.body().contains('# EOF')
        protobuf.header(HttpHeaders.CONTENT_TYPE) == PrometheusEndpoint.PROTOBUF_FORMAT

        when: 'the text format is rejected explicitly and OpenMetrics is not available'
        client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, 'application/openmetrics-text, text/plain;q=0'), String)

        then: 'the endpoint answers'
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.NOT_ACCEPTABLE
        e.response.headers.getAll(HttpHeaders.VARY).contains(HttpHeaders.ACCEPT)

        cleanup:
        client.close()
        server.close()
    }

    void "each OpenMetrics version is negotiated on its own when OpenMetrics 2 content negotiation is enabled"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'endpoints.prometheus.sensitive'                                                         : false,
                'micronaut.metrics.export.prometheus.properties.io.prometheus.openmetrics2.enabled'            : true,
                'micronaut.metrics.export.prometheus.properties.io.prometheus.openmetrics2.content_negotiation': true
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, accept), String)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == expected

        cleanup:
        client.close()
        server.close()

        where:
        accept                                                                                                           | expected
        'application/openmetrics-text;version=1.0.0;q=0.1, application/openmetrics-text;version=2.0.0;q=0.9, text/plain;q=0.5' | 'application/openmetrics-text; version=2.0.0; charset=utf-8'
        'application/openmetrics-text;version=2.0.0;q=0.1, application/openmetrics-text;version=1.0.0;q=0.9, text/plain;q=0.5' | PrometheusEndpoint.OPENMETRICS_FORMAT
        'application/openmetrics-text;version=2.0.0;q=0, application/openmetrics-text;q=0.5'                             | PrometheusEndpoint.OPENMETRICS_FORMAT
    }

    void "Prometheus client properties are passed through with their keys unchanged"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'endpoints.prometheus.sensitive'                                                      : false,
                'micronaut.metrics.export.prometheus.properties.io.prometheus.exporter.include_created_timestamps': true,
                'micronaut.metrics.export.prometheus.properties.io.prometheus.exemplars.sampleIntervalMilliseconds': 120
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
        Counter.builder('test.created.counter').register(server.applicationContext.getBean(MeterRegistry)).increment()
        Properties properties = server.applicationContext.getBean(PrometheusConfig).prometheusProperties()

        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET('/prometheus').header(HttpHeaders.ACCEPT, 'application/openmetrics-text'), String)

        then:
        properties.getProperty('io.prometheus.exporter.include_created_timestamps') == 'true'
        properties.getProperty('io.prometheus.exemplars.sampleIntervalMilliseconds') == '120'
        // the default from Micrometer is kept
        properties.getProperty('io.prometheus.exporter.exemplarsOnAllMetricTypes') == 'true'
        body.contains('test_created_counter_created')

        cleanup:
        client.close()
        server.close()
    }

    void "Java code that passes no Accept header gets the Prometheus text format"() {
        given:
        PrometheusEndpoint endpoint = server.applicationContext.getBean(PrometheusEndpoint)

        when:
        HttpResponse<InputStream> response = DefaultFormatScrape.scrape(endpoint, null)

        then:
        response.contentType.get().toString().startsWith('text/plain')
        response.body().bytes.length > 0
    }

    void "successive scrapes of a format are each streamed"() {
        given:
        PrometheusEndpoint endpoint = server.applicationContext.getBean(PrometheusEndpoint)

        when:
        HttpResponse<InputStream> first = endpoint.scrape('application/openmetrics-text', null)
        byte[] firstBytes = first.body().bytes
        HttpResponse<InputStream> second = endpoint.scrape('application/openmetrics-text', null)

        then:
        first.contentType.get().toString().startsWith('application/openmetrics-text')
        new String(firstBytes, StandardCharsets.UTF_8).endsWith('# EOF\n')
        new String(second.body().bytes, StandardCharsets.UTF_8).endsWith('# EOF\n')
    }
}
