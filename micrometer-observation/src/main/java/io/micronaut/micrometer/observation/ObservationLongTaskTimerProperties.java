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
package io.micronaut.micrometer.observation;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.util.StringUtils;

/**
 * {@link ConfigurationProperties @ConfigurationProperties} of the long task timers of the
 * observations recorded as meters.
 *
 * @param enabled Whether the observations recorded as meters also start a {@code <name>.active}
 *                long task timer, {@code true} by default
 * @since 6.2.0
 */
@ConfigurationProperties(ObservationLongTaskTimerProperties.PREFIX)
record ObservationLongTaskTimerProperties(@Bindable(defaultValue = StringUtils.TRUE) boolean enabled) {

    static final String PREFIX = ObservationProperties.PREFIX + ".long-task-timer";
}
