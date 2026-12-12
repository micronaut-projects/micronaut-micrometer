plugins {
    id("io.micronaut.build.internal.micrometer-module")
}

dependencies {
    annotationProcessor(mn.micronaut.graal)

    implementation(platform(mnGrpc.boms.grpc))
    implementation(mn.reactor)

    compileOnly(mnCache.jcache)
    compileOnly(libs.grpc.api)
    compileOnly(mnLogging.logback.classic)
    compileOnly(mnLogging.log4j)
    compileOnly(mnCache.micronaut.cache.core)
    compileOnly(mn.micronaut.http.client)
    compileOnly(mn.micronaut.http.server.netty)
    compileOnly(mnSql.micronaut.jdbc)
    compileOnly(mn.micronaut.management)
    compileOnly(mn.netty.buffer)
    compileOnly(mn.netty.transport.native.epoll)
    compileOnly(mn.netty.transport.native.kqueue)
    compileOnly(mnR2dbc.r2dbc.pool)
    compileOnly(libs.hdr.histogram)
    compileOnly(libs.micrometer.java21)
    compileOnly(mn.micronaut.retry)

    testAnnotationProcessor(mn.micronaut.inject.java)
    testAnnotationProcessor(mnValidation.micronaut.validation.processor)
    testAnnotationProcessor(projects.micronautMicrometerAnnotation)

    testCompileOnly(mnValidation.micronaut.validation.processor) // for Groovy

    testImplementation(libs.groovy.json)
    testImplementation(libs.grpc.api)
    testImplementation(mnValidation.micronaut.validation)
    testImplementation(mn.micronaut.function.web)
    testImplementation(mn.micronaut.retry)
    testImplementation(mn.micronaut.http.client)
    testImplementation(mn.micronaut.http.server.netty)
    testImplementation(mn.micronaut.http.netty.http3)
    testImplementation(mn.micronaut.inject.groovy)
    testImplementation(mnSql.micronaut.jdbc)
    testImplementation(mn.micronaut.management)
    testImplementation(mn.micronaut.http.validation)
    testImplementation(mnRxjava3.micronaut.rxjava3)
    testImplementation(mnSerde.micronaut.serde.jackson)
    testImplementation(mn.netty.buffer)
    testImplementation(mn.netty.transport.native.epoll)
    testImplementation(mn.netty.transport.native.kqueue)
    testImplementation(mnR2dbc.r2dbc.pool)
    testImplementation(libs.reflections)
    testImplementation(libs.micrometer.java21)
    testImplementation(mn.netty.pkitesting)
    testImplementation(mnLogging.log4j)
    // routes the Log4j API to SLF4J in Log4j2MeterRegistryBinderFactorySpec, while Log4j Core stays on the classpath
    testImplementation(platform(mnLogging.boms.log4j))
    testImplementation("org.apache.logging.log4j:log4j-to-slf4j")
    testImplementation(mnTest.micronaut.test.junit5)
    testImplementation(mnLogging.logback.classic)

    testRuntimeOnly(mn.micronaut.http.server.netty)
    testRuntimeOnly(mnTest.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
