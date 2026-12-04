/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.configuration.metrics.binder.web.config;

import io.micronaut.context.annotation.ConfigurationProperties;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The paths of the HTTP server requests that are not recorded in {@code http.server.requests}.
 *
 * @param exclusions The regular expressions of the paths not to record. A request is not recorded
 *                   when its path matches one of the expressions entirely
 * @since 6.2.0
 */
@ConfigurationProperties(HttpMetricsExclusionsConfig.PREFIX)
public record HttpMetricsExclusionsConfig(@Nullable List<String> exclusions) {

    /**
     * The prefix of the HTTP metrics filter settings.
     */
    public static final String PREFIX = "micronaut.metrics.http";

    /**
     * The paths of the HTTP client requests that are not recorded in {@code http.client.requests}.
     *
     * @param exclusions The regular expressions of the paths not to record. A request is not
     *                   recorded when its path matches one of the expressions entirely
     * @since 6.2.0
     */
    @ConfigurationProperties("client")
    public record Client(@Nullable List<String> exclusions) {
    }
}
