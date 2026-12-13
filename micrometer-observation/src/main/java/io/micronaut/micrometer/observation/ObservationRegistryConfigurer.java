/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.micrometer.observation;

import io.micrometer.observation.GlobalObservationConvention;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;

import java.util.List;

/**
 * Configures an {@link ObservationRegistry} with the observation handlers, grouped by
 * {@link ObservationHandlerGrouping}, and the predicates, filters and global conventions of the
 * application context. Shared by the default registry and the test registry of
 * {@code micronaut-micrometer-test}, so that both are configured the same way.
 *
 * @author Graeme Rocher
 * @since 6.2.0
 */
@Internal
@Singleton
public final class ObservationRegistryConfigurer {

    /**
     * The common key values filter when no key values are configured: a bean, so that
     * {@link ObservationFilter} stays injectable, but not added to the registry.
     */
    static final ObservationFilter NO_COMMON_KEY_VALUES = context -> context;

    private final List<ObservationPredicate> observationPredicates;
    private final List<GlobalObservationConvention<?>> observationConventions;
    private final List<ObservationHandler<?>> observationHandlers;
    private final List<ObservationFilter> observationFilters;
    private final ObservationHandlerGrouping observationHandlerGrouping;

    ObservationRegistryConfigurer(List<ObservationPredicate> observationPredicates,
                                  List<GlobalObservationConvention<?>> observationConventions,
                                  List<ObservationHandler<?>> observationHandlers,
                                  List<ObservationFilter> observationFilters,
                                  ObservationHandlerGrouping observationHandlerGrouping) {
        this.observationPredicates = observationPredicates;
        this.observationConventions = observationConventions;
        this.observationHandlers = observationHandlers;
        this.observationFilters = observationFilters;
        this.observationHandlerGrouping = observationHandlerGrouping;
    }

    /**
     * Registers the handlers, predicates, filters and global conventions with the registry.
     *
     * @param registry The registry
     * @param <R>      The registry type
     * @return The registry
     */
    public <R extends ObservationRegistry> R configure(R registry) {
        ObservationRegistry.ObservationConfig config = registry.observationConfig();
        observationHandlerGrouping.apply(observationHandlers, config);
        observationPredicates.forEach(config::observationPredicate);
        for (ObservationFilter observationFilter : observationFilters) {
            if (observationFilter != NO_COMMON_KEY_VALUES) {
                config.observationFilter(observationFilter);
            }
        }
        observationConventions.forEach(config::observationConvention);
        return registry;
    }
}
