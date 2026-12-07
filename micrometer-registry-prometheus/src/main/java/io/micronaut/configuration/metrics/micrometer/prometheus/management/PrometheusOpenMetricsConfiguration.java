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
package io.micronaut.configuration.metrics.micrometer.prometheus.management;

import io.micronaut.configuration.metrics.micrometer.prometheus.PrometheusMeterRegistryFactory;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

/**
 * The OpenMetrics settings of the {@code prometheus} endpoint.
 *
 * @param enabled Whether the endpoint returns the OpenMetrics format when the {@code Accept} header asks for it.
 *                When disabled, the Prometheus text format is returned instead. Default {@code true}.
 * @since 6.2.0
 */
@ConfigurationProperties(PrometheusOpenMetricsConfiguration.PREFIX)
public record PrometheusOpenMetricsConfiguration(@Bindable(defaultValue = "true") boolean enabled) {

    /**
     * The prefix of the OpenMetrics settings of the endpoint.
     */
    public static final String PREFIX = PrometheusMeterRegistryFactory.PROMETHEUS_CONFIG + ".endpoint.openmetrics";
}
