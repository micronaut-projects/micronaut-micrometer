package io.micronaut.configuration.metrics.graal;

import io.micrometer.common.annotation.ValueResolver;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.aop.MeterTag;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks that the {@link MeterTag} resolvers, which are not instantiated by reflection, resolve in a native image.
 */
@MicronautTest
class MeterTagTest {

    @Inject
    MeterRegistry meterRegistry;

    @Inject
    TaggedService service;

    @Test
    void testResolversResolveTheTagValues() {
        service.tagged("abc", "eu");

        var timer = meterRegistry.get("native.metertag").timer();
        assertEquals(1, timer.count());
        assertEquals("3", timer.getId().getTag("length"));
        assertEquals("EU", timer.getId().getTag("region"));
        assertEquals("result-abc", timer.getId().getTag("result"));
        assertEquals("4", timer.getId().getTag("size"));
    }

    @Singleton
    static class TaggedService {

        @Timed("native.metertag")
        @MeterTag("result")
        @MeterTag(key = "size", expression = "#{ #name.length() + 1 }")
        String tagged(@MeterTag(key = "length", resolver = LengthResolver.class) String name,
                      @MeterTag(key = "region", resolver = UpperCaseResolver.class) String region) {
            return "result-" + name;
        }
    }

    /**
     * A resolver that is not a bean, instantiated from its introspection.
     */
    @Introspected
    public static class LengthResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            return String.valueOf(String.valueOf(parameter).length());
        }
    }

    /**
     * A resolver bean.
     */
    @Singleton
    static class UpperCaseResolver implements ValueResolver {
        @Override
        public String resolve(Object parameter) {
            return String.valueOf(parameter).toUpperCase();
        }
    }
}
