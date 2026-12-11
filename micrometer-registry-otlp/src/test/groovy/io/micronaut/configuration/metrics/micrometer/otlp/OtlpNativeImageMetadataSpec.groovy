package io.micronaut.configuration.metrics.micrometer.otlp

import spock.lang.Specification

class OtlpNativeImageMetadataSpec extends Specification {

    void "protobuf reflection metadata is available on the classpath"() {
        given:
        String path = 'META-INF/native-image/io.micronaut.micrometer/micronaut-micrometer-registry-otlp/reflect-config.json'
        InputStream stream = OtlpMeterRegistryFactory.classLoader.getResourceAsStream(path)

        expect:
        stream != null

        when:
        String contents = stream.getText('UTF-8')

        then:
        contents.contains('com.google.protobuf.ExtensionRegistry')
        contents.contains('getEmptyRegistry')
        contents.contains('com.google.protobuf.ExtensionRegistryLite')
        contents.contains('allDeclaredConstructors')
        contents.contains('allPublicConstructors')

        cleanup:
        stream?.close()
    }
}
