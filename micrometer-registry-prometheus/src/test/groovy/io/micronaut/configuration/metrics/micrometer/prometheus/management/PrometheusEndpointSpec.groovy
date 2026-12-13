package io.micronaut.configuration.metrics.micrometer.prometheus.management

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics
import io.micrometer.core.instrument.binder.system.ProcessorMetrics
import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.PendingFeature
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Callable

class PrometheusEndpointSpec extends Specification {

    PollingConditions conditions = new PollingConditions(timeout: 10)

    def setupSpec() {
        def registry = embeddedServer.applicationContext.getBean(MeterRegistry)

        new JvmMemoryMetrics().bindTo(registry)
        new ProcessorMetrics().bindTo(registry)
    }

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            'endpoints.prometheus.sensitive'                  : false,
            'micronaut.metrics.export.prometheus.descriptions': false
    ])

    @Shared
    @AutoCleanup
    HttpClient client = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    void "test prometheus scrape"() {
        expect:
        client.toBlocking().retrieve('/prometheus').contains('jvm_memory_used')
    }

    void "test prometheus scrape runs off the event loop"() {
        given:
        def registry = embeddedServer.applicationContext.getBean(MeterRegistry)
        String scrapeThread = null
        Gauge.builder('test.scrape.thread', { ->
            scrapeThread = Thread.currentThread().toString()
            1d
        }).register(registry)

        when:
        client.toBlocking().retrieve('/prometheus')

        then:
        scrapeThread != null
        !scrapeThread.toLowerCase(Locale.ROOT).contains('eventloop')
    }

    void "test large prometheus scrape with a thread per task blocking executor"() {
        given: 'a scrape larger than the 64KB pipe buffer the endpoint used to stream through'
        def server = ApplicationContext.run(EmbeddedServer, [
                'endpoints.prometheus.sensitive'                  : false,
                'micronaut.metrics.export.prometheus.descriptions': false,
                'micronaut.executors.blocking.type'               : 'thread_per_task',
                'micronaut.executors.blocking.virtual'            : true
        ])
        def httpClient = server.applicationContext.createBean(HttpClient, server.URL)
        def registry = server.applicationContext.getBean(MeterRegistry)
        int meterCount = 2000
        meterCount.times { i ->
            Counter.builder("test.large.scrape.meter.with.a.long.name.$i")
                    .tag('index', String.valueOf(i))
                    .register(registry)
                    .increment()
        }

        when:
        List<String> bodies = (1..50).collect { httpClient.toBlocking().retrieve('/prometheus') }

        then:
        bodies.every { body ->
            body.getBytes(StandardCharsets.UTF_8).length > 64 * 1024 &&
                    body.readLines().count { it.startsWith('test_large_scrape_meter_with_a_long_name_') } == meterCount &&
                    body.contains("test_large_scrape_meter_with_a_long_name_${meterCount - 1}_total{index=\"${meterCount - 1}\"} 1.0")
        }

        cleanup:
        httpClient?.close()
        server?.close()
    }

    void "test large prometheus scrape read by short lived threads with a slow consumer"() {
        given: 'a scrape larger than the scrape buffer, read in chunks by threads that terminate between reads'
        def registry = new PrometheusMeterRegistry(io.micrometer.prometheusmetrics.PrometheusConfig.DEFAULT)
        2000.times { i ->
            Counter.builder("test.large.scrape.meter.with.a.long.name.$i").register(registry).increment()
        }
        def endpoint = new PrometheusEndpoint(registry)
        def expected = registry.scrape()
        def readers = Executors.newVirtualThreadPerTaskExecutor()

        when:
        def inputStream = endpoint.scrapeStream()
        def output = new ByteArrayOutputStream()
        byte[] chunk = new byte[8192]
        int read = readOnNewThread(readers, inputStream, chunk)
        // a stalled consumer: the reading thread is gone while the scrape is still being produced
        Thread.sleep(1500)
        while (read != -1) {
            output.write(chunk, 0, read)
            read = readOnNewThread(readers, inputStream, chunk)
        }

        then:
        expected.getBytes(StandardCharsets.UTF_8).length > PrometheusEndpoint.SCRAPE_BUFFER_SIZE
        output.toString(StandardCharsets.UTF_8) == expected

        cleanup:
        // also when a read timed out: closing the stream ends it, and its thread is interrupted
        inputStream?.close()
        readers.shutdownNow()
        readers.close()
        registry.close()
    }

    void "test a stalled reader bounds how far the scrape advances"() {
        given: 'a scrape of 1 MiB written in 1 KiB chunks'
        def registry = Mock(PrometheusMeterRegistry)
        def written = new AtomicLong()
        def scrapeSize = 1024 * 1024
        registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            byte[] bytes = new byte[1024]
            Arrays.fill(bytes, (byte) 'a')
            (scrapeSize / bytes.length).times {
                outputStream.write(bytes)
                written.addAndGet(bytes.length)
            }
        }
        def endpoint = new PrometheusEndpoint(registry)
        def readers = Executors.newVirtualThreadPerTaskExecutor()

        when: 'nothing reads the response'
        def inputStream = endpoint.scrapeStream()

        then: 'the scrape stops once the buffer is full'
        conditions.eventually {
            assert written.get() == PrometheusEndpoint.SCRAPE_BUFFER_SIZE
        }

        when:
        Thread.sleep(200)

        then:
        written.get() == PrometheusEndpoint.SCRAPE_BUFFER_SIZE
        inputStream.available() == PrometheusEndpoint.SCRAPE_BUFFER_SIZE

        when: 'successive threads read the rest'
        byte[] chunk = new byte[16 * 1024]
        long total = 0
        int read = readOnNewThread(readers, inputStream, chunk)
        while (read != -1) {
            total += read
            read = readOnNewThread(readers, inputStream, chunk)
        }

        then:
        total == scrapeSize
        written.get() == scrapeSize

        cleanup:
        inputStream?.close()
        readers.shutdownNow()
        readers.close()
    }

    void "test closing the scrape stream early stops the scrape"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def scrapeFailure = new CompletableFuture<Throwable>()
        registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            try {
                while (true) {
                    outputStream.write(new byte[1024])
                }
            } catch (IOException e) {
                scrapeFailure.complete(e)
                throw e
            }
        }
        def endpoint = new PrometheusEndpoint(registry)

        when:
        def inputStream = endpoint.scrapeStream()
        inputStream.read(new byte[1024])
        inputStream.close()

        then:
        scrapeFailure.get(10, TimeUnit.SECONDS) instanceof IOException

        when:
        inputStream.read()

        then:
        thrown(IOException)
    }

    void "test closing the scrape stream interrupts a scrape that has not written yet"() {
        given: 'a scrape blocked before its first write, for example in a gauge'
        def registry = Mock(PrometheusMeterRegistry)
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            started.countDown()
            try {
                Thread.sleep(30_000)
            } catch (InterruptedException ignored) {
                interrupted.countDown()
                Thread.currentThread().interrupt()
            }
        }
        def executor = Executors.newSingleThreadExecutor()
        def endpoint = new PrometheusEndpoint(registry, executor)

        when:
        def inputStream = endpoint.scrapeStream()
        assert started.await(10, TimeUnit.SECONDS)
        inputStream.close()

        then:
        interrupted.await(10, TimeUnit.SECONDS)

        cleanup:
        executor.shutdownNow()
    }

    void "test a queued scrape does not start once its stream is closed"() {
        given: 'a scrape executor busy with another task'
        def registry = Mock(PrometheusMeterRegistry)
        def executor = Executors.newSingleThreadExecutor()
        def release = new CountDownLatch(1)
        def busy = new CountDownLatch(1)
        executor.execute {
            busy.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        assert busy.await(10, TimeUnit.SECONDS)
        def endpoint = new PrometheusEndpoint(registry, executor)
        def scraped = new AtomicBoolean()
        registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames -> scraped.set(true) }

        when: 'the client goes away while the scrape waits in the queue'
        endpoint.scrapeStream().close()
        release.countDown()
        // runs after the queued scrape would have
        executor.submit({ -> }).get(10, TimeUnit.SECONDS)

        then:
        !scraped.get()

        cleanup:
        executor.shutdownNow()
    }

    void "test a queued scrape uses the metric names given to it, not the later content of the caller's set"() {
        given: 'a scrape executor busy with another task'
        def registry = Mock(PrometheusMeterRegistry)
        def executor = Executors.newSingleThreadExecutor()
        def release = new CountDownLatch(1)
        def busy = new CountDownLatch(1)
        executor.execute {
            busy.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        assert busy.await(10, TimeUnit.SECONDS)
        def endpoint = new PrometheusEndpoint(registry, executor)
        Set<String> names = new HashSet<>(['test_counter'])
        Set<String> scrapedNames = null

        when: 'the caller reuses its set while the scrape waits in the queue'
        def body = endpoint.scrape((String) null, names).body()
        names.clear()
        names.add('other_counter')
        release.countDown()
        body.withCloseable { it.getText(StandardCharsets.UTF_8.name()) }

        then:
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, _) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            scrapedNames = new HashSet<>(includedNames)
        }
        scrapedNames == ['test_counter'] as Set

        cleanup:
        executor.shutdownNow()
    }

    void "test prometheus scrape streams output"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def endpoint = new PrometheusEndpoint(registry)

        when:
        String result
        endpoint.scrapeStream().withCloseable { inputStream ->
            result = inputStream.getText(StandardCharsets.UTF_8.name())
        }

        then:
        result == 'jvm_memory_used 1.0\n'
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            outputStream.write('jvm_memory_used 1.0\n'.getBytes(StandardCharsets.UTF_8))
        }
        0 * registry.scrape()
    }

    void "test prometheus scrape retains direct string access"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def endpoint = new PrometheusEndpoint(registry)

        when:
        String result = endpoint.scrape()

        then:
        result == 'jvm_memory_used 1.0\n'
        1 * registry.scrape() >> 'jvm_memory_used 1.0\n'
        0 * registry.scrape(_ as OutputStream)
    }

    void "test prometheus scrape stream propagates io failure"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def endpoint = new PrometheusEndpoint(registry)
        def failure = new IOException('boom')

        when:
        endpoint.scrapeStream().withCloseable { it.readAllBytes() }

        then:
        def exception = thrown(IOException)
        exception.is(failure)
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            throw failure
        }
        0 * registry.scrape()
    }

    void "test prometheus scrape stream reports an error of the scrape as the cause, and its task fails with it"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def error = new AssertionError('collector')
        def taskFailure = new CompletableFuture<Throwable>()
        def executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>()) {
            @Override
            protected void afterExecute(Runnable task, Throwable thrown) {
                try {
                    ((Future<?>) task).get()
                    taskFailure.complete(null)
                } catch (ExecutionException e) {
                    taskFailure.complete(e.cause)
                }
            }
        }
        def endpoint = new PrometheusEndpoint(registry, executor)

        when:
        endpoint.scrapeStream().withCloseable { it.readAllBytes() }

        then:
        def exception = thrown(IOException)
        exception.cause.is(error)
        taskFailure.get(10, TimeUnit.SECONDS).is(error)
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            throw error
        }

        cleanup:
        executor.shutdownNow()
    }

    void "test prometheus scrape stream supports single byte reads"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def endpoint = new PrometheusEndpoint(registry)

        when:
        def bytes = []
        endpoint.scrapeStream().withCloseable { inputStream ->
            int nextByte
            while ((nextByte = inputStream.read()) != -1) {
                bytes << nextByte
            }
        }

        then:
        new String((byte[]) bytes, StandardCharsets.UTF_8) == 'abc'
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            outputStream.write('abc'.getBytes(StandardCharsets.UTF_8))
        }
        0 * registry.scrape()
    }

    void "test prometheus scrape is written on the scrape executor"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def executor = Executors.newSingleThreadExecutor({ Runnable r -> new Thread(r, 'test-scrape-executor') })
        def endpoint = new PrometheusEndpoint(registry, executor)
        String scrapeThread = null

        when:
        String result = endpoint.scrapeStream().getText(StandardCharsets.UTF_8.name())

        then:
        result == 'abc'
        scrapeThread == 'test-scrape-executor'
        1 * registry.scrape(_ as OutputStream, PrometheusEndpoint.TEXT_FORMAT, null) >> { OutputStream outputStream, String contentType, Set<String> includedNames ->
            scrapeThread = Thread.currentThread().name
            outputStream.write('abc'.getBytes(StandardCharsets.UTF_8))
        }

        cleanup:
        executor.shutdownNow()
    }

    void "test prometheus scrape stream is closed when the scrape executor rejects it"() {
        given:
        def registry = Mock(PrometheusMeterRegistry)
        def executor = Executors.newSingleThreadExecutor()
        executor.shutdown()
        def endpoint = new PrometheusEndpoint(registry, executor)

        when:
        endpoint.scrapeStream()

        then:
        thrown(RejectedExecutionException)
        0 * registry._
    }

    private static int readOnNewThread(ExecutorService readers, InputStream inputStream, byte[] chunk) {
        // each read runs on a new thread that terminates afterwards; a failed or stalled read fails the spec
        readers.submit({ inputStream.read(chunk) } as Callable<Integer>).get(10, TimeUnit.SECONDS)
    }

    @PendingFeature
    void "test prometheus scrape no descriptions"() {
        given:
        def result = client.toBlocking().retrieve('/prometheus')

        expect:
        result.contains('jvm_memory_used')
        !result.contains('# TYPE')
    }
}
