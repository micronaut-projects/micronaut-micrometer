// tag::imports[]
import { Tag } from "java:io.micrometer.core.instrument";
import { MethodInvocationContext } from "java:io.micronaut.aop";
import { AbstractMethodTagger } from "java:io.micronaut.configuration.metrics.aggregator";
import { Singleton } from "java:jakarta.inject";
import { List } from "java:java.util";
// end::imports[]

// tag::class[]
@Singleton
export class MethodNameTagger extends AbstractMethodTagger {

    protected override buildTags(context: MethodInvocationContext<any, any>): List<Tag> {
        return List.of(Tag.of("method", context.getMethodName()));
    }
}
// end::class[]
