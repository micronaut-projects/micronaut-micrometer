// tag::imports[]
import { ValueResolver } from "java:io.micrometer.common.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { Order } from "./Order";

// tag::class[]
@Singleton
export class RegionResolver implements ValueResolver {

    resolve(parameter: any): string {
        return (parameter as Order).region;
    }
}
// end::class[]
