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
package io.micronaut.micrometer.observation.http;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

/**
 * Configuration of the HTTP server observations recorded with the default convention.
 *
 * @param name The name of the HTTP server observations, and so of the timers they record,
 *             {@value #DEFAULT_NAME} by default. It applies to the default convention, not to a
 *             {@code ServerRequestObservationConvention} bean.
 * @since 6.2.0
 */
@ConfigurationProperties(ObservationHttpServerRequestsConfiguration.PREFIX)
public record ObservationHttpServerRequestsConfiguration(@Bindable(defaultValue = DEFAULT_NAME) String name) {

    /**
     * The prefix of the configuration.
     */
    public static final String PREFIX = "micrometer.observations.http.server.requests";

    /**
     * The default name of the HTTP server observations.
     */
    public static final String DEFAULT_NAME = "http.server.requests";
}
