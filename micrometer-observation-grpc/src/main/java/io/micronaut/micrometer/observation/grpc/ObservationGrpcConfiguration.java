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

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.Toggleable;

/**
 * Configuration of the gRPC observation interceptors. Declares the
 * {@value ObservationGrpcInterceptorFactory#SERVER_ENABLED} and
 * {@value ObservationGrpcInterceptorFactory#CLIENT_ENABLED} properties, so that they appear in the
 * generated configuration metadata. Whether each interceptor is created is decided by
 * {@link ObservationGrpcServerCondition} and {@link ObservationGrpcClientCondition}, which read
 * the same properties.
 *
 * @author Graeme Rocher
 * @since 6.2.0
 */
@ConfigurationProperties(ObservationGrpcInterceptorFactory.PREFIX)
public class ObservationGrpcConfiguration {

    /**
     * Configuration of the gRPC server observation interceptor.
     *
     * @param enabled Whether gRPC server calls are observed. Default value ({@code true}).
     */
    @ConfigurationProperties("server")
    public record ServerConfiguration(@Bindable(defaultValue = StringUtils.TRUE) boolean enabled) implements Toggleable {

        @Override
        public boolean isEnabled() {
            return enabled;
        }
    }

    /**
     * Configuration of the gRPC client observation interceptor.
     *
     * @param enabled Whether gRPC client calls are observed. Default value ({@code true}).
     */
    @ConfigurationProperties("client")
    public record ClientConfiguration(@Bindable(defaultValue = StringUtils.TRUE) boolean enabled) implements Toggleable {

        @Override
        public boolean isEnabled() {
            return enabled;
        }
    }
}
