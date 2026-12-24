// tag::imports[]
import { Tag } from "java:io.micrometer.core.instrument";
import { MeterFilter } from "java:io.micrometer.core.instrument.config";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { Requires } from "java:io.micronaut.context.annotation";

@Requires({ property: "spec.name", value: "MeterFilterFactoryTest" })
// tag::class[]
@Factory
export class MeterFilterFactory {

    /**
     * Add global tags to all metrics.
     *
     * @return meter filter
     */
    @Bean
    @Singleton
    addCommonTagFilter(): MeterFilter {
        return MeterFilter.commonTags([Tag.of("scope", "demo")]);
    }

    /**
     * Rename a tag key for every metric beginning with a given prefix.
     *
     * This will rename the metric name http.server.requests tag value called `method` to `httpmethod`
     *
     * OLD: http.server.requests ['method':'GET", ...]
     * NEW: http.server.requests ['httpmethod':'GET", ...]
     *
     * @return meter filter
     */
    @Bean
    @Singleton
    renameFilter(): MeterFilter {
        return MeterFilter.renameTag("http.server.requests", "method", "httpmethod");
    }
}
// end::class[]
