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
package io.micronaut.configuration.metrics.micrometer;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.exceptions.ConfigurationException;

import java.util.Locale;

/**
 * The exemplar settings that the registries which support exemplars, OTLP and Prometheus, share.
 *
 * <p>With {@code enabled} set to {@code false} the registries record no exemplars, also from an exemplar provider
 * of the application.</p>
 *
 * @since 6.2.0
 */
@ConfigurationProperties(ExemplarsConfiguration.PREFIX)
public final class ExemplarsConfiguration {

    /**
     * The prefix of the exemplar settings.
     */
    public static final String PREFIX = MeterRegistryFactory.MICRONAUT_METRICS + "exemplars";

    /**
     * Whether the registries record exemplars.
     */
    public static final String ENABLED = PREFIX + ".enabled";

    /**
     * Which spans exemplars are recorded for.
     */
    public static final String INCLUDE = PREFIX + ".include";

    private boolean recordExemplars = true;
    private Include includedSpans = Include.SAMPLED_TRACES;

    /**
     * @return Whether the registries record exemplars. Default {@code true}.
     */
    public boolean isEnabled() {
        return recordExemplars;
    }

    /**
     * @param enabled Whether the registries record exemplars
     */
    public void setEnabled(boolean enabled) {
        this.recordExemplars = enabled;
    }

    /**
     * @return Which spans exemplars are recorded for. Default {@link Include#SAMPLED_TRACES}.
     */
    public Include getInclude() {
        return includedSpans;
    }

    /**
     * @param include Which spans exemplars are recorded for: {@code sampled-traces} for sampled spans only, or
     *                {@code all} for every span
     * @throws ConfigurationException If the value is not one of them
     */
    public void setInclude(String include) {
        this.includedSpans = Include.of(include);
    }

    /**
     * @return Whether exemplars are recorded for spans that are not sampled
     */
    public boolean allSpans() {
        return includedSpans == Include.ALL;
    }

    /**
     * The spans that exemplars are recorded for.
     */
    public enum Include {
        /**
         * Sampled spans only, configured as {@code sampled-traces}.
         */
        SAMPLED_TRACES("sampled-traces"),
        /**
         * Every span, configured as {@code all}.
         */
        ALL("all");

        private final String value;

        Include(String value) {
            this.value = value;
        }

        /**
         * @return The configuration value
         */
        public String value() {
            return value;
        }

        /**
         * @param value A configuration value, such as {@code sampled-traces}, or the name of a constant, ignoring case
         * @return The constant
         * @throws ConfigurationException If the value is not one of them, so that a typo is not ignored
         */
        static Include of(String value) {
            String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
            for (Include include : values()) {
                if (include.value.equals(normalized)) {
                    return include;
                }
            }
            throw new ConfigurationException("Invalid value '" + value + "' of " + INCLUDE + ": expected sampled-traces or all");
        }
    }
}
