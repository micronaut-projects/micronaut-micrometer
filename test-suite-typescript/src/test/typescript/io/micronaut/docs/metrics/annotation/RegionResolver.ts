// tag::imports[]
import { ValueResolver } from "java:io.micrometer.common.annotation";
import { Singleton } from "java:jakarta.inject";
import { Order } from "./Order";
// end::imports[]

// tag::class[]
@Singleton
export class RegionResolver implements ValueResolver {

    resolve(parameter: any): string {
        return (parameter as Order).region;
    }
}
// end::class[]
