import { MeterRegistry } from "java:io.micrometer.core.instrument";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Order } from "./Order";
import { OrderService } from "./OrderService";

@MicronautTest
export class OrderServiceTest {

    @Inject
    private meterRegistry!: MeterRegistry;

    @Inject
    private orderService!: OrderService;

    @Test
    theMeterTagsAreAddedToTheTimer(): void {
        Assertions.assertEquals("shipped", this.orderService.lookup("acme", new Order("eu")));

        const timer = this.meterRegistry.get("orders.lookup")
            .tags("status", "shipped", "label", "tenant-acme", "tenant", "acme", "region", "eu")
            .timer();
        Assertions.assertEquals(1, timer.count());
    }
}
