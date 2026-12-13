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

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.management.endpoint.annotation.Endpoint;
import io.micronaut.management.endpoint.annotation.Read;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;

/**
 * Adds a management endpoint for Prometheus.
 *
 * @author graemerocher
 * @since 1.1
 */
@Endpoint(PrometheusEndpoint.ID)
public class PrometheusEndpoint {
    public static final String ID = "prometheus";

    /**
     * The number of bytes the scrape can advance ahead of the response.
     */
    static final int SCRAPE_BUFFER_SIZE = 64 * 1024;

    private final PrometheusMeterRegistry prometheusMeterRegistry;
    private final ExecutorService scrapeExecutor;

    /**
     * @param prometheusMeterRegistry The meter registry
     */
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry) {
        this(prometheusMeterRegistry, ForkJoinPool.commonPool());
    }

    /**
     * @param prometheusMeterRegistry The meter registry
     * @param scrapeExecutor The executor that writes the scrape while the response reads it
     */
    @Inject
    public PrometheusEndpoint(PrometheusMeterRegistry prometheusMeterRegistry,
                              @Named(TaskExecutors.BLOCKING) ExecutorService scrapeExecutor) {
        this.prometheusMeterRegistry = prometheusMeterRegistry;
        this.scrapeExecutor = scrapeExecutor;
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
     * Scrapes the data.
     *
     * <p>The scrape is written on the scrape executor through a bounded buffer of {@value #SCRAPE_BUFFER_SIZE}
     * bytes that the returned stream reads from, so a response holds at most that much of the scrape in memory.
     * The stream can be read by successive threads, including threads that terminate between reads. A failure of
     * the scrape is reported by the stream once the buffered data has been read: an {@link IOException} of the
     * scrape is thrown as is, and any other failure is thrown as an {@link IOException} with the failure as its
     * cause. Closing the stream early stops the scrape: a queued scrape does not start, a scrape blocked on the full
     * buffer fails, and the task of a running scrape is cancelled with interruption. Whether the thread of a running
     * scrape is interrupted depends on the scrape executor, and a meter callback that is already running continues
     * until it responds to the interruption or returns.</p>
     *
     * @return the data
     */
    @Read(produces = "text/plain; version=0.0.4")
    public InputStream scrapeStream() {
        ScrapePipe pipe = new ScrapePipe(SCRAPE_BUFFER_SIZE);
        try {
            // closing the stream cancels the task: a queued scrape does not start, a running one is interrupted
            pipe.producer(scrapeExecutor.submit(() -> writeScrape(pipe)));
        } catch (RejectedExecutionException e) {
            pipe.close();
            throw e;
        }
        return pipe.input();
    }

    // the Error is caught only to hand it to the reader, and rethrown
    @SuppressWarnings("java:S1181")
    private void writeScrape(ScrapePipe pipe) {
        boolean completed = false;
        Throwable failure = null;
        try {
            prometheusMeterRegistry.scrape(pipe.output());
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
}
