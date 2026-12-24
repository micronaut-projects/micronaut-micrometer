// tag::imports[]
import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
// end::imports[]

// tag::class[]
@Controller
export class IndexController {

    constructor(private readonly meterRegistry: MeterRegistry) {
    }

    @Get("/hello/{name}")
    async hello(@NotBlank name: string): Promise<string> {
        this.meterRegistry
            .counter("web.access", "controller", "index", "action", "hello")
            .increment();
        return `Hello ${name}`;
    }
}
// end::class[]
