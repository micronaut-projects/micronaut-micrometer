package io.micronaut.configuration.metrics.micrometer.otlp

import groovy.json.JsonSlurper
import spock.lang.Specification

class OtlpNativeImageMetadataSpec extends Specification {

    void "protobuf reflection metadata is available on the classpath"() {
        given:
        String path = 'META-INF/native-image/io.micronaut.micrometer/micronaut-micrometer-registry-otlp/reflect-config.json'
        InputStream stream = OtlpMeterRegistryFactory.classLoader.getResourceAsStream(path)

        expect:
        stream != null

        when:
        def entries = new JsonSlurper().parse(stream, 'UTF-8')
        def registry = entries.find { it.name == 'com.google.protobuf.ExtensionRegistry' }

        then:
        registry != null
        registry.methods.contains([name: 'getEmptyRegistry', parameterTypes: []])
        registry.methods.contains([name: 'newInstance', parameterTypes: []])
        registry.methods.contains([name: 'add', parameterTypes: ['com.google.protobuf.Extension']])

        cleanup:
        stream?.close()
    }
}
