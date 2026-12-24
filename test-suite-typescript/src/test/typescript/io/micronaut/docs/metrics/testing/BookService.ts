import { Timed } from "java:io.micrometer.core.annotation";
import { Observed } from "java:io.micrometer.observation.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class BookService {

    @Timed("books.find")
    @Observed({ name: "books.lookup" })
    find(title: string): string {
        return title;
    }
}
