package io.micronaut.configuration.metrics.binder.web;

import io.micronaut.http.uri.RouteCaptures;
import io.micronaut.http.uri.RouteTemplate;
import io.micronaut.http.uri.RouteTemplateVariable;

import java.util.List;

/**
 * A route template of another language than URI templates: {@code prefix:/path} matches the path and every path
 * below it.
 */
final class PrefixRouteTemplate implements RouteTemplate {

    private final String prefix;

    PrefixRouteTemplate(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public String expression() {
        return "prefix:" + prefix;
    }

    @Override
    public List<RouteTemplateVariable> variables() {
        return List.of();
    }

    @Override
    public RouteCaptures match(String rawPath) {
        return rawPath.equals(prefix) || rawPath.startsWith(prefix + "/") ? RouteCaptures.of(rawPath, List.of(), List.of()) : null;
    }

    @Override
    public RouteTemplate mount(String mountPrefix) {
        return new PrefixRouteTemplate(mountPrefix + prefix);
    }

    @Override
    public String requiredPrefix() {
        return prefix;
    }

    @Override
    public int rawLength() {
        return prefix.length();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PrefixRouteTemplate other && other.prefix.equals(prefix);
    }

    @Override
    public int hashCode() {
        return prefix.hashCode();
    }
}
