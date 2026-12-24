package io.micronaut.docs.metrics.testing

// tag::imports[]
import io.micrometer.core.instrument.{MeterRegistry, Tags}
import io.micrometer.observation.tck.{TestObservationRegistry, TestObservationRegistryAssert}
import io.micronaut.micrometer.test.MeterRegistryAssert
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Test
// end::imports[]

// tag::class[]
@MicronautTest
class BookServiceTest(
  meterRegistry: MeterRegistry,
  observationRegistry: TestObservationRegistry,
  bookService: BookService
):

  @Test
  def recordsMetricsAndObservations(): Unit =
    bookService.find("Dune")

    MeterRegistryAssert.assertThat(meterRegistry)
      .hasTimerWithNameAndTags("books.find", Tags.of("exception", "none"), 1)

    TestObservationRegistryAssert.assertThat(observationRegistry)
      .hasObservationWithNameEqualTo("books.lookup")
// end::class[]
