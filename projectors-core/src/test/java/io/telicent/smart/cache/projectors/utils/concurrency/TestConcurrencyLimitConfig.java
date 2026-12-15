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

import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Duration;

public class TestConcurrencyLimitConfig extends AbstractConcurrencyLimitTests {

    @Test
    public void givenLimitName_whenCalculatingOverrideKey_thenEnvironmentVariableStyle() {
        // Given, When and Then
        Assert.assertEquals(
                ConcurrencyLimitConfig.overrideKey("query", ConcurrencyLimitConfig.CONCURRENCY_LIMIT_MAX_SUFFIX),
                "CONCURRENCY_LIMIT_OVERRIDE_QUERY_MAX");
        Assert.assertEquals(ConcurrencyLimitConfig.overrideKey("my.other.limit",
                                                               ConcurrencyLimitConfig.CONCURRENCY_LIMIT_TIMEOUT_SUFFIX),
                            "CONCURRENCY_LIMIT_OVERRIDE_MY_OTHER_LIMIT_TIMEOUT");
    }

    @Test
    public void givenNoOverrides_whenResolving_thenDeclaredValuesUsed() {
        // Given
        ConcurrencyLimitSpec spec = ConcurrencyLimitSpec.builder().name(NAME).maxConcurrency(7).waitTime(50).build();

        // When and Then
        Assert.assertEquals(ConcurrencyLimitConfig.maxConcurrency(spec), 7);
        Assert.assertEquals(ConcurrencyLimitConfig.waitTime(spec), Duration.ofMillis(50));
    }

    @Test
    public void givenNoWaitTime_whenResolving_thenZero() {
        // Given, When and Then
        Assert.assertEquals(ConcurrencyLimitConfig.waitTime(LIMIT), Duration.ZERO);
    }

    @Test
    public void givenOverrides_whenResolving_thenOverridesUsed() {
        // Given
        configureOverrides(10, Duration.ofMillis(500));

        // When and Then
        Assert.assertEquals(ConcurrencyLimitConfig.maxConcurrency(LIMIT), 10);
        Assert.assertEquals(ConcurrencyLimitConfig.waitTime(LIMIT), Duration.ofMillis(500));
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*maxConcurrency MUST be greater than zero")
    public void givenZeroMaxOverride_whenResolving_thenError() {
        // Given
        configureOverrides(0, null);

        // When and Then
        ConcurrencyLimitConfig.maxConcurrency(LIMIT);
    }

    @Test
    public void givenNegativeWaitOverride_whenResolving_thenZero() {
        // Given
        configureOverrides(null, Duration.ofMillis(-100));

        // When and Then
        Assert.assertEquals(ConcurrencyLimitConfig.waitTime(LIMIT), Duration.ZERO);
    }
}
