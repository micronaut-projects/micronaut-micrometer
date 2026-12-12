package io.micronaut.micrometer.observation.http.client.instrumentation

import io.micrometer.common.KeyValue
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import spock.lang.Specification

class DefaultClientRequestObservationConventionSpec extends Specification {

    DefaultClientRequestObservationConvention convention = new DefaultClientRequestObservationConvention()

    void "the method key value and contextual name of #method"() {
        given:
        def context = new ClientRequestObservationContext(HttpRequest.create(method, "http://localhost/books"))

        expect:
        keyValues(context).method == method.name()
        // the literal names, independent of the default locale (a Turkish locale lower cases OPTIONS to "optıons")
        convention.getContextualName(context) == contextualName

        where:
        method             | contextualName
        HttpMethod.OPTIONS | "http options"
        HttpMethod.GET     | "http get"
        HttpMethod.HEAD    | "http head"
        HttpMethod.POST    | "http post"
        HttpMethod.PUT     | "http put"
        HttpMethod.DELETE  | "http delete"
        HttpMethod.TRACE   | "http trace"
        HttpMethod.CONNECT | "http connect"
        HttpMethod.PATCH   | "http patch"
        HttpMethod.CUSTOM  | "http custom"
    }

    void "the method and status key values are reused across requests"() {
        given:
        def first = new ClientRequestObservationContext(HttpRequest.GET("http://localhost/books"))
        first.setResponse(HttpResponse.status(HttpStatus.OK))
        def second = new ClientRequestObservationContext(HttpRequest.GET("http://localhost/books"))
        second.setResponse(HttpResponse.status(HttpStatus.OK))

        when:
        Map<String, KeyValue> firstKeyValues = keyValueObjects(first)
        Map<String, KeyValue> secondKeyValues = keyValueObjects(second)

        then:
        firstKeyValues.method.value == "GET"
        firstKeyValues.status.value == "200"
        firstKeyValues.method.is(secondKeyValues.method)
        firstKeyValues.status.is(secondKeyValues.status)
    }

    void "the status key value of #code is #expected"() {
        given:
        def context = new ClientRequestObservationContext(HttpRequest.GET("http://localhost/books"))
        if (code != null) {
            context.setResponse(HttpResponse.status(code, "reason"))
        }

        expect:
        keyValues(context).status == expected

        where:
        code | expected
        null | "CLIENT_ERROR"
        99   | "99"
        100  | "100"
        200  | "200"
        404  | "404"
        599  | "599"
        600  | "600"
        999  | "999"
    }

    private Map<String, KeyValue> keyValueObjects(ClientRequestObservationContext context) {
        convention.getLowCardinalityKeyValues(context).collectEntries { KeyValue kv -> [(kv.key): kv] }
    }

    private Map<String, String> keyValues(ClientRequestObservationContext context) {
        convention.getLowCardinalityKeyValues(context).collectEntries { KeyValue kv -> [(kv.key): kv.value] }
    }
}
