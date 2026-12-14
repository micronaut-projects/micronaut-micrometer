/*
 * Copyright 2017-2019 original authors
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

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.management.endpoint.annotation.Endpoint;
import io.micronaut.management.endpoint.annotation.Read;
import io.micronaut.scheduling.TaskExecutors;
import io.prometheus.metrics.config.OpenMetrics2Properties;
import io.prometheus.metrics.config.PrometheusProperties;
import io.prometheus.metrics.config.PrometheusPropertiesLoader;
import io.prometheus.metrics.expositionformats.ExpositionFormatWriter;
import io.prometheus.metrics.expositionformats.ExpositionFormats;
import io.prometheus.metrics.expositionformats.OpenMetrics2TextFormatWriter;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;

/**
 * Adds a management endpoint for Prometheus.
 *
 * <p>The format of the scrape is negotiated from the {@code Accept} header fields, read in order: the Prometheus
 * text format ({@value #TEXT_FORMAT}), the OpenMetrics text format ({@value #OPENMETRICS_FORMAT}) or the Prometheus
 * protobuf format ({@value #PROTOBUF_FORMAT}). The quality of each format is that of the most specific media range
 * that matches it, the acceptable format with the highest quality is used, and a format with {@code q=0} is never
 * used. The text format is used when the header accepts none of them, unless it rejects the text format explicitly
 * with {@code q=0}: the response is then {@code 406 Not Acceptable}. The negotiated responses have the
 * {@code Vary: Accept} header.</p>
 *
 * @author graemerocher
 * @since 1.1
 */
@Endpoint(PrometheusEndpoint.ID)
public class PrometheusEndpoint {
    public static final String ID = "prometheus";

    /**
     * Whether OpenMetrics is one of the formats the endpoint can return, see
     * {@link PrometheusOpenMetricsConfiguration#enabled()}. Default {@code true}.
     *
     * @since 6.2.0
     */
    public static final String OPENMETRICS_ENABLED = PrometheusOpenMetricsConfiguration.PREFIX + ".enabled";

    static final String TEXT_FORMAT = "text/plain; version=0.0.4; charset=utf-8";
    static final String OPENMETRICS_FORMAT = "application/openmetrics-text; version=1.0.0; charset=utf-8";
    static final String PROTOBUF_FORMAT = "application/vnd.google.protobuf; proto=io.prometheus.client.MetricFamily; encoding=delimited";

    /**
     * The number of bytes the scrape can advance ahead of the response.
     */
    static final int SCRAPE_BUFFER_SIZE = 64 * 1024;

    private static final String WILDCARD = "*";
    private static final String Q_PARAMETER = "q";
    // a media type is more specific than a type range whatever the number of parameters
    private static final int PARAMETER_SPECIFICITY = 64;

    private final PrometheusMeterRegistry prometheusMeterRegistry;
    // the representations of the scrape, the text format first
    private final List<Representation> representations;
    private final ExecutorService scrapeExecutor;

    /**
     * @param prometheusMeterRegistry The meter registry
     */
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry) {
        this(prometheusMeterRegistry, PrometheusConfig.DEFAULT, true);
    }

    /**
     * @param prometheusMeterRegistry The meter registry
     * @param prometheusConfig The configuration of the meter registry, which selects the available formats
     * @param openMetricsEnabled Whether the OpenMetrics format can be returned
     * @since 6.2.0
     */
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry,
                              PrometheusConfig prometheusConfig,
                              boolean openMetricsEnabled) {
        this(prometheusMeterRegistry, prometheusConfig, openMetricsEnabled, ForkJoinPool.commonPool());
    }

    /**
     * @param prometheusMeterRegistry The meter registry
     * @param prometheusConfig The configuration of the meter registry, which selects the available formats
     * @param openMetricsConfiguration The OpenMetrics settings of the endpoint
     * @param scrapeExecutor The executor that writes the scrape while the response reads it
     * @since 6.2.0
     */
    @Inject
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry,
                              PrometheusConfig prometheusConfig,
                              PrometheusOpenMetricsConfiguration openMetricsConfiguration,
                              @Named(TaskExecutors.BLOCKING) ExecutorService scrapeExecutor) {
        this(prometheusMeterRegistry, prometheusConfig, openMetricsConfiguration.enabled(), scrapeExecutor);
    }

    /**
     * @param prometheusMeterRegistry The meter registry
     * @param prometheusConfig The configuration of the meter registry, which selects the available formats
     * @param openMetricsEnabled Whether the OpenMetrics format can be returned
     * @param scrapeExecutor The executor that writes the scrape while the response reads it
     * @since 6.2.0
     */
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry,
                              PrometheusConfig prometheusConfig,
                              boolean openMetricsEnabled,
                              ExecutorService scrapeExecutor) {
        this.prometheusMeterRegistry = prometheusMeterRegistry;
        this.representations = representations(ExpositionFormats.init(prometheusProperties(prometheusConfig)), openMetricsEnabled);
        this.scrapeExecutor = scrapeExecutor;
    }

    /**
     * @param prometheusMeterRegistry The meter registry
     * @param scrapeExecutor The executor that writes the scrape while the response reads it
     */
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry,
                              ExecutorService scrapeExecutor) {
        this(prometheusMeterRegistry, PrometheusConfig.DEFAULT, true, scrapeExecutor);
    }

    /**
     * Scrapes the data.
     *
     * @return the data
     * @deprecated Use the streamed endpoint response instead.
     */
    @Deprecated(since = "6.0")
    public String scrape() {
        return prometheusMeterRegistry.scrape();
    }

    /**
     * Scrapes the data in the Prometheus text format.
     *
     * @return the data
     * @deprecated Use {@link #scrape(String, Set)}, which negotiates the format.
     */
    @Deprecated(since = "6.2")
    // kept for the applications that call it, until the next major version
    @SuppressWarnings("java:S1133")
    public InputStream scrapeStream() {
        return scrape(TEXT_FORMAT, (Set<String>) null).body();
    }

    /**
     * The endpoint operation: scrapes the data in the format that the {@code Accept} header fields ask for, see
     * {@link #scrape(String, Set)}, which Java code that has no request calls. It has its own name, so that
     * {@code scrape(null, includedNames)} is not ambiguous.
     *
     * @param headers The headers of the request, whose {@code Accept} fields are read in order
     * @param includedNames The names of the Prometheus metrics to include, such as {@code jvm_memory_used_bytes}.
     * All the metrics are included when it is not set.
     * @return the data, with the content type of the format, or a {@code 406 Not Acceptable} response
     * @since 6.2.0
     */
    @Read(produces = {TEXT_FORMAT, OPENMETRICS_FORMAT, PROTOBUF_FORMAT})
    public HttpResponse<InputStream> scrapeRequest(HttpHeaders headers, @QueryValue @Nullable Set<String> includedNames) {
        return scrape(headers.getAll(HttpHeaders.ACCEPT), includedNames);
    }

    /**
     * Scrapes the data in the format that the {@code Accept} header asks for.
     *
     * <p>The scrape is written on the scrape executor through a bounded buffer of {@value #SCRAPE_BUFFER_SIZE}
     * bytes that the response body reads from, so a response holds at most that much of the scrape in memory.
     * The body can be read by successive threads, including threads that terminate between reads. A failure of
     * the scrape is reported by the body once the buffered data has been read, with the failure as the cause. Closing
     * the body early stops the scrape: a queued scrape does not start, a scrape blocked on the full buffer fails,
     * and the task of a running scrape is cancelled with interruption. Whether the thread of a running scrape is
     * interrupted depends on the scrape executor, and a meter callback that is already running continues until it
     * responds to the interruption or returns.</p>
     *
     * @param accept The {@code Accept} header, or {@code null} for the Prometheus text format
     * @param includedNames The names of the Prometheus metrics to include, such as {@code jvm_memory_used_bytes}.
     * All the metrics are included when it is not set.
     * @return the data, with the content type of the format, or a {@code 406 Not Acceptable} response
     * @since 6.2.0
     */
    public HttpResponse<InputStream> scrape(@Nullable String accept, @Nullable Set<String> includedNames) {
        return scrape(accept == null ? List.of() : List.of(accept), includedNames);
    }

    private HttpResponse<InputStream> scrape(List<String> accept, @Nullable Set<String> includedNames) {
        ExpositionFormatWriter writer = findWriter(accept);
        if (writer == null) {
            return HttpResponse.<InputStream>status(HttpStatus.NOT_ACCEPTABLE).header(HttpHeaders.VARY, HttpHeaders.ACCEPT);
        }
        String contentType = writer.getContentType();
        // a copy, as the caller can change its set while the scrape is queued or running
        Set<String> names = includedNames == null || includedNames.isEmpty() ? null : new HashSet<>(includedNames);
        ScrapePipe pipe = new ScrapePipe(SCRAPE_BUFFER_SIZE);
        try {
            // closing the body cancels the task: a queued scrape does not start, a running one is interrupted
            pipe.producer(scrapeExecutor.submit(() -> writeScrape(pipe, contentType, names)));
        } catch (RejectedExecutionException e) {
            pipe.close();
            throw e;
        }
        // the format depends on the Accept header: a cache must not reuse it for another one
        return HttpResponse.ok(pipe.input()).contentType(contentType).header(HttpHeaders.VARY, HttpHeaders.ACCEPT);
    }

    @SuppressWarnings("java:S1181") // an error is passed to the reader and rethrown, not swallowed
    private void writeScrape(ScrapePipe pipe, String contentType, @Nullable Set<String> includedNames) {
        boolean completed = false;
        Throwable failure = null;
        try {
            // the registry selects the same writer from its content type, as its formats use the same properties
            prometheusMeterRegistry.scrape(pipe.output(), contentType, includedNames);
            completed = true;
        } catch (IOException | RuntimeException e) {
            failure = e;
        } catch (Error e) {
            // the reader gets the error as the cause of its failure, and the task fails with it
            failure = e;
            throw e;
        } finally {
            pipe.finish(completed, failure);
        }
    }

    /**
     * Negotiates the format as in RFC 9110 (sections 12.4.2 and 12.5.1): the quality of each available representation
     * is the quality of the most specific media range of the {@code Accept} header that matches it, a representation
     * whose quality is {@code 0} is not acceptable, and the acceptable representation with the highest quality is used.
     * For equal qualities the representation whose range comes first in the header is used, then the first of text,
     * OpenMetrics 1, OpenMetrics 2 and protobuf.
     *
     * @param accept The {@code Accept} header fields, in order
     * @return The writer, the Prometheus text format when the header accepts none of the representations, or
     * {@code null} if it also rejects the text format explicitly
     */
    private @Nullable ExpositionFormatWriter findWriter(List<String> accept) {
        Representation text = representations.get(0);
        List<MediaRange> ranges = MediaRange.parseAll(accept);
        if (ranges.isEmpty()) {
            return text.writer();
        }
        Representation best = null;
        MediaRange bestRange = null;
        for (Representation representation : representations) {
            MediaRange range = representation.mostSpecificRange(ranges);
            if (isPreferred(range, bestRange)) {
                best = representation;
                bestRange = range;
            }
        }
        if (best != null) {
            return best.writer();
        }
        MediaRange textRange = text.mostSpecificRange(ranges);
        // the default, unless the header rejects it with q=0
        return textRange != null && textRange.quality().signum() == 0 ? null : text.writer();
    }

    /**
     * @param range The most specific range of a representation, or {@code null} if no range matches it
     * @param best  The range of the representation selected so far, or {@code null}
     * @return Whether the representation is acceptable and preferred to the one selected so far: its quality is
     * higher, or equal and its range comes first in the header
     */
    private static boolean isPreferred(@Nullable MediaRange range, @Nullable MediaRange best) {
        if (range == null || range.quality().signum() <= 0) {
            return false;
        }
        if (best == null) {
            return true;
        }
        int comparison = range.quality().compareTo(best.quality());
        return comparison > 0 || comparison == 0 && range.index() < best.index();
    }

    /**
     * @param expositionFormats  The formats of the registry
     * @param openMetricsEnabled Whether the OpenMetrics formats can be returned
     * @return The representations, in the order of preference for equal qualities
     */
    private static List<Representation> representations(ExpositionFormats expositionFormats, boolean openMetricsEnabled) {
        List<Representation> representations = new ArrayList<>(4);
        representations.add(Representation.of(expositionFormats.getPrometheusTextFormatWriter()));
        if (openMetricsEnabled) {
            OpenMetrics2TextFormatWriter openMetrics2 = expositionFormats.getOpenMetrics2TextFormatWriter();
            OpenMetrics2Properties openMetrics2Properties = openMetrics2.getOpenMetrics2Properties();
            // without content negotiation OpenMetrics 2 replaces OpenMetrics 1, see ExpositionFormats#findWriter
            if (!openMetrics2Properties.getEnabled() || openMetrics2Properties.getContentNegotiation()) {
                representations.add(Representation.of(expositionFormats.getOpenMetricsTextFormatWriter()));
            }
            if (openMetrics2Properties.getEnabled()) {
                representations.add(Representation.of(openMetrics2));
            }
        }
        representations.add(Representation.of(expositionFormats.getPrometheusProtobufWriter()));
        return List.copyOf(representations);
    }

    private static PrometheusProperties prometheusProperties(PrometheusConfig prometheusConfig) {
        // the same properties as PrometheusMeterRegistry, so that the formats match those of the registry
        Properties properties = prometheusConfig.prometheusProperties();
        return properties != null ? PrometheusPropertiesLoader.load(properties) : PrometheusPropertiesLoader.load();
    }

    /**
     * A representation of the scrape: a writer and the media type of its content.
     *
     * @param writer     The writer
     * @param mediaType  The media type of the content of the writer
     */
    private record Representation(ExpositionFormatWriter writer, MediaRange mediaType) {

        static Representation of(ExpositionFormatWriter writer) {
            return new Representation(writer, Objects.requireNonNull(MediaRange.parse(writer.getContentType(), 0)));
        }

        @Nullable MediaRange mostSpecificRange(List<MediaRange> ranges) {
            MediaRange result = null;
            int specificity = -1;
            for (MediaRange range : ranges) {
                int rangeSpecificity = specificity(range);
                if (rangeSpecificity > specificity) {
                    result = range;
                    specificity = rangeSpecificity;
                }
            }
            return result;
        }

        /**
         * A range matches when its type and subtype match, or are wildcards, and each of its parameters that the
         * representation has, such as {@code version} or {@code charset}, has the same value, ignoring case. The
         * parameters that the representation does not have, such as {@code escaping}, do not select a representation.
         *
         * @param range A media range
         * @return The specificity of the range if it matches, otherwise {@code -1}: {@code *}{@code /*} is less specific
         * than a type range such as {@code text/*}, which is less specific than a media type, which is less specific than
         * a media type with more matching parameters
         */
        int specificity(MediaRange range) {
            int specificity;
            if (WILDCARD.equals(range.type())) {
                specificity = 0;
            } else if (!range.type().equals(mediaType.type())) {
                return -1;
            } else if (WILDCARD.equals(range.subtype())) {
                specificity = 1;
            } else if (range.subtype().equals(mediaType.subtype())) {
                specificity = 2;
            } else {
                return -1;
            }
            int matchedParameters = 0;
            for (Map.Entry<String, String> parameter : range.parameters().entrySet()) {
                String value = mediaType.parameters().get(parameter.getKey());
                if (value != null) {
                    if (!value.equalsIgnoreCase(parameter.getValue())) {
                        return -1;
                    }
                    matchedParameters++;
                }
            }
            return specificity * PARAMETER_SPECIFICITY + matchedParameters;
        }
    }

    /**
     * A media range of the {@code Accept} header, or the media type of a representation.
     *
     * @param type       The type, in lower case
     * @param subtype    The subtype, in lower case
     * @param parameters The parameters other than the quality, with their names in lower case
     * @param quality    The quality, {@code 1} when the range has no {@code q} parameter (its name is case-insensitive)
     * @param index      The position of the range in the header
     */
    private record MediaRange(String type, String subtype, Map<String, String> parameters, BigDecimal quality, int index) {

        /**
         * @param accept The {@code Accept} header fields
         * @return The valid media ranges, in the order of the fields
         */
        static List<MediaRange> parseAll(List<String> accept) {
            List<MediaRange> ranges = new ArrayList<>();
            for (String field : accept) {
                for (String value : split(field, ',')) {
                    MediaRange range = parse(value, ranges.size());
                    if (range != null) {
                        ranges.add(range);
                    }
                }
            }
            return ranges;
        }

        /**
         * Splits at each separator that is not in a quoted string, in which a backslash escapes the next character.
         *
         * @param value The value
         * @param separator The separator
         * @return The parts
         */
        private static List<String> split(String value, char separator) {
            List<String> parts = new ArrayList<>();
            boolean quoted = false;
            int start = 0;
            int i = 0;
            while (i < value.length()) {
                char c = value.charAt(i);
                if (quoted && c == '\\') {
                    // the escaped character is skipped
                    i++;
                } else if (c == '"') {
                    quoted = !quoted;
                } else if (c == separator && !quoted) {
                    parts.add(value.substring(start, i));
                    start = i + 1;
                }
                i++;
            }
            parts.add(value.substring(start));
            return parts;
        }

        /**
         * @param value A media range
         * @param index The position of the range in the header
         * @return The range, or {@code null} if it is invalid
         */
        static @Nullable MediaRange parse(String value, int index) {
            List<String> parts = split(value, ';');
            String name = parts.get(0).trim().toLowerCase(Locale.ROOT);
            int slash = name.indexOf('/');
            if (slash <= 0 || slash == name.length() - 1) {
                return null;
            }
            Map<String, String> parameters = new HashMap<>();
            BigDecimal quality = BigDecimal.ONE;
            for (String part : parts.subList(1, parts.size())) {
                int equals = part.indexOf('=');
                if (equals <= 0) {
                    continue;
                }
                String parameterName = part.substring(0, equals).trim().toLowerCase(Locale.ROOT);
                String parameterValue = unquote(part.substring(equals + 1).trim());
                if (Q_PARAMETER.equals(parameterName)) {
                    quality = quality(parameterValue);
                    if (quality == null) {
                        return null;
                    }
                } else {
                    parameters.put(parameterName, parameterValue);
                }
            }
            return new MediaRange(name.substring(0, slash), name.substring(slash + 1), parameters, quality, index);
        }

        private static @Nullable BigDecimal quality(String value) {
            try {
                BigDecimal quality = new BigDecimal(value);
                return quality.signum() < 0 || quality.compareTo(BigDecimal.ONE) > 0 ? null : quality;
            } catch (NumberFormatException _) {
                return null;
            }
        }

        private static String unquote(String value) {
            if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
                return value;
            }
            int end = value.length() - 1;
            StringBuilder unquoted = new StringBuilder(end - 1);
            int i = 1;
            while (i < end) {
                char c = value.charAt(i);
                if (c == '\\' && i + 1 < end) {
                    // a quoted pair: the escaped character
                    i++;
                    c = value.charAt(i);
                }
                unquoted.append(c);
                i++;
            }
            return unquoted.toString();
        }
    }
}
