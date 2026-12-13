/*
 * Copyright 2017-2024 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.configuration.metrics.binder.web;

import io.micronaut.http.uri.RouteTemplate;
import io.micronaut.http.uri.UriRouteTemplate;
import io.micronaut.web.router.UriRouteInfo;

/**
 * The path of a route, the value of the {@code uri} tag.
 */
final class RoutePaths {

    private RoutePaths() {
    }

    /**
     * {@link UriRouteInfo#getUriMatchTemplate()} throws for a route whose template is of another template language, so
     * the path is that of the URI template of the route, or else the expression of its template.
     *
     * @param routeInfo The route
     * @return The path of the route
     */
    static String of(UriRouteInfo<?, ?> routeInfo) {
        RouteTemplate template = routeInfo.getRouteTemplate();
        if (template instanceof UriRouteTemplate uriRouteTemplate) {
            // the template computes its path string once and keeps it
            return uriRouteTemplate.getUriMatchTemplate().toPathString();
        }
        return template.expression();
    }
}
