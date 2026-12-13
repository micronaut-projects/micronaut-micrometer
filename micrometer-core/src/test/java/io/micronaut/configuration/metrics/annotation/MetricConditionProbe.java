package io.micronaut.configuration.metrics.annotation;

import jakarta.inject.Singleton;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Enables the metrics of {@link ConditionExpressionTarget}, whose tag expressions fail while
 * the metrics are disabled.
 */
@Singleton
public class MetricConditionProbe {

    private final AtomicInteger tagCalls = new AtomicInteger();
    private volatile boolean enabled;

    /**
     * @return The number of evaluations of the tag expressions
     */
    public int getTagCalls() {
        return tagCalls.get();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String tag() {
        tagCalls.incrementAndGet();
        if (!enabled) {
            throw new IllegalStateException("A tag expression was evaluated while the condition is false");
        }
        return "ok";
    }
}
