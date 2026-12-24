// tag::imports[]
import { Timed } from "java:io.micrometer.core.annotation";
import { MeterTag } from "java:io.micrometer.core.aop";
import { Singleton } from "java:jakarta.inject";
import { Order } from "./Order";
import { RegionResolver } from "./RegionResolver";
// end::imports[]

// tag::class[]
@Singleton
export class OrderService {

    @Timed("orders.lookup")
    @MeterTag("status") // <1>
    @MeterTag({ key: "label", expression: "#{ 'tenant-' + #tenant }" }) // <2>
    lookup(@MeterTag("tenant") tenant: string, // <3>
           @MeterTag({ key: "region", resolver: RegionResolver }) order: Order): string { // <4>
        return "shipped";
    }
}
// end::class[]
