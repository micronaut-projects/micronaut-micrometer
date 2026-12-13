package io.micronaut.configuration.metrics.annotation;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * A future that completes on another thread when its first callback is registered, and returns
 * from that registration only once the recording that the completion runs has started, so that a
 * later registration sees a completed future while the recording is still in progress.
 *
 * @param <T> The value type
 */
final class CompletingOnFirstCallbackFuture<T> extends CompletableFuture<T> {

    private final T value;
    private final CountDownLatch recording;
    private final AtomicBoolean first = new AtomicBoolean();

    CompletingOnFirstCallbackFuture(T value, CountDownLatch recording) {
        this.value = value;
        this.recording = recording;
    }

    @Override
    public CompletableFuture<T> whenComplete(BiConsumer<? super T, ? super Throwable> action) {
        CompletableFuture<T> dependent = super.whenComplete(action);
        if (first.compareAndSet(false, true)) {
            Thread.ofPlatform().start(() -> complete(value));
            try {
                if (!recording.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The recording did not start");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        return dependent;
    }

    @Override
    public <U> CompletableFuture<U> newIncompleteFuture() {
        // the dependents are plain futures
        return new CompletableFuture<>();
    }
}
