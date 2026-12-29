package io.micronaut.docs.metrics.annotation

// tag::imports[]
import io.micrometer.core.instrument.Tag
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.configuration.metrics.aggregator.AbstractMethodTagger
import jakarta.inject.Singleton
// end::imports[]

// tag::class[]
@Singleton
class MethodNameTagger extends AbstractMethodTagger:

  override def buildTags(context: MethodInvocationContext[Object, Object]): java.util.List[Tag] =
    java.util.List.of(Tag.of("method", context.getMethodName))
// end::class[]
