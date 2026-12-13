/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.configuration.metrics.micrometer.prometheus.pushgateway;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.scheduling.annotation.Scheduled;
import io.prometheus.metrics.exporter.pushgateway.PushGateway;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * PrometheusPushGatewayScheduler pushes data to Prometheus pushGateway.
 *
 * <p>Once {@linkplain #stop(ShutdownAction) stopped}, the scheduled pushes do nothing, and the shutdown operation runs
 * after the push in flight, if any, so that a push cannot recreate the metrics that the shutdown operation deleted.</p>
 */
@Singleton
@Requires(beans = PushGateway.class)
@Internal
final class PrometheusPushGatewayScheduler {

    private final PushGateway pushGateway;
    // held by a push and by the shutdown operation, so that they do not overlap
    private final ReentrantLock lock = new ReentrantLock();
    // guarded by lock
    private boolean stopped;

    PrometheusPushGatewayScheduler(PushGateway pushGateway) {
        this.pushGateway = pushGateway;
    }

    @Scheduled(
        fixedDelay = "${micronaut.metrics.export.prometheus.pushgateway.interval:1m}",
        initialDelay = "${micronaut.metrics.export.prometheus.pushgateway.initial-delay:1m}")
    void pushData() throws IOException {
        lock.lock();
        try {
            if (!stopped) {
                pushGateway.push();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Stops the scheduled pushes: waits for the push in flight, if any, then runs the shutdown operation before any
     * other push can start, and no push runs afterwards.
     *
     * @param action The shutdown operation
     * @throws IOException If the shutdown operation fails
     */
    void stop(ShutdownAction action) throws IOException {
        lock.lock();
        try {
            stopped = true;
            action.run(pushGateway);
        } finally {
            lock.unlock();
        }
    }

    /**
     * An operation on the Pushgateway when the application shuts down.
     */
    @FunctionalInterface
    interface ShutdownAction {
        /**
         * @param pushGateway The Pushgateway
         * @throws IOException If the operation fails
         */
        void run(PushGateway pushGateway) throws IOException;
    }

}
