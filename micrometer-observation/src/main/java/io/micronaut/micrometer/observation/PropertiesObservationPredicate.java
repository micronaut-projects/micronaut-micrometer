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

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Enables or disables observations by name prefix, see {@code micrometer.observations.enable}.
 * The prefixes are matched on the segments of the observation name, separated by dots: for the
 * observation {@code http.server.requests}, the prefixes {@code http.server.requests},
 * {@code http.server} and {@code http} match, and the longest one wins; {@code all} matches every
 * observation. An observation without a matching prefix is enabled. The configured prefixes are
 * evaluated on each call, nothing is retained by observation name, so the memory used does not
 * grow with the number of distinct observation names.
 *
 * @since 6.2.0
 */
@Internal
final class PropertiesObservationPredicate implements ObservationPredicate {

    private static final String ALL = "all";

    private final String[] prefixes;
    private final boolean[] prefixEnabled;
    private final boolean allEnabled;

    /**
     * @param enabled Whether the observations are enabled, by name prefix
     */
    PropertiesObservationPredicate(Map<String, Boolean> enabled) {
        Boolean all = enabled.get(ALL);
        this.allEnabled = all == null || all;
        List<Map.Entry<String, Boolean>> entries = enabled.entrySet().stream()
            .filter(entry -> !ALL.equals(entry.getKey()) && entry.getValue() != null)
            // the longest prefix first: the first match wins
            .sorted(Comparator.comparingInt((Map.Entry<String, Boolean> entry) -> entry.getKey().length()).reversed())
            .toList();
        this.prefixes = new String[entries.size()];
        this.prefixEnabled = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            prefixes[i] = entries.get(i).getKey();
            prefixEnabled[i] = entries.get(i).getValue();
        }
    }

    @Override
    public boolean test(@Nullable String name, Observation.Context context) {
        if (name != null) {
            for (int i = 0; i < prefixes.length; i++) {
                if (matches(name, prefixes[i])) {
                    return prefixEnabled[i];
                }
            }
        }
        return allEnabled;
    }

    /**
     * @param name   The observation name
     * @param prefix The configured prefix
     * @return Whether the prefix is the name or a run of its leading dot-separated segments
     */
    private static boolean matches(String name, String prefix) {
        return name.startsWith(prefix)
            && (name.length() == prefix.length() || name.charAt(prefix.length()) == '.');
    }
}
