/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.telicent.smart.cache.projectors.utils.concurrency;

import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.configuration.sources.ConfigurationSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Duration;

/**
 * Provides static constants and helper methods related to configuring concurrency limits
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class ConcurrencyLimitConfig {

    /**
     * Configuration key that when explicitly set to {@code true} disables concurrency limit enforcement
     */
    public static final String DISABLE_CONCURRENCY_LIMITS = "DISABLE_CONCURRENCY_LIMITS";
    /**
     * Configuration key prefix used with {@link #overrideKey(String, String)} to allow overriding the application
     * defined {@link ConcurrencyLimitSpec} configurations.
     */
    public static final String CONCURRENCY_LIMIT_OVERRIDE_PREFIX = "CONCURRENCY_LIMIT_OVERRIDE";
    /**
     * Configuration key suffix used with {@link #overrideKey(String, String)} to allow overriding the
     * {@link ConcurrencyLimitSpec#getMaxConcurrency()} configuration for a limit
     */
    public static final String CONCURRENCY_LIMIT_MAX_SUFFIX = "MAX";
    /**
     * Configuration key suffix used with {@link #overrideKey(String, String)} to allow overriding the
     * {@link ConcurrencyLimitSpec#getWaitTime()} configuration for a limit
     */
    public static final String CONCURRENCY_LIMIT_TIMEOUT_SUFFIX = "TIMEOUT";

    /**
     * Gets the max concurrency for a limit, applying any runtime override
     *
     * @param limit Limit specification
     * @return Max concurrency
     * @throws IllegalArgumentException Thrown if the resolved value is not greater than zero
     */
    public static int maxConcurrency(ConcurrencyLimitSpec limit) {
        int max = Configurator.get(overrideKey(limit.getName(), CONCURRENCY_LIMIT_MAX_SUFFIX), Integer::parseInt,
                                   limit.getMaxConcurrency());
        if (max <= 0) {
            throw new IllegalArgumentException("Concurrency limit maxConcurrency MUST be greater than zero");
        }
        return max;
    }

    /**
     * Gets the wait time for a limit, applying any runtime override
     *
     * @param limit Limit specification
     * @return Wait time, {@link Duration#ZERO} if requests should not wait
     */
    public static Duration waitTime(ConcurrencyLimitSpec limit) {
        long waitTime = Configurator.get(overrideKey(limit.getName(), CONCURRENCY_LIMIT_TIMEOUT_SUFFIX),
                                         Long::parseLong, limit.getWaitTime());
        if (waitTime <= 0) {
            return Duration.ZERO;
        }
        return Duration.ofMillis(waitTime);
    }

    /**
     * Creates an override configuration key for one aspect of the given concurrency limit
     * <p>
     * This will be of the form {@value #CONCURRENCY_LIMIT_OVERRIDE_PREFIX}{@code _<NAME>_<SUFFIX>} where
     * {@code <NAME>} is the limit name transformed via {@link ConfigurationSource#asEnvironmentVariableKey(String)},
     * e.g. a limit named {@code query} generates {@code CONCURRENCY_LIMIT_OVERRIDE_QUERY_<SUFFIX>}
     * </p>
     *
     * @param limitName Concurrency limit name
     * @param suffix    Variable suffix
     * @return Override configuration key
     */
    public static String overrideKey(String limitName, String suffix) {
        return String.format("%s_%s_%s", CONCURRENCY_LIMIT_OVERRIDE_PREFIX,
                             ConfigurationSource.asEnvironmentVariableKey(limitName), suffix);
    }
}
