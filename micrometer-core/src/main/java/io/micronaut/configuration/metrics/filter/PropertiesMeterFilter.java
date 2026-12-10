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
package io.micronaut.configuration.metrics.filter;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import io.micronaut.configuration.metrics.annotation.RequiresMetrics;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySource;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.type.Argument;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

import static io.micronaut.configuration.metrics.filter.MetricsFilterProperties.ALL;
import static io.micronaut.configuration.metrics.filter.MetricsFilterProperties.DISTRIBUTION_PREFIX;
import static io.micronaut.configuration.metrics.filter.MetricsFilterProperties.ENABLE_PREFIX;

/**
 * A {@link MeterFilter} that applies the {@code micronaut.metrics.enable.*} and
 * {@code micronaut.metrics.distribution.*} configuration.
 *
 * <p>The bean only exists when at least one of those properties is set. Values are resolved once
 * when the filter is created, and Micrometer only consults meter filters when a meter is first
 * registered, so the filter adds no cost when meters are recorded.</p>
 *
 * <p>The maps are bound with their keys as written, so that meter names such as {@code myApp.requests}
 * keep their case. Environment variables such as {@code MICRONAUT_METRICS_ENABLE_JVM_GC} have no
 * such spelling: their keys are read as lower case meter names with {@code _} as the separator, so
 * this one disables the {@code jvm.gc} meters.</p>
 *
 * <p>The filter is ordered late so that the settings it applies take precedence over earlier
 * filters, such as the {@code micronaut.metrics.binders.web.server.*} shortcut.</p>
 *
 * @author Graeme Rocher
 * @since 6.2.0
 */
@Singleton
@RequiresMetrics
@Requires(condition = PropertiesMeterFilterCondition.class)
public class PropertiesMeterFilter implements MeterFilter, Ordered {

    /**
     * The order of the filter.
     */
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 100;

    private static final String PERCENTILES_HISTOGRAM = DISTRIBUTION_PREFIX + ".percentiles-histogram";
    private static final String PERCENTILES = DISTRIBUTION_PREFIX + ".percentiles";
    private static final String SLO = DISTRIBUTION_PREFIX + ".slo";
    private static final String MINIMUM_EXPECTED_VALUE = DISTRIBUTION_PREFIX + ".minimum-expected-value";
    private static final String MAXIMUM_EXPECTED_VALUE = DISTRIBUTION_PREFIX + ".maximum-expected-value";
    private static final String EXPIRY = DISTRIBUTION_PREFIX + ".expiry";
    private static final String BUFFER_LENGTH = DISTRIBUTION_PREFIX + ".buffer-length";

    private final Map<String, Boolean> enable;
    private final Map<String, Boolean> percentilesHistogram;
    private final Map<String, double[]> percentiles;
    private final Map<String, MeterValue[]> slo;
    private final Map<String, MeterValue> minimumExpectedValue;
    private final Map<String, MeterValue> maximumExpectedValue;
    private final Map<String, Duration> expiry;
    private final Map<String, Integer> bufferLength;
    private final boolean hasDistribution;

    /**
     * @param properties  The configuration
     * @param environment The environment, used to read keys set with environment variables and to
     *                    parse durations
     */
    public PropertiesMeterFilter(MetricsFilterProperties properties, Environment environment) {
        MetricsFilterProperties.Distribution distribution = properties.getDistribution();
        ConversionService conversionService = environment.getConversionService();
        EnvironmentKeys environmentKeys = new EnvironmentKeys(environment, List.of(ENABLE_PREFIX, PERCENTILES_HISTOGRAM,
            PERCENTILES, SLO, MINIMUM_EXPECTED_VALUE, MAXIMUM_EXPECTED_VALUE, EXPIRY, BUFFER_LENGTH));
        this.enable = transform(environmentKeys.merge(ENABLE_PREFIX, properties.getEnable(), Argument.BOOLEAN),
            (key, value) -> value);
        this.percentilesHistogram = transform(environmentKeys.merge(PERCENTILES_HISTOGRAM, distribution.getPercentilesHistogram(), Argument.BOOLEAN),
            (key, value) -> value);
        this.percentiles = transform(environmentKeys.merge(PERCENTILES, distribution.getPercentiles(), Argument.listOf(Double.class)),
            (key, values) -> toPercentiles(PERCENTILES + "." + key, values));
        this.slo = transform(environmentKeys.merge(SLO, distribution.getSlo(), Argument.listOf(String.class)),
            (key, values) -> parseAll(SLO + "." + key, values, conversionService));
        this.minimumExpectedValue = transform(environmentKeys.merge(MINIMUM_EXPECTED_VALUE, distribution.getMinimumExpectedValue(), Argument.STRING),
            (key, value) -> MeterValue.parse(MINIMUM_EXPECTED_VALUE + "." + key, value, conversionService));
        this.maximumExpectedValue = transform(environmentKeys.merge(MAXIMUM_EXPECTED_VALUE, distribution.getMaximumExpectedValue(), Argument.STRING),
            (key, value) -> MeterValue.parse(MAXIMUM_EXPECTED_VALUE + "." + key, value, conversionService));
        this.expiry = transform(environmentKeys.merge(EXPIRY, distribution.getExpiry(), Argument.of(Duration.class)),
            (key, value) -> value);
        this.bufferLength = transform(environmentKeys.merge(BUFFER_LENGTH, distribution.getBufferLength(), Argument.INT),
            (key, value) -> value);
        this.hasDistribution = !percentilesHistogram.isEmpty() || !percentiles.isEmpty() || !slo.isEmpty()
            || !minimumExpectedValue.isEmpty() || !maximumExpectedValue.isEmpty() || !expiry.isEmpty() || !bufferLength.isEmpty();
    }

    @Override
    public MeterFilterReply accept(Meter.Id id) {
        Boolean enabled = lookupWithFallbackToAll(enable, id);
        return enabled == null || enabled ? MeterFilterReply.NEUTRAL : MeterFilterReply.DENY;
    }

    @Override
    public DistributionStatisticConfig configure(Meter.Id id, DistributionStatisticConfig config) {
        if (!hasDistribution) {
            return config;
        }
        Meter.Type type = id.getType();
        return DistributionStatisticConfig.builder()
            .percentilesHistogram(lookupWithFallbackToAll(percentilesHistogram, id))
            .percentiles(lookupWithFallbackToAll(percentiles, id))
            .serviceLevelObjectives(toServiceLevelObjectives(type, lookup(slo, id)))
            .minimumExpectedValue(toValue(type, lookup(minimumExpectedValue, id)))
            .maximumExpectedValue(toValue(type, lookup(maximumExpectedValue, id)))
            .expiry(lookupWithFallbackToAll(expiry, id))
            .bufferLength(lookupWithFallbackToAll(bufferLength, id))
            .build()
            .merge(config);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    private static double[] toPercentiles(String property, List<Double> values) {
        double[] percentiles = values.stream()
            .filter(Objects::nonNull)
            .mapToDouble(Double::doubleValue)
            .toArray();
        for (double percentile : percentiles) {
            // Micrometer only rejects an invalid percentile when the first matching meter is registered
            if (!(percentile >= 0 && percentile <= 1)) {
                throw new ConfigurationException("Invalid percentile " + percentile + " for '" + property
                    + "'. Percentiles must be between 0 and 1, for example 0.95");
            }
        }
        return percentiles;
    }

    private static MeterValue[] parseAll(String property, List<String> values, ConversionService conversionService) {
        // a single property value such as "100ms,1s" may not have been split into a list
        return values.stream()
            .filter(Objects::nonNull)
            .flatMap(value -> Arrays.stream(value.split(",")))
            .filter(value -> !value.isBlank())
            .map(value -> MeterValue.parse(property, value, conversionService))
            .toArray(MeterValue[]::new);
    }

    private static double @Nullable [] toServiceLevelObjectives(Meter.Type type, MeterValue @Nullable [] values) {
        if (values == null) {
            return null;
        }
        double[] converted = Arrays.stream(values)
            .map(value -> value.getValue(type))
            .filter(Objects::nonNull)
            .mapToDouble(Double::doubleValue)
            .toArray();
        return converted.length == 0 ? null : converted;
    }

    @Nullable
    private static Double toValue(Meter.Type type, @Nullable MeterValue value) {
        return value == null ? null : value.getValue(type);
    }

    @Nullable
    private static <T> T lookupWithFallbackToAll(Map<String, T> values, Meter.Id id) {
        if (values.isEmpty()) {
            return null;
        }
        T value = lookup(values, id);
        return value != null ? value : values.get(ALL);
    }

    /**
     * Finds the value of the most specific prefix of the meter name: {@code a.b.c}, then
     * {@code a.b}, then {@code a}.
     */
    @Nullable
    private static <T> T lookup(Map<String, T> values, Meter.Id id) {
        if (values.isEmpty()) {
            return null;
        }
        String name = id.getName();
        while (!name.isEmpty()) {
            T result = values.get(name);
            if (result != null) {
                return result;
            }
            int lastDot = name.lastIndexOf('.');
            name = lastDot != -1 ? name.substring(0, lastDot) : "";
        }
        return null;
    }

    private static <S, T> Map<String, T> transform(@Nullable Map<String, S> source, BiFunction<String, S, T> function) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, T> result = HashMap.newHashMap(source.size());
        source.forEach((key, value) -> {
            if (key != null && value != null) {
                result.put(key, function.apply(key, value));
            }
        });
        return Map.copyOf(result);
    }

    /**
     * Reads the map keys set with environment variables. The maps are bound with
     * {@link io.micronaut.core.naming.conventions.StringConvention#RAW} keys, which only sees keys
     * written with the dotted property prefix, so {@code MICRONAUT_METRICS_ENABLE_JVM} would be
     * missed.
     */
    private static final class EnvironmentKeys {

        private final Environment environment;
        private final Map<String, List<String>> keysByPrefix = new HashMap<>();

        EnvironmentKeys(Environment environment, List<String> prefixes) {
            this.environment = environment;
            // the longest prefix wins: _PERCENTILES_HISTOGRAM_ALL is a percentiles-histogram key, not
            // a percentiles key for the histogram.all meters
            List<Map.Entry<String, String>> environmentPrefixes = new ArrayList<>(prefixes.size());
            for (String prefix : prefixes) {
                environmentPrefixes.add(Map.entry(toEnvironmentName(prefix) + "_", prefix));
            }
            environmentPrefixes.sort(Comparator.comparingInt((Map.Entry<String, String> entry) -> entry.getKey().length()).reversed());
            for (PropertySource propertySource : environment.getPropertySources()) {
                if (propertySource.getConvention() != PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
                    continue;
                }
                for (String name : propertySource) {
                    String upperCase = name.toUpperCase(Locale.ENGLISH);
                    for (Map.Entry<String, String> environmentPrefix : environmentPrefixes) {
                        if (upperCase.startsWith(environmentPrefix.getKey()) && upperCase.length() > environmentPrefix.getKey().length()) {
                            String key = upperCase.substring(environmentPrefix.getKey().length()).toLowerCase(Locale.ENGLISH).replace('_', '.');
                            keysByPrefix.computeIfAbsent(environmentPrefix.getValue(), _ -> new ArrayList<>()).add(key);
                            break;
                        }
                    }
                }
            }
        }

        /**
         * @param prefix     The property prefix of the map
         * @param configured The map bound with its keys as written
         * @param type       The value type
         * @return The map with the keys set with environment variables added. The values are
         * resolved with the precedence of the property sources.
         */
        <T> @Nullable Map<String, T> merge(String prefix, @Nullable Map<String, T> configured, Argument<T> type) {
            List<String> keys = keysByPrefix.get(prefix);
            if (keys == null) {
                return configured;
            }
            Map<String, T> merged = configured != null ? new LinkedHashMap<>(configured) : new LinkedHashMap<>();
            for (String key : keys) {
                environment.getProperty(prefix + "." + key, type).ifPresent(value -> merged.put(key, value));
            }
            return merged;
        }

        private static String toEnvironmentName(String prefix) {
            return prefix.toUpperCase(Locale.ENGLISH).replace('.', '_').replace('-', '_');
        }
    }
}
