/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.configuration.metrics.micrometer.intercept;

import io.micrometer.common.annotation.NoOpValueResolver;
import io.micrometer.common.annotation.ValueExpressionResolver;
import io.micrometer.common.annotation.ValueResolver;
import io.micrometer.core.aop.MeterTag;
import io.micrometer.core.aop.MeterTags;
import io.micrometer.core.instrument.Tag;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.expressions.EvaluatedExpression;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.annotation.EvaluatedAnnotationValue;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The {@link MeterTag} annotations of a method, resolved once per method.
 *
 * <p>A {@link MeterTag} on a parameter tags the meter with a value computed from the argument. A {@link MeterTag} on
 * the method tags it with a value computed from the result of the invocation. The value is computed, in order of
 * precedence, by the {@link MeterTag#resolver()}, by the {@link MeterTag#expression()} or with
 * {@link Object#toString()}; {@code null} becomes an empty string. An expression is either a Micronaut evaluated
 * expression ({@code #{...}}), compiled with the application and evaluated against the invocation (the arguments are
 * available by name, for example {@code #{ #order.id }}), or any other expression, which is resolved against the
 * argument or result by the {@link ValueExpressionResolver} bean.</p>
 *
 * <p>A resolver is the bean of its type or, when it is not a bean, an instance created from its generated
 * {@link BeanIntrospection} (the class is annotated with {@code @Introspected}). Resolvers are never instantiated by
 * reflection, so they resolve in the same way in a native image.</p>
 *
 * <p>The tags of the result have an empty value when the result is not available: when the invocation fails, and
 * for publishers that can emit several values. A tag whose value cannot be computed, because its resolver cannot be
 * created or its resolver or expression throws, has an empty value and does not affect the other tags.</p>
 *
 * <p>The key of a tag is {@link MeterTag#value()} or {@link MeterTag#key()}. Without a key, a tag on a parameter uses
 * the name of the parameter.</p>
 */
final class MeterTagPlan {

    private static final Logger LOG = LoggerFactory.getLogger(MeterTagPlan.class);
    private static final String MEMBER_KEY = "key";
    private static final String MEMBER_EXPRESSION = "expression";
    private static final String MEMBER_RESOLVER = "resolver";
    private static final int RESULT = -1;

    private final TagSource[] parameterTags;
    private final TagSource[] resultTags;

    private MeterTagPlan(TagSource[] parameterTags, TagSource[] resultTags) {
        this.parameterTags = parameterTags;
        this.resultTags = resultTags;
    }

    /**
     * Resolves the {@link MeterTag} annotations of a method.
     *
     * @param context The invocation context
     * @param beanContext The bean context used to look up the resolvers, or {@code null}
     * @return The plan, or {@code null} if the method has no {@link MeterTag} annotations
     */
    static @Nullable MeterTagPlan of(MethodInvocationContext<Object, Object> context, @Nullable BeanContext beanContext) {
        List<TagSource> parameterTags = new ArrayList<>();
        Set<String> parameterKeys = new HashSet<>();
        Argument<?>[] arguments = context.getArguments();
        for (int i = 0; i < arguments.length; i++) {
            addSources(parameterTags, parameterKeys, arguments[i].getAnnotationMetadata(), i, arguments[i].getName(), beanContext);
        }
        List<TagSource> resultTags = new ArrayList<>();
        // the keys are shared, so that a parameter tag wins over a result tag with the same key
        addSources(resultTags, parameterKeys, context.getExecutableMethod().getAnnotationMetadata(), RESULT, "", beanContext);
        if (parameterTags.isEmpty() && resultTags.isEmpty()) {
            return null;
        }
        return new MeterTagPlan(parameterTags.toArray(new TagSource[0]), resultTags.toArray(new TagSource[0]));
    }

    private static void addSources(List<TagSource> sources,
                                   Set<String> keys,
                                   AnnotationMetadata metadata,
                                   int argumentIndex,
                                   String defaultKey,
                                   @Nullable BeanContext beanContext) {
        if (!metadata.hasAnnotation(MeterTag.class) && !metadata.hasAnnotation(MeterTags.class)) {
            return;
        }
        for (AnnotationValue<MeterTag> meterTag : metadata.getAnnotationValuesByType(MeterTag.class)) {
            TagSource source = TagSource.of(meterTag, argumentIndex, defaultKey, beanContext);
            // the first tag with a key wins, as in Micrometer's MeterTagAnnotationHandler
            if (keys.add(source.key)) {
                sources.add(source);
            }
        }
    }

    /**
     * @param context The invocation context
     * @return The tags computed from the arguments
     */
    List<Tag> parameterTags(MethodInvocationContext<Object, Object> context) {
        List<Tag> tags = new ArrayList<>(parameterTags.length);
        addTags(tags, parameterTags, context, null);
        return tags;
    }

    /**
     * @param context The invocation context
     * @param result The result of the invocation, or {@code null}
     * @param resultAvailable Whether the invocation produced a result: {@code false} when it failed, or for a
     * publisher that can emit several values, in which case the result tags have an empty value
     * @return The tags computed from the arguments and the result
     */
    List<Tag> tags(MethodInvocationContext<Object, Object> context, @Nullable Object result, boolean resultAvailable) {
        List<Tag> tags = new ArrayList<>(parameterTags.length + resultTags.length);
        addTags(tags, parameterTags, context, null);
        if (resultAvailable) {
            addTags(tags, resultTags, context, result);
        } else {
            // neither the resolver nor the expression is invoked, an expression could compute a value from the arguments
            for (TagSource source : resultTags) {
                tags.add(Tag.of(source.key, ""));
            }
        }
        return tags;
    }

    private static void addTags(List<Tag> tags,
                                TagSource[] sources,
                                MethodInvocationContext<Object, Object> context,
                                @Nullable Object result) {
        if (sources.length == 0) {
            return;
        }
        Object[] parameterValues = context.getParameterValues();
        for (TagSource source : sources) {
            Object value = source.argumentIndex == RESULT ? result : parameterValues[source.argumentIndex];
            tags.add(Tag.of(source.key, resolve(source, value, context, parameterValues)));
        }
    }

    private static String resolve(TagSource source,
                                  @Nullable Object value,
                                  MethodInvocationContext<Object, Object> context,
                                  Object[] parameterValues) {
        try {
            return source.resolve(value, context, parameterValues);
        } catch (RuntimeException e) {
            // the other tags and the measurement are kept
            LOG.error("Error resolving the value of @MeterTag(\"{}\") of method {}, the tag value is empty",
                source.key, context.getExecutableMethod(), e);
            return "";
        }
    }

    /**
     * How the value of one tag is computed.
     */
    private static final class TagSource {
        private final int argumentIndex;
        private final String key;
        private final @Nullable ValueResolver resolver;
        private final @Nullable String expression;
        private final @Nullable ValueExpressionResolver expressionResolver;
        private final @Nullable EvaluatedAnnotationValue<MeterTag> evaluatedExpression;
        private final boolean unresolvable;

        private TagSource(int argumentIndex,
                          String key,
                          @Nullable ValueResolver resolver,
                          @Nullable String expression,
                          @Nullable ValueExpressionResolver expressionResolver,
                          @Nullable EvaluatedAnnotationValue<MeterTag> evaluatedExpression,
                          boolean unresolvable) {
            this.argumentIndex = argumentIndex;
            this.key = key;
            this.resolver = resolver;
            this.expression = expression;
            this.expressionResolver = expressionResolver;
            this.evaluatedExpression = evaluatedExpression;
            this.unresolvable = unresolvable;
        }

        static TagSource of(AnnotationValue<MeterTag> meterTag,
                            int argumentIndex,
                            String defaultKey,
                            @Nullable BeanContext beanContext) {
            // without a key, a parameter tag uses the name of the parameter
            String key = meterTag.stringValue().filter(StringUtils::isNotEmpty)
                .or(() -> meterTag.stringValue(MEMBER_KEY).filter(StringUtils::isNotEmpty))
                .orElse(defaultKey);
            Class<?> resolverType = meterTag.classValue(MEMBER_RESOLVER).orElse(NoOpValueResolver.class);
            if (resolverType != NoOpValueResolver.class) {
                ValueResolver resolver = resolver(resolverType, beanContext);
                return new TagSource(argumentIndex, key, resolver, null, null, null, resolver == null);
            }
            if (meterTag.getValues().get(MEMBER_EXPRESSION) instanceof EvaluatedExpression) {
                if (meterTag instanceof EvaluatedAnnotationValue<MeterTag> evaluated) {
                    return new TagSource(argumentIndex, key, null, null, null, evaluated, false);
                }
                LOG.error("The expression of @MeterTag(\"{}\") cannot be evaluated, the tag value is empty", key);
                return new TagSource(argumentIndex, key, null, null, null, null, true);
            }
            String expression = meterTag.stringValue(MEMBER_EXPRESSION).filter(StringUtils::isNotEmpty).orElse(null);
            if (expression != null) {
                ValueExpressionResolver expressionResolver;
                try {
                    expressionResolver = beanContext != null
                        ? beanContext.findBean(ValueExpressionResolver.class).orElse(null)
                        : null;
                } catch (RuntimeException e) {
                    // the other tags and the measurement are kept, and the plan is cached so that it is not retried
                    LOG.error("Error creating the {} bean of @MeterTag(\"{}\"), the tag value is empty",
                        ValueExpressionResolver.class.getSimpleName(), key, e);
                    return new TagSource(argumentIndex, key, null, null, null, null, true);
                }
                if (expressionResolver == null) {
                    LOG.error("@MeterTag(\"{}\") declares the expression '{}' but there is no {} bean, the tag value is empty. Use a #{{...}} expression or register a {} bean.",
                        key, expression, ValueExpressionResolver.class.getSimpleName(), ValueExpressionResolver.class.getName());
                }
                return new TagSource(argumentIndex, key, null, expression, expressionResolver, null, false);
            }
            return new TagSource(argumentIndex, key, null, null, null, null, false);
        }

        private static @Nullable ValueResolver resolver(Class<?> resolverType, @Nullable BeanContext beanContext) {
            Object resolver;
            try {
                resolver = beanContext != null ? beanContext.findBean(resolverType).orElse(null) : null;
                if (resolver == null) {
                    // never by reflection, which a native image does not support without metadata
                    resolver = BeanIntrospector.SHARED.findIntrospection(resolverType)
                        .filter(introspection -> introspection.getConstructorArguments().length == 0)
                        .map(BeanIntrospection::instantiate)
                        .orElse(null);
                }
            } catch (RuntimeException e) {
                // the other tags and the measurement are kept, and the plan is cached so that it is not retried
                LOG.error("Error creating the @MeterTag resolver {}, the tag value is empty", resolverType.getName(), e);
                return null;
            }
            if (resolver instanceof ValueResolver valueResolver) {
                return valueResolver;
            }
            LOG.error("The @MeterTag resolver {} is neither a bean nor an @Introspected class, the tag value is empty. Declare it as a bean or annotate it with @Introspected.",
                resolverType.getName());
            return null;
        }

        String resolve(@Nullable Object value, MethodInvocationContext<Object, Object> context, Object[] parameterValues) {
            String resolved;
            if (resolver != null) {
                resolved = resolver.resolve(value);
            } else if (evaluatedExpression != null) {
                resolved = evaluatedExpression.withArguments(context.getTarget(), parameterValues)
                    .stringValue(MEMBER_EXPRESSION)
                    .orElse(null);
            } else if (expression != null) {
                resolved = expressionResolver != null ? expressionResolver.resolve(expression, value) : null;
            } else if (unresolvable) {
                resolved = null;
            } else {
                resolved = value != null ? value.toString() : null;
            }
            return resolved == null ? "" : resolved;
        }
    }
}
