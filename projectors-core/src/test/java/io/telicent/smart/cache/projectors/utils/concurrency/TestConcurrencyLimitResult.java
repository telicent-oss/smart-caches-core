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

import java.util.concurrent.Semaphore;

public class TestConcurrencyLimitResult extends AbstractConcurrencyLimitTests {

    @Test
    public void givenNotApplicable_whenInspecting_thenPermittedWithNoPermit() {
        // Given
        ConcurrencyLimitResult result = ConcurrencyLimitResult.notApplicable();

        // When and Then
        verifyPermitted(result);
        Assert.assertEquals(result.getStatus(), ConcurrencyLimitStatus.NotApplicable);
        Assert.assertSame(result.getPermit(), ConcurrencyPermit.NONE);
        Assert.assertNull(result.getLimitName());
    }

    @Test
    public void givenExceeded_whenInspecting_thenRejectedWithSpecDetails() {
        // Given
        ConcurrencyLimitSpec spec = ConcurrencyLimitSpec.builder()
                                                        .name(NAME)
                                                        .maxConcurrency(1)
                                                        .errorTitle("Busy")
                                                        .errorDetail("Too busy")
                                                        .retryAfterSeconds(5)
                                                        .build();
        ConcurrencyLimitResult result = ConcurrencyLimitResult.exceeded(spec);

        // When and Then
        verifyRejected(result, ConcurrencyLimitStatus.Exceeded);
        Assert.assertEquals(result.getLimitName(), NAME);
        Assert.assertEquals(result.getErrorTitle(), "Busy");
        Assert.assertEquals(result.getErrorDetail(), "Too busy");
        Assert.assertEquals(result.getRetryAfterSeconds(), 5);
    }

    @Test
    public void givenPermitted_whenInspecting_thenHoldsPermit() {
        // Given
        Semaphore semaphore = new Semaphore(1);
        Assert.assertTrue(semaphore.tryAcquire());
        ConcurrencyPermit permit = new ConcurrencyPermit(NAME, semaphore);
        ConcurrencyLimitResult result = ConcurrencyLimitResult.permitted(LIMIT, permit);

        // When and Then
        verifyPermitted(result);
        Assert.assertSame(result.getPermit(), permit);
        Assert.assertEquals(result.getLimitName(), NAME);
        Assert.assertNotNull(result.toString());
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Only a Permitted result.*")
    public void givenNonPermittedStatusWithPermit_whenBuilding_thenError() {
        // Given
        Semaphore semaphore = new Semaphore(1);

        // When and Then
        ConcurrencyLimitResult.builder()
                              .status(ConcurrencyLimitStatus.Exceeded)
                              .permit(new ConcurrencyPermit(NAME, semaphore))
                              .build();
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNoStatus_whenBuilding_thenError() {
        // Given, When and Then
        ConcurrencyLimitResult.builder().build();
    }

    @Test
    public void givenInvalidWithNoDetails_whenBuilding_thenDefaultsUsed() {
        // Given
        ConcurrencyLimitResult result =
                ConcurrencyLimitResult.builder().status(ConcurrencyLimitStatus.Invalid).build();

        // When and Then
        verifyRejected(result, ConcurrencyLimitStatus.Invalid);
        Assert.assertEquals(result.getErrorTitle(), ConcurrencyLimitSpec.DEFAULT_ERROR_TITLE);
        Assert.assertEquals(result.getErrorDetail(), ConcurrencyLimitSpec.DEFAULT_ERROR_DETAIL);
        Assert.assertEquals(result.getRetryAfterSeconds(), ConcurrencyLimitSpec.DEFAULT_RETRY_AFTER_SECONDS);
    }
}
