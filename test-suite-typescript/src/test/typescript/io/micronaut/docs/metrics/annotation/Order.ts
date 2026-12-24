import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Order {
    constructor(readonly region: string) {
    }
}
