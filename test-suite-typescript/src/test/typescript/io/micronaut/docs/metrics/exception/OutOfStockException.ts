// tag::imports[]
import { HttpResponse, HttpResponseProvider } from "java:io.micronaut.http";
// end::imports[]

// tag::class[]
export class OutOfStockException extends Error implements HttpResponseProvider {

    getResponse(): HttpResponse<any> {
        return HttpResponse.ok(0);
    }
}
// end::class[]
