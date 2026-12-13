package io.micronaut.configuration.metrics.annotation;

import io.micrometer.common.annotation.ValueResolver;
import io.micrometer.core.annotation.Counted;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.aop.MeterTag;
import io.micronaut.core.annotation.Introspected;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@Singleton
class MeterTagTarget implements MeterTagApi {

    @Timed("metertag.timed.parameters")
    @MeterTag(key = "size", expression = "#{ #name.length() + 1 }")
    Integer parameters(@MeterTag("tenant") String tenant,
                       @MeterTag(key = "upper", resolver = UpperCaseResolver.class) String upper,
                       @MeterTag(key = "length", resolver = LengthResolver.class) String length,
                       @MeterTag(key = "zone", expression = "#{ 'zone-' + this.zone() }") String name,
                       @MeterTag("missing") Object missing) {
        return 1;
    }

    String zone() {
        return "a";
    }

    @Timed("metertag.timed.expression.resolver")
    Integer expressionResolver(@MeterTag(key = "reversed", expression = "reverse") String value) {
        return 1;
    }

    @Timed("metertag.timed.repeated")
    Integer repeated(@MeterTag("first") @MeterTag(key = "second", resolver = UpperCaseResolver.class) @MeterTag(key = "first", expression = "#{ 'ignored' }") String value) {
        return 1;
    }

    @Timed("metertag.timed.result")
    @MeterTag("result")
    Integer result(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("negative");
        }
        return value;
    }

    @Counted("metertag.counted")
    @MeterTag(key = "returned", resolver = UpperCaseResolver.class)
    String counted(@MeterTag("tenant") String tenant) {
        return "ok-" + tenant;
    }

    @Counted("metertag.counted.mono")
    @MeterTag("returned")
    Mono<String> countedMono(@MeterTag("tenant") String tenant) {
        return Mono.just("mono-" + tenant);
    }

    @Timed("metertag.timed.future")
    @MeterTag("result")
    CompletableFuture<String> timedFuture(@MeterTag("tenant") String tenant) {
        return CompletableFuture.supplyAsync(() -> "future-" + tenant);
    }

    @Timed(value = "metertag.long.task", longTask = true)
    Integer longTask(@MeterTag("tenant") String tenant, CountDownLatch started, CountDownLatch release) throws InterruptedException {
        started.countDown();
        release.await(10, TimeUnit.SECONDS);
        return 1;
    }

    @Override
    @Timed("metertag.timed.interface")
    public Integer fromInterface(String region) {
        return 1;
    }

    @Timed("metertag.timed.collision")
    @MeterTag("value")
    String collision(@MeterTag("value") String value) {
        return "returned-" + value;
    }

    @Timed("metertag.timed.unavailable")
    @Counted("metertag.counted.unavailable")
    @MeterTag(key = "size", expression = "#{ #name.length() }")
    @MeterTag("result")
    Integer failing(String name) {
        throw new IllegalStateException("failed");
    }

    @Timed("metertag.timed.flux")
    @Counted("metertag.counted.flux")
    @MeterTag(key = "size", expression = "#{ #name.length() }")
    @MeterTag("result")
    Flux<String> flux(String name) {
        return Flux.just(name, name);
    }

    @Timed("metertag.timed.throwing")
    @Counted("metertag.counted.throwing")
    Integer throwing(@MeterTag(key = "bad", resolver = ThrowingResolver.class) String bad,
                     @MeterTag("good") String good) {
        return 1;
    }

    @Timed(value = "metertag.long.task.throwing", longTask = true)
    Integer longTaskThrowing(@MeterTag(key = "bad", resolver = ThrowingResolver.class) String bad,
                             @MeterTag("good") String good,
                             CountDownLatch started,
                             CountDownLatch release) throws InterruptedException {
        started.countDown();
        release.await(10, TimeUnit.SECONDS);
        return 1;
    }

    @Timed("metertag.timed.plain.resolver")
    Integer plainResolver(@MeterTag(key = "length", resolver = PlainResolver.class) String value) {
        return 1;
    }

    @Timed("metertag.timed.failing.resolver")
    @Counted("metertag.counted.failing.resolver")
    Integer failingResolver(@MeterTag(key = "bad", resolver = FailingConstructorResolver.class) String bad,
                            @MeterTag("good") String good) {
        return 1;
    }

    @Timed("metertag.timed.failing.expression.resolver")
    @Counted("metertag.counted.failing.expression.resolver")
    Integer failingExpressionResolver(@MeterTag(key = "reversed", expression = "reverse") String value,
                                      @MeterTag("good") String good) {
        return 1;
    }

    @Timed("metertag.timed.bare")
    Integer bare(@MeterTag String tenant, @MeterTag String region) {
        return 1;
    }

    @Singleton
    static class UpperCaseResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            return String.valueOf(parameter).toUpperCase();
        }
    }

    @Introspected
    public static class LengthResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            return String.valueOf(String.valueOf(parameter).length());
        }
    }

    @Singleton
    static class ThrowingResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            throw new IllegalStateException("cannot resolve " + parameter);
        }
    }

    @Introspected
    public static class FailingConstructorResolver implements ValueResolver {
        public FailingConstructorResolver() {
            throw new IllegalStateException("cannot create the resolver");
        }

        @Override
        public String resolve(Object parameter) {
            return String.valueOf(parameter);
        }
    }

    /**
     * Neither a bean nor introspected: it is not instantiated by reflection.
     */
    public static class PlainResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            return String.valueOf(String.valueOf(parameter).length());
        }
    }
}
