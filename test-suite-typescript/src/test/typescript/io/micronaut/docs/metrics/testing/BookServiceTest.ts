// tag::imports[]
import { MeterRegistry, Tags } from "java:io.micrometer.core.instrument";
import { TestObservationRegistry, TestObservationRegistryAssert } from "java:io.micrometer.observation.tck";
import { MeterRegistryAssert } from "java:io.micronaut.micrometer.test";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Test } from "java:org.junit.jupiter.api";
import { BookService } from "./BookService";
// end::imports[]

// tag::class[]
@MicronautTest
export class BookServiceTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private observationRegistry!: TestObservationRegistry;

    @Inject
    private bookService!: BookService;

    @Test
    recordsMetricsAndObservations(): void {
        this.bookService.find("Dune");

        MeterRegistryAssert.assertThat(this.meterRegistry)
            .hasTimerWithNameAndTags("books.find", Tags.of("exception", "none"), 1);
        TestObservationRegistryAssert.assertThat(this.observationRegistry)
            .hasObservationWithNameEqualTo("books.lookup");
    }
}
// end::class[]
