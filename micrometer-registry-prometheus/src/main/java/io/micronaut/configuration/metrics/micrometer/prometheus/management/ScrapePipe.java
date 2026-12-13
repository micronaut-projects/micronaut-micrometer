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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A bounded buffer between the thread that writes a scrape and the threads that read the response.
 *
 * <p>The writer blocks while the buffer is full, so a slow or stalled reader bounds how far the scrape can advance
 * and a response never holds more than the buffer size in memory. Unlike {@link java.io.PipedInputStream}, the
 * buffer does not track the threads that use it, so successive reads can come from different threads, including
 * threads that terminate between reads.</p>
 *
 * <p>Closing the reading side cancels the scrape: a writer blocked on the full buffer fails, and the
 * {@linkplain #producer(Future) task of the scrape} is cancelled with interruption, so a scrape that has not started
 * does not start and a scrape blocked before it writes, for example in a gauge, is interrupted if its executor
 * interrupts cancelled tasks. A callback that is already running continues until it responds to the interruption or
 * returns.</p>
 *
 * @since 6.2.0
 */
@Internal
final class ScrapePipe {

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition readable = lock.newCondition();
    private final Condition writable = lock.newCondition();
    private final byte[] buffer;
    private final InputStream input = new Input();
    private final OutputStream output = new Output();
    private int readIndex;
    private int count;
    private boolean finished;
    private boolean completed;
    private @Nullable Throwable failure;
    private boolean readerClosed;
    private @Nullable Future<?> producer;

    /**
     * @param capacity The number of bytes the writer can advance ahead of the reader
     */
    ScrapePipe(int capacity) {
        this.buffer = new byte[capacity];
    }

    /**
     * @return The stream the response reads from
     */
    InputStream input() {
        return input;
    }

    /**
     * @return The stream the scrape writes to
     */
    OutputStream output() {
        return output;
    }

    /**
     * Sets the task that writes the scrape, cancelled with interruption when the reading side is closed before the
     * scrape {@linkplain #finish(boolean, Throwable) finished}. If the reading side is closed already, the task is
     * cancelled now.
     *
     * @param task The task of the scrape
     */
    void producer(Future<?> task) {
        lock.lock();
        try {
            if (!readerClosed) {
                if (!finished) {
                    producer = task;
                }
                return;
            }
        } finally {
            lock.unlock();
        }
        task.cancel(true);
    }

    /**
     * Ends the scrape. Readers receive the end of the stream once the buffer is drained if the scrape completed,
     * otherwise the failure: an {@link IOException} as is, any other failure, an {@link Error} included, as the cause
     * of an {@link IOException}.
     *
     * @param completed Whether the scrape completed
     * @param failure The failure of the scrape, if any
     */
    void finish(boolean completed, @Nullable Throwable failure) {
        lock.lock();
        try {
            this.finished = true;
            this.completed = completed;
            this.failure = failure;
            // the task is done: closing the reading side must not interrupt the thread that ran it
            this.producer = null;
            readable.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Closes the reading side. A writer blocked on the full buffer, and any later write, fails, and the task of the
     * scrape is cancelled, so the scrape stops.
     */
    void close() {
        Future<?> task;
        lock.lock();
        try {
            readerClosed = true;
            task = producer;
            producer = null;
            readable.signalAll();
            writable.signalAll();
        } finally {
            lock.unlock();
        }
        if (task != null) {
            task.cancel(true);
        }
    }

    private static InterruptedIOException interrupted() {
        Thread.currentThread().interrupt();
        return new InterruptedIOException("Interrupted while streaming the Prometheus scrape");
    }

    private final class Input extends InputStream {

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            int read = read(single, 0, 1);
            return read == -1 ? -1 : single[0] & 0xFF;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) {
                return 0;
            }
            lock.lock();
            try {
                while (count == 0 && !finished && !readerClosed) {
                    readable.await();
                }
                if (readerClosed) {
                    throw new IOException("Prometheus scrape stream closed");
                }
                if (count == 0) {
                    return endOfStream();
                }
                int read = Math.min(length, count);
                int first = Math.min(read, buffer.length - readIndex);
                System.arraycopy(buffer, readIndex, bytes, offset, first);
                System.arraycopy(buffer, 0, bytes, offset + first, read - first);
                readIndex = (readIndex + read) % buffer.length;
                count -= read;
                writable.signalAll();
                return read;
            } catch (InterruptedException _) {
                throw interrupted();
            } finally {
                lock.unlock();
            }
        }

        private int endOfStream() throws IOException {
            if (completed) {
                return -1;
            }
            if (failure instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Failed to scrape Prometheus meter registry", failure);
        }

        @Override
        public int available() {
            lock.lock();
            try {
                return count;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public void close() {
            ScrapePipe.this.close();
        }
    }

    private final class Output extends OutputStream {

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            int written = 0;
            lock.lock();
            try {
                while (written < length) {
                    while (count == buffer.length && !readerClosed) {
                        writable.await();
                    }
                    if (readerClosed) {
                        throw new IOException("Prometheus scrape stream closed by the reader");
                    }
                    int writeIndex = (readIndex + count) % buffer.length;
                    int chunk = Math.min(length - written, Math.min(buffer.length - count, buffer.length - writeIndex));
                    System.arraycopy(bytes, offset + written, buffer, writeIndex, chunk);
                    count += chunk;
                    written += chunk;
                    readable.signalAll();
                }
            } catch (InterruptedException _) {
                throw interrupted();
            } finally {
                lock.unlock();
            }
        }
    }
}
