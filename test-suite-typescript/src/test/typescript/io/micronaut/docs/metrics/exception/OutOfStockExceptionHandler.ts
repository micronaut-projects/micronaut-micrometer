import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { ExceptionHandler } from "java:io.micronaut.http.server.exceptions";
import { Singleton } from "java:jakarta.inject";
import { OutOfStockException } from "./OutOfStockException";

@Requires({ property: "spec.name", value: "OutOfStockExceptionTest" })
@Singleton
export class OutOfStockExceptionHandler implements ExceptionHandler<OutOfStockException, HttpResponse<any>> {

    handle(request: HttpRequest<any>, exception: OutOfStockException): HttpResponse<any> {
        return exception.getResponse();
    }
}
