import { Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
import { OutOfStockException } from "./OutOfStockException";

@Requires({ property: "spec.name", value: "OutOfStockExceptionTest" })
@Controller("/stock")
export class StockController {

    @Get("/{name}")
    stock(name: string): int {
        throw new OutOfStockException();
    }
}
