import { Counted, Timed } from "java:io.micrometer.core.annotation";
import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { TimeUnit } from "java:java.util.concurrent";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

const PAUSE = 50;

@Singleton
export class SlowService {

    @Timed("slow.time")
    @Counted("slow.count")
    async work(): Promise<string> {
        await new Promise(resolve => setTimeout(resolve, PAUSE));
        return "done";
    }

    @Timed("slow.stream")
    async *stream(): AsyncIterable<int> {
        yield 1;
        await new Promise(resolve => setTimeout(resolve, PAUSE));
        yield 2;
    }

    @Counted("refused.count")
    async refuse(): Promise<string> {
        await new Promise(resolve => setTimeout(resolve, 1));
        throw new Error("Refused");
    }
}

@MicronautTest
export class AsyncMetricsTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private slowService!: SlowService;

    @Test
    async anAsyncMethodIsMeasuredUntilItsPromiseSettles(): Promise<void> {
        const result = this.slowService.work();
        Assertions.assertNull(this.meterRegistry.find("slow.time").timer());

        Assertions.assertEquals("done", await result);

        const timer = this.meterRegistry.get("slow.time").timer();
        Assertions.assertEquals(1, timer.count());
        // a timer of the event loop may fire up to a few milliseconds early
        Assertions.assertTrue(timer.totalTime(TimeUnit.MILLISECONDS) >= PAUSE - 10);
        Assertions.assertEquals(1, this.meterRegistry.get("slow.count").tags("result", "success").counter().count());
    }

    @Test
    async aGeneratorIsMeasuredUntilItsLastItem(): Promise<void> {
        const items: int[] = [];
        for await (const item of this.slowService.stream()) {
            items.push(item);
        }

        Assertions.assertEquals("1,2", items.join());
        const timer = this.meterRegistry.get("slow.stream").timer();
        Assertions.assertEquals(1, timer.count());
        Assertions.assertTrue(timer.totalTime(TimeUnit.MILLISECONDS) >= PAUSE - 10);
    }

    @Test
    async aRejectedPromiseIsCountedAsAFailure(): Promise<void> {
        let message: string | null = null;
        try {
            await this.slowService.refuse();
        } catch (e) {
            message = (e as Error).message;
        }
        Assertions.assertEquals("Refused", message);

        Assertions.assertEquals(1, this.meterRegistry.get("refused.count").tags("result", "failure").counter().count());
    }
}
