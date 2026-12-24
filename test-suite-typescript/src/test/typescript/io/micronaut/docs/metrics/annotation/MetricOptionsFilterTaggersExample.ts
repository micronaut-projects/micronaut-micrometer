// tag::imports[]
import { Timed } from "java:io.micrometer.core.annotation";
import { MetricOptions } from "java:io.micronaut.configuration.metrics.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { MethodNameTagger } from "./MethodNameTagger";

// tag::class[]
@Singleton
export class MetricOptionsFilterTaggersExample {

    @MetricOptions({
        filterTaggers: true, // Specify that not all taggers should be applied
        taggers: [MethodNameTagger] // Specific taggers to apply
    })
    @Timed({ value: "do_something" })
    doSomething(): void {
        // ...
    }
}
// end::class[]
