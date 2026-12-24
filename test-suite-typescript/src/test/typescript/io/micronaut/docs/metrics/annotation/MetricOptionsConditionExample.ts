// tag::imports[]
import { Timed } from "java:io.micrometer.core.annotation";
import { MetricOptions } from "java:io.micronaut.configuration.metrics.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::class[]
@Singleton
export class MetricOptionsConditionExample {

    @MetricOptions({
        // If condition is set, the metric will only be processed and published when it evaluates to true
        condition: "#{ env['property'] == 'true' }"
    })
    @Timed({ value: "do_something_conditionally" })
    doSomething(): void {
        // ...
    }
}
// end::class[]
