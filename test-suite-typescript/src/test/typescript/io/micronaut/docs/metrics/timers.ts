import { MeterRegistry } from "java:io.micrometer.core.instrument";
import type { long } from "micronaut";

/**
 * The number of requests that the server timer with these tags has counted. The timer is recorded once the response was
 * written, and is visible before its first sample, so this waits up to five seconds for one.
 */
export async function awaitServerCount(meterRegistry: MeterRegistry, ...tags: string[]): Promise<long> {
    const deadline = Date.now() + 5_000;
    while (Date.now() < deadline) {
        const count = meterRegistry.find("http.server.requests").tags(...tags).timer()?.count() ?? 0;
        if (count > 0) {
            return count;
        }
        await new Promise(resolve => setTimeout(resolve, 10));
    }
    return 0;
}
