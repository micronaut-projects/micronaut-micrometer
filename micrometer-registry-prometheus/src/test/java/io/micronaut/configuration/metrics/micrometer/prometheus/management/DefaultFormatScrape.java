package io.micronaut.configuration.metrics.micrometer.prometheus.management;

import io.micronaut.http.HttpResponse;

import java.io.InputStream;
import java.util.Set;

/**
 * Scrapes the endpoint from Java without an {@code Accept} header: the call with a {@code null}
 * literal compiles only while the endpoint has a single {@code scrape} overload with two arguments.
 */
final class DefaultFormatScrape {

    private DefaultFormatScrape() {
    }

    static HttpResponse<InputStream> scrape(PrometheusEndpoint endpoint, Set<String> includedNames) {
        return endpoint.scrape(null, includedNames);
    }
}
