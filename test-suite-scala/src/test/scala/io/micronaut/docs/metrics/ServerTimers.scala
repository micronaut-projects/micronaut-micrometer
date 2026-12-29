package io.micronaut.docs.metrics

import io.micrometer.core.instrument.MeterRegistry

import java.util.concurrent.TimeUnit

object ServerTimers:

  /**
   * The number of requests in the `http.server.requests` timer with the tags. The server records it once the response
   * was written, and a timer is visible before its first sample, so this waits for up to 5 seconds.
   */
  def awaitCount(meterRegistry: MeterRegistry, tags: String*): Long =
    def count = Option(meterRegistry.find("http.server.requests").tags(tags*).timer()).fold(0L)(_.count())
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while count == 0 && System.nanoTime() < deadline do Thread.onSpinWait()
    count
