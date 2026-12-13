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
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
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
 * registered, so the filter adds no cost when meters are recorded. A value that cannot be
 * converted, such as {@code typo} in a list of percentiles, fails the creation of the filter with
 * a {@link ConfigurationException} that names the property.</p>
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
    private static final String PERCENTILES_KEY = DISTRIBUTION_PREFIX + ".percentiles";
    private static final String SLO_KEY = DISTRIBUTION_PREFIX + ".slo";
    private static final String MINIMUM_EXPECTED_VALUE = DISTRIBUTION_PREFIX + ".minimum-expected-value";
    private static final String MAXIMUM_EXPECTED_VALUE = DISTRIBUTION_PREFIX + ".maximum-expected-value";
    private static final String EXPIRY_KEY = DISTRIBUTION_PREFIX + ".expiry";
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
     * @param environment The environment, used to read the configured values as they were written and to
     *                    parse durations
     */
    public PropertiesMeterFilter(MetricsFilterProperties properties, Environment environment) {
        MetricsFilterProperties.Distribution distribution = properties.getDistribution();
        ConversionService conversionService = environment.getConversionService();
        RawValues raw = new RawValues(environment, List.of(ENABLE_PREFIX, PERCENTILES_HISTOGRAM,
            PERCENTILES_KEY, SLO_KEY, MINIMUM_EXPECTED_VALUE, MAXIMUM_EXPECTED_VALUE, EXPIRY_KEY, BUFFER_LENGTH));
        this.enable = raw.convert(ENABLE_PREFIX, properties.getEnable(), PropertiesMeterFilter::toBoolean);
        this.percentilesHistogram = raw.convert(PERCENTILES_HISTOGRAM, distribution.getPercentilesHistogram(),
            PropertiesMeterFilter::toBoolean);
        this.percentiles = raw.convert(PERCENTILES_KEY, distribution.getPercentiles(), PropertiesMeterFilter::toPercentiles);
        this.slo = raw.convert(SLO_KEY, distribution.getSlo(), (property, value) -> tokens(property, value).stream()
            .map(token -> MeterValue.parse(property, token, conversionService))
            .toArray(MeterValue[]::new));
        this.minimumExpectedValue = raw.convert(MINIMUM_EXPECTED_VALUE, distribution.getMinimumExpectedValue(),
            (property, value) -> MeterValue.parse(property, scalar(property, value), conversionService));
        this.maximumExpectedValue = raw.convert(MAXIMUM_EXPECTED_VALUE, distribution.getMaximumExpectedValue(),
            (property, value) -> MeterValue.parse(property, scalar(property, value), conversionService));
        this.expiry = raw.convert(EXPIRY_KEY, distribution.getExpiry(),
            (property, value) -> toDuration(property, value, conversionService));
        this.bufferLength = raw.convert(BUFFER_LENGTH, distribution.getBufferLength(), PropertiesMeterFilter::toInteger);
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

    private static Boolean toBoolean(String property, Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        // the values Micronaut reads as booleans, any other value is a mistake rather than false
        return switch (scalar(property, value).toLowerCase(Locale.ENGLISH)) {
            case "true", "yes", "y", "on" -> Boolean.TRUE;
            case "false", "no", "n", "off" -> Boolean.FALSE;
            default -> throw invalid(property, value, "Expected true or false");
        };
    }

    private static Integer toInteger(String property, Object value) {
        try {
            return Integer.valueOf(scalar(property, value));
        } catch (NumberFormatException _) {
            throw invalid(property, value, "Expected an integer such as 3");
        }
    }

    private static Duration toDuration(String property, Object value, ConversionService conversionService) {
        if (value instanceof Duration duration) {
            return duration;
        }
        return conversionService.convert(scalar(property, value), Duration.class)
            .orElseThrow(() -> invalid(property, value, "Expected a duration such as 30s"));
    }

    private static double[] toPercentiles(String property, Object value) {
        List<String> tokens = tokens(property, value);
        double[] percentiles = new double[tokens.size()];
        for (int i = 0; i < percentiles.length; i++) {
            String token = tokens.get(i);
            double percentile;
            try {
                percentile = Double.parseDouble(token);
            } catch (NumberFormatException _) {
                throw invalid(property, token, "Percentiles must be numbers between 0 and 1, for example 0.95");
            }
            // Micrometer only rejects an invalid percentile when the first matching meter is registered
            if (!(percentile >= 0 && percentile <= 1)) {
                throw new ConfigurationException("Invalid percentile " + token + " for '" + property
                    + "'. Percentiles must be between 0 and 1, for example 0.95");
            }
            percentiles[i] = percentile;
        }
        return percentiles;
    }

    /**
     * Splits a configured list into its tokens. A list may be configured as a single value such
     * as {@code 0.5,0.95}, as a list, or as a list of such values. Blank tokens are skipped.
     */
    private static List<String> tokens(String property, Object value) {
        List<String> tokens = new ArrayList<>();
        Iterable<?> items = value instanceof Iterable<?> iterable ? iterable : List.of(value);
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            for (String token : scalar(property, item).split(",")) {
                if (!token.isBlank()) {
                    tokens.add(token.trim());
                }
            }
        }
        return tokens;
    }

    private static String scalar(String property, Object value) {
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return value.toString().trim();
        }
        throw invalid(property, value, "Expected a single value");
    }

    private static ConfigurationException invalid(String property, Object value, String expected) {
        return new ConfigurationException("Invalid value '" + value + "' for '" + property + "'. " + expected);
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
            name = lastDot == -1 ? "" : name.substring(0, lastDot);
        }
        return null;
    }

    /**
     * Reads the configured values as they were written. The maps are bound with
     * {@link io.micronaut.core.naming.conventions.StringConvention#RAW} keys, which only sees keys
     * written with the dotted property prefix, so {@code MICRONAUT_METRICS_ENABLE_JVM} would be
     * missed. Their values are also converted leniently: a list element that is not a number is
     * dropped and a key whose value is not an integer or a duration is left out. The environment
     * cannot read them either, since it normalizes property names: {@code enable.myApp} and
     * {@code enable.my-app} are the same property to it, though they configure different meters.
     * The keys and their values are therefore read from every property source, with the spelling
     * of the key as written, and converted by the filter, which reports a value it cannot convert
     * with its property name.
     */
    private static final class RawValues {

        private final Environment environment;
        private final Map<String, Map<String, Object>> valuesByPrefix = new HashMap<>();

        RawValues(Environment environment, List<String> prefixes) {
            this.environment = environment;
            // the longest prefix wins: _PERCENTILES_HISTOGRAM_ALL is a percentiles-histogram key, not
            // a percentiles key for the histogram.all meters
            List<Map.Entry<String, String>> environmentPrefixes = new ArrayList<>(prefixes.size());
            for (String prefix : prefixes) {
                environmentPrefixes.add(Map.entry(toEnvironmentName(prefix) + "_", prefix));
            }
            environmentPrefixes.sort(Comparator.comparingInt((Map.Entry<String, String> entry) -> entry.getKey().length()).reversed());
            // a source of a higher order takes precedence, so its values are put last
            List<PropertySource> propertySources = new ArrayList<>(environment.getPropertySources());
            propertySources.sort(Comparator.comparingInt(PropertySource::getOrder));
            for (PropertySource propertySource : propertySources) {
                if (propertySource.getConvention() == PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
                    addEnvironmentValues(propertySource, environmentPrefixes);
                } else {
                    addPropertyValues(propertySource, prefixes);
                }
            }
        }

        /**
         * @param prefix     The property prefix of the map
         * @param configured The map bound with its keys as written, used for its keys and as the
         *                   value of a key that no property source has as written
         * @param converter  Converts the value of a property, failing with a
         *                   {@link ConfigurationException} that names the property when it cannot
         * @return The converted values of the configured keys and of the keys set with environment
         * variables. The value of each key is the one of the property source of the highest precedence
         * that has the key with that spelling.
         */
        <T> Map<String, T> convert(String prefix, @Nullable Map<String, ?> configured, BiFunction<String, Object, T> converter) {
            Map<String, Object> raw = valuesByPrefix.getOrDefault(prefix, Map.of());
            Map<String, @Nullable Object> keys = new LinkedHashMap<>(raw);
            if (configured != null) {
                configured.forEach((key, value) -> {
                    if (key != null) {
                        keys.putIfAbsent(key, value);
                    }
                });
            }
            if (keys.isEmpty()) {
                return Map.of();
            }
            Map<String, T> result = HashMap.newHashMap(keys.size());
            keys.forEach((key, value) -> {
                if (value != null) {
                    String property = prefix + "." + key;
                    result.put(key, converter.apply(property, resolvePlaceholders(value)));
                }
            });
            return Map.copyOf(result);
        }

        private Object resolvePlaceholders(Object value) {
            if (value instanceof CharSequence text) {
                return environment.getPlaceholderResolver().resolveRequiredPlaceholders(text.toString());
            }
            if (value instanceof Collection<?> values) {
                return values.stream().map(element -> element == null ? null : resolvePlaceholders(element)).toList();
            }
            return value;
        }

        private void addEnvironmentValues(PropertySource propertySource, List<Map.Entry<String, String>> environmentPrefixes) {
            for (String name : propertySource) {
                String upperCase = name.toUpperCase(Locale.ENGLISH);
                for (Map.Entry<String, String> environmentPrefix : environmentPrefixes) {
                    if (upperCase.startsWith(environmentPrefix.getKey()) && upperCase.length() > environmentPrefix.getKey().length()) {
                        String key = upperCase.substring(environmentPrefix.getKey().length()).toLowerCase(Locale.ENGLISH).replace('_', '.');
                        put(environmentPrefix.getValue(), key, propertySource.get(name));
                        break;
                    }
                }
            }
        }

        /**
         * Adds the values of the keys written as dotted properties. The bound map does not contain a
         * key whose value could not be converted, such as {@code buffer-length.my=seven}.
         */
        private void addPropertyValues(PropertySource propertySource, List<String> prefixes) {
            for (String name : propertySource) {
                for (String prefix : prefixes) {
                    // a prefix ends with a dot, so percentiles. never matches percentiles-histogram.
                    if (name.length() > prefix.length() + 1 && name.startsWith(prefix) && name.charAt(prefix.length()) == '.') {
                        String key = name.substring(prefix.length() + 1);
                        // an element of a list, the list itself is read with its key
                        if (key.indexOf('[') == -1) {
                            put(prefix, key, propertySource.get(name));
                        }
                        break;
                    }
                }
            }
        }

        private void put(String prefix, String key, @Nullable Object value) {
            if (value != null) {
                valuesByPrefix.computeIfAbsent(prefix, _ -> new LinkedHashMap<>()).put(key, value);
            }
        }

        private static String toEnvironmentName(String prefix) {
            return prefix.toUpperCase(Locale.ENGLISH).replace('.', '_').replace('-', '_');
        }
    }
}
