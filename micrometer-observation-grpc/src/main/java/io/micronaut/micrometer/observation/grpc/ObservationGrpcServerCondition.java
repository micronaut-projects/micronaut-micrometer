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
package io.micronaut.micrometer.observation.grpc;

import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.core.annotation.Internal;

/**
 * Matches unless {@value ObservationGrpcInterceptorFactory#SERVER_ENABLED} is {@code false}. The
 * property is read as a {@link Boolean}, like the condition that brings back the metric collecting
 * server interceptor of {@code micronaut-micrometer-core} when it is disabled, so that exactly one
 * of the two interceptors exists for any value, such as {@code FALSE}.
 *
 * @author Graeme Rocher
 * @since 6.2.0
 */
@Internal
public final class ObservationGrpcServerCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context) {
        return context.getProperty(ObservationGrpcInterceptorFactory.SERVER_ENABLED, Boolean.class).orElse(true);
    }
}
