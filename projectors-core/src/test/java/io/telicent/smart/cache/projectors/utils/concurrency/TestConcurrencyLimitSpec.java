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
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class TestConcurrencyLimitSpec {

    @DataProvider(name = "blankNames")
    public Object[][] blankNames() {
        return new Object[][] { { null }, { "" }, { "   " } };
    }

    @Test(dataProvider = "blankNames", expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Limit name.*")
    public void givenBlankName_whenBuildingSpec_thenError(String name) {
        // Given, When and Then
        ConcurrencyLimitSpec.builder().name(name).maxConcurrency(1).build();
    }

    @DataProvider(name = "badMax")
    public Object[][] badMax() {
        return new Object[][] { { 0 }, { -1 }, { Integer.MIN_VALUE } };
    }

    @Test(dataProvider = "badMax", expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Max concurrency.*")
    public void givenNonPositiveMaxConcurrency_whenBuildingSpec_thenError(int max) {
        // Given, When and Then
        ConcurrencyLimitSpec.builder().name("test").maxConcurrency(max).build();
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Max concurrency.*")
    public void givenNoMaxConcurrency_whenBuildingSpec_thenError() {
        // Given, When and Then
        ConcurrencyLimitSpec.builder().name("test").build();
    }

    @Test
    public void givenMinimalSpec_whenBuilding_thenDefaultsApplied() {
        // Given and When
        ConcurrencyLimitSpec spec = ConcurrencyLimitSpec.builder().name("test").maxConcurrency(5).build();

        // Then
        Assert.assertEquals(spec.getName(), "test");
        Assert.assertEquals(spec.getMaxConcurrency(), 5);
        Assert.assertEquals(spec.getWaitTime(), 0);
        Assert.assertEquals(spec.getErrorTitle(), ConcurrencyLimitSpec.DEFAULT_ERROR_TITLE);
        Assert.assertEquals(spec.getErrorDetail(), ConcurrencyLimitSpec.DEFAULT_ERROR_DETAIL);
        Assert.assertEquals(spec.getRetryAfterSeconds(), ConcurrencyLimitSpec.DEFAULT_RETRY_AFTER_SECONDS);
    }

    @Test
    public void givenNegativeValues_whenBuildingSpec_thenNormalised() {
        // Given and When
        ConcurrencyLimitSpec spec = ConcurrencyLimitSpec.builder()
                                                        .name("test")
                                                        .maxConcurrency(5)
                                                        .waitTime(-100)
                                                        .retryAfterSeconds(-3)
                                                        .build();

        // Then
        Assert.assertEquals(spec.getWaitTime(), 0);
        Assert.assertEquals(spec.getRetryAfterSeconds(), ConcurrencyLimitSpec.DEFAULT_RETRY_AFTER_SECONDS);
    }

    @Test
    public void givenFullSpec_whenBuilding_thenValuesPreserved() {
        // Given and When
        ConcurrencyLimitSpec spec = ConcurrencyLimitSpec.builder()
                                                        .name("test")
                                                        .maxConcurrency(3)
                                                        .waitTime(250)
                                                        .retryAfterSeconds(10)
                                                        .errorTitle("Busy")
                                                        .errorDetail("Server is busy")
                                                        .build();

        // Then
        Assert.assertEquals(spec.getWaitTime(), 250);
        Assert.assertEquals(spec.getRetryAfterSeconds(), 10);
        Assert.assertEquals(spec.getErrorTitle(), "Busy");
        Assert.assertEquals(spec.getErrorDetail(), "Server is busy");
    }
}
