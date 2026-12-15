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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import java.util.List;

public class TestConcurrencyPermit {

    @Test
    public void givenNonePermit_whenReleasing_thenNoOp() {
        // Given
        ConcurrencyPermit permit = ConcurrencyPermit.NONE;

        // When and Then
        Assert.assertFalse(permit.isHeld());
        Assert.assertFalse(permit.release());
        permit.close();
        Assert.assertNull(permit.getLimitName());
    }

    @Test
    public void givenHeldPermit_whenReleasingRepeatedly_thenOnlyReleasedOnce() {
        // Given
        Semaphore semaphore = new Semaphore(1);
        Assert.assertTrue(semaphore.tryAcquire());
        ConcurrencyPermit permit = new ConcurrencyPermit("test", semaphore);
        Assert.assertTrue(permit.isHeld());

        // When
        Assert.assertTrue(permit.release());
        Assert.assertFalse(permit.release());
        permit.close();
        permit.close();

        // Then
        Assert.assertFalse(permit.isHeld());
        Assert.assertEquals(semaphore.availablePermits(), 1, "Repeated releases must not inflate the semaphore");
    }

    @Test
    public void givenHeldPermit_whenUsedWithTryWithResourcesAndException_thenReleased() {
        // Given
        Semaphore semaphore = new Semaphore(1);
        Assert.assertTrue(semaphore.tryAcquire());

        // When
        try (ConcurrencyPermit ignored = new ConcurrencyPermit("test", semaphore)) {
            throw new RuntimeException("Request failed");
        } catch (RuntimeException e) {
            // Expected
        }

        // Then
        Assert.assertEquals(semaphore.availablePermits(), 1);
    }

    @Test
    public void givenHeldPermit_whenManyThreadsReleaseConcurrently_thenOnlyReleasedOnce() throws Exception {
        // Given
        Semaphore semaphore = new Semaphore(1);
        Assert.assertTrue(semaphore.tryAcquire());
        ConcurrencyPermit permit = new ConcurrencyPermit("test", semaphore);
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successfulReleases = new AtomicInteger(0);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    if (permit.release()) {
                        successfulReleases.incrementAndGet();
                    }
                    return null;
                }));
            }

            // When
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }

            // Then
            Assert.assertEquals(successfulReleases.get(), 1);
            Assert.assertEquals(semaphore.availablePermits(), 1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullSemaphore_whenCreatingPermit_thenError() {
        // Given, When and Then
        new ConcurrencyPermit("test", null);
    }
}
