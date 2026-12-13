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
package io.micronaut.micrometer.test;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.micrometer.observation.DefaultObservedFactory;
import io.micronaut.micrometer.observation.ObservationRegistryConfigurer;
import jakarta.inject.Singleton;

import static io.micronaut.core.util.StringUtils.FALSE;

/**
 * Replaces the {@link ObservationRegistry} of {@code micronaut-micrometer-observation} with a
 * {@link TestObservationRegistry}, so that tests can inject it and assert on the observations
 * with {@code TestObservationRegistryAssert}.
 *
 * <p>The registry is configured by the same {@link ObservationRegistryConfigurer} as the default
 * registry, with the same grouped handlers, predicates, filters and conventions, so observations
 * still produce meters and spans. It keeps every observation context in memory for the lifetime
 * of the application context. Set {@value #ENABLED} to {@code false} to keep the default
 * registry.</p>
 *
 * @author Graeme Rocher
 * @since 6.2.0
 */
@Factory
@Requires(classes = {DefaultObservedFactory.class, TestObservationRegistry.class})
@Requires(property = TestObservationRegistryFactory.ENABLED, notEquals = FALSE)
public class TestObservationRegistryFactory {

    /**
     * Whether the observation registry is replaced with a {@link TestObservationRegistry}.
     */
    public static final String ENABLED = "micrometer.observations.test-registry.enabled";

    /**
     * Creates the test observation registry.
     *
     * @param observationRegistryConfigurer The configurer shared with the default registry
     * @return The registry
     */
    @Singleton
    @Replaces(bean = ObservationRegistry.class, factory = DefaultObservedFactory.class)
    public TestObservationRegistry testObservationRegistry(ObservationRegistryConfigurer observationRegistryConfigurer) {
        return observationRegistryConfigurer.configure(TestObservationRegistry.create());
    }
}
