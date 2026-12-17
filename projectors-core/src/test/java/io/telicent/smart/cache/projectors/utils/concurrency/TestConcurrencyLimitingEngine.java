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

import org.awaitility.Awaitility;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class TestConcurrencyLimitingEngine extends AbstractConcurrencyLimitTests {

    private static ConcurrencyLimitSpec limit(String name, int max, long waitTime) {
        return ConcurrencyLimitSpec.builder().name(name).maxConcurrency(max).waitTime(waitTime).build();
    }

    private static void awaitBlockedOnPermit(AtomicReference<Thread> thread) {
        Awaitility.await()
                  .atMost(Duration.ofSeconds(5))
                  .until(() -> thread.get() != null && thread.get().getState() == Thread.State.TIMED_WAITING);
    }

    private static void verifyNoLeaks(ConcurrencyLimitingEngine<?> engine, String name, int max) {
        Assert.assertEquals(engine.getInFlight(name), 0, "All permits should have been released");
        Assert.assertEquals(engine.getMaxConcurrency(name), max);
    }

    @Test
    public void givenNoLimits_whenAcquiring_thenNotApplicable() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult empty = engine.acquire(Collections.emptyList());
            ConcurrencyLimitResult nullLimits = engine.acquire(null);

            // Then
            verifyPermitted(empty);
            Assert.assertEquals(empty.getStatus(), ConcurrencyLimitStatus.NotApplicable);
            Assert.assertSame(empty.getPermit(), ConcurrencyPermit.NONE);
            verifyPermitted(nullLimits);
            Assert.assertEquals(nullLimits.getStatus(), ConcurrencyLimitStatus.NotApplicable);
        }
    }

    @Test
    public void givenUnusedLimit_whenInspecting_thenNoState() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When and Then
            Assert.assertEquals(engine.getInFlight("unknown"), 0);
            Assert.assertEquals(engine.getMaxConcurrency("unknown"), -1);
        }
    }

    @Test
    public void givenLimit_whenAcquiringUpToMax_thenPermittedThenExceeded() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            List<ConcurrencyLimitSpec> limits = List.of(LIMIT);

            // When
            ConcurrencyLimitResult first = engine.acquire(limits);
            ConcurrencyLimitResult second = engine.acquire(limits);
            ConcurrencyLimitResult third = engine.acquire(limits);

            // Then
            verifyPermitted(first);
            Assert.assertEquals(first.getStatus(), ConcurrencyLimitStatus.Permitted);
            Assert.assertTrue(first.getPermit().isHeld());
            verifyPermitted(second);
            verifyRejected(third, ConcurrencyLimitStatus.Exceeded);
            Assert.assertEquals(third.getLimitName(), NAME);
            Assert.assertEquals(third.getErrorDetail(), LIMIT.getErrorDetail());
            Assert.assertEquals(engine.getInFlight(NAME), 2);

            // And once a permit is released another request is permitted
            first.getPermit().release();
            Assert.assertEquals(engine.getInFlight(NAME), 1);
            ConcurrencyLimitResult fourth = engine.acquire(limits);
            verifyPermitted(fourth);

            second.getPermit().release();
            fourth.getPermit().release();
            verifyNoLeaks(engine, NAME, 2);
        }
    }

    @Test
    public void givenSharedLimitName_whenAcquiringFromDifferentSpecs_thenSharePool() {
        // Given
        ConcurrencyLimitSpec a = ConcurrencyLimitSpec.builder().name(NAME).maxConcurrency(1).errorDetail("A").build();
        ConcurrencyLimitSpec b = ConcurrencyLimitSpec.builder().name(NAME).maxConcurrency(1).errorDetail("B").build();
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult first = engine.acquire(List.of(a));
            ConcurrencyLimitResult second = engine.acquire(List.of(b));

            // Then
            verifyPermitted(first);
            verifyRejected(second, ConcurrencyLimitStatus.Exceeded);
            Assert.assertEquals(second.getErrorDetail(), "B", "Error details should come from the requests own spec");
            first.getPermit().release();
            verifyNoLeaks(engine, NAME, 1);
        }
    }

    @Test
    public void givenDifferentLimitNames_whenAcquiring_thenIndependentPools() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult a = engine.acquire(List.of(limit("a", 1, 0)));
            ConcurrencyLimitResult b = engine.acquire(List.of(limit("b", 1, 0)));

            // Then
            verifyPermitted(a);
            verifyPermitted(b);
            verifyRejected(engine.acquire(List.of(limit("a", 1, 0))), ConcurrencyLimitStatus.Exceeded);
            a.getPermit().release();
            b.getPermit().release();
            verifyNoLeaks(engine, "a", 1);
            verifyNoLeaks(engine, "b", 1);
        }
    }

    @Test
    public void givenMultipleLimits_whenAcquiring_thenInvalid() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult result = engine.acquire(List.of(limit("a", 1, 0), limit("b", 1, 0)));

            // Then
            verifyRejected(result, ConcurrencyLimitStatus.Invalid);
            Assert.assertEquals(result.getErrorTitle(), "Multiple Concurrency Limits");
            Assert.assertTrue(result.getErrorDetail().contains("a, b"));
            // And no permits were taken from either limit
            Assert.assertEquals(engine.getInFlight("a"), 0);
            Assert.assertEquals(engine.getInFlight("b"), 0);
        }
    }

    @Test
    public void givenConflictingLimitsWithSameName_whenAcquiring_thenInvalid() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult first = engine.acquire(List.of(limit(NAME, 2, 0)));
            verifyPermitted(first);

            // When
            ConcurrencyLimitResult differentMax = engine.acquire(List.of(limit(NAME, 5, 0)));
            ConcurrencyLimitResult differentWait = engine.acquire(List.of(limit(NAME, 2, 100)));

            // Then
            verifyRejected(differentMax, ConcurrencyLimitStatus.Invalid);
            Assert.assertEquals(differentMax.getErrorTitle(), "Conflicting Concurrency Limits");
            verifyRejected(differentWait, ConcurrencyLimitStatus.Invalid);
            Assert.assertEquals(engine.getInFlight(NAME), 1, "Conflicting requests must not take a permit");
            first.getPermit().release();
            verifyNoLeaks(engine, NAME, 2);
        }
    }

    @Test
    public void givenFailingDiscovery_whenAcquiring_thenInvalid() {
        // Given
        try (BadDiscoveryConcurrencyLimitingEngine engine = new BadDiscoveryConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult result = engine.acquire(List.of(LIMIT));

            // Then
            verifyRejected(result, ConcurrencyLimitStatus.Invalid);
            Assert.assertEquals(result.getErrorDetail(), "Failed to discover limits");
        }
    }

    @Test
    public void givenInvalidMaxOverride_whenAcquiring_thenInvalid() {
        // Given
        configureOverrides(-1, null);
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult result = engine.acquire(List.of(LIMIT));

            // Then
            verifyRejected(result, ConcurrencyLimitStatus.Invalid);
            Assert.assertEquals(result.getErrorTitle(), "Invalid Concurrency Limit Configuration");
            Assert.assertEquals(engine.getMaxConcurrency(NAME), -1, "No limiter should be created from bad config");
        }
    }

    @Test
    public void givenMaxOverride_whenAcquiring_thenOverrideApplies() {
        // Given
        configureOverrides(1, null);
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult first = engine.acquire(List.of(LIMIT));
            ConcurrencyLimitResult second = engine.acquire(List.of(LIMIT));

            // Then
            verifyPermitted(first);
            verifyRejected(second, ConcurrencyLimitStatus.Exceeded);
            Assert.assertEquals(engine.getMaxConcurrency(NAME), 1);
            first.getPermit().release();
            verifyNoLeaks(engine, NAME, 1);
        }
    }

    @Test
    public void givenWaitTime_whenPermitReleasedWhileWaiting_thenPermitted() throws Exception {
        // Given
        ConcurrencyLimitSpec spec = limit(NAME, 1, 5_000);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult holder = engine.acquire(List.of(spec));
            verifyPermitted(holder);

            // When
            AtomicReference<Thread> waitingThread = new AtomicReference<>();
            Future<ConcurrencyLimitResult> waiter = executor.submit(() -> {
                waitingThread.set(Thread.currentThread());
                return engine.acquire(List.of(spec));
            });
            awaitBlockedOnPermit(waitingThread);
            Assert.assertFalse(waiter.isDone(), "Second request should be waiting for a permit");
            holder.getPermit().release();

            // Then
            ConcurrencyLimitResult waited = waiter.get(5, TimeUnit.SECONDS);
            verifyPermitted(waited);
            waited.getPermit().release();
            verifyNoLeaks(engine, NAME, 1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void givenWaitTimeOverride_whenNoPermitReleased_thenExceededAfterWaiting() {
        // Given
        configureOverrides(1, Duration.ofMillis(200));
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult holder = engine.acquire(List.of(LIMIT));
            verifyPermitted(holder);

            // When
            long start = System.nanoTime();
            ConcurrencyLimitResult result = engine.acquire(List.of(LIMIT));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            // Then
            verifyRejected(result, ConcurrencyLimitStatus.Exceeded);
            Assert.assertTrue(elapsedMillis >= 150, "Should have waited for a permit, only waited " + elapsedMillis);
            holder.getPermit().release();
            verifyNoLeaks(engine, NAME, 1);
        }
    }

    @Test
    public void givenWaitingRequest_whenInterrupted_thenExceededAndInterruptPreserved() throws Exception {
        // Given
        ConcurrencyLimitSpec spec = limit(NAME, 1, 30_000);
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult holder = engine.acquire(List.of(spec));
            AtomicReference<ConcurrencyLimitResult> waitedResult = new AtomicReference<>();
            AtomicBoolean interruptPreserved = new AtomicBoolean(false);
            Thread waiter = new Thread(() -> {
                waitedResult.set(engine.acquire(List.of(spec)));
                interruptPreserved.set(Thread.currentThread().isInterrupted());
            });

            // When
            waiter.start();
            awaitBlockedOnPermit(new AtomicReference<>(waiter));
            waiter.interrupt();
            waiter.join(5_000);

            // Then
            Assert.assertFalse(waiter.isAlive());
            verifyRejected(waitedResult.get(), ConcurrencyLimitStatus.Exceeded);
            Assert.assertTrue(interruptPreserved.get(), "Interrupt flag should be preserved");
            holder.getPermit().release();
            verifyNoLeaks(engine, NAME, 1);
        }
    }

    @Test
    public void givenPermittedRequest_whenRequestThrows_thenPermitReleased() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            try (ConcurrencyPermit ignored = engine.acquire(List.of(LIMIT)).getPermit()) {
                Assert.assertEquals(engine.getInFlight(NAME), 1);
                throw new IllegalStateException("Request processing failed");
            } catch (IllegalStateException e) {
                // Expected
            }

            // Then
            verifyNoLeaks(engine, NAME, 2);
        }
    }

    @Test
    public void givenPermittedRequest_whenReleasedOnMultipleCompletionPaths_thenLimitNotInflated() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult result = engine.acquire(List.of(LIMIT));

            // When - simulates e.g. both an exception handler and a completion callback releasing the permit
            result.getPermit().release();
            result.getPermit().release();
            result.getPermit().close();

            // Then - still only 2 permits available
            verifyPermitted(engine.acquire(List.of(LIMIT)));
            verifyPermitted(engine.acquire(List.of(LIMIT)));
            verifyRejected(engine.acquire(List.of(LIMIT)), ConcurrencyLimitStatus.Exceeded);
        }
    }

    @Test
    public void givenRejectedRequest_whenReleasingItsPermit_thenLimitNotInflated() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            ConcurrencyLimitResult a = engine.acquire(List.of(LIMIT));
            ConcurrencyLimitResult b = engine.acquire(List.of(LIMIT));
            ConcurrencyLimitResult rejected = engine.acquire(List.of(LIMIT));
            verifyRejected(rejected, ConcurrencyLimitStatus.Exceeded);

            // When - callers may unconditionally release, which must be harmless for rejected requests
            rejected.getPermit().release();

            // Then
            Assert.assertEquals(engine.getInFlight(NAME), 2);
            verifyRejected(engine.acquire(List.of(LIMIT)), ConcurrencyLimitStatus.Exceeded);
            a.getPermit().release();
            b.getPermit().release();
            verifyNoLeaks(engine, NAME, 2);
        }
    }

    @Test
    public void givenManyConcurrentRequests_whenSomeFail_thenLimitNeverExceededAndNoPermitsLeaked() throws
            Exception {
        // Given
        int max = 4;
        int threads = 16;
        int requestsPerThread = 200;
        ConcurrencyLimitSpec spec = limit(NAME, max, 0);
        AtomicInteger current = new AtomicInteger(0);
        AtomicInteger highWaterMark = new AtomicInteger(0);
        AtomicInteger permitted = new AtomicInteger(0);
        AtomicInteger exceeded = new AtomicInteger(0);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final long seed = t;
                futures.add(executor.submit(() -> {
                    Random random = new Random(seed);
                    start.await();
                    for (int i = 0; i < requestsPerThread; i++) {
                        ConcurrencyLimitResult result = engine.acquire(List.of(spec));
                        if (result.isRejected()) {
                            exceeded.incrementAndGet();
                            continue;
                        }
                        permitted.incrementAndGet();
                        try (ConcurrencyPermit ignored = result.getPermit()) {
                            int now = current.incrementAndGet();
                            try {
                                highWaterMark.accumulateAndGet(now, Math::max);
                                if (random.nextInt(4) == 0) {
                                    throw new IllegalStateException("Simulated request failure");
                                }
                                Thread.onSpinWait();
                            } finally {
                                // Must decrement before the permit is released (resources close before outer
                                // catch/finally blocks run) otherwise the high water mark over-counts
                                current.decrementAndGet();
                            }
                        } catch (IllegalStateException e) {
                            // Simulated failure, permit must still be released
                        }
                    }
                    return null;
                }));
            }

            // When
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }

            // Then
            Assert.assertEquals(permitted.get() + exceeded.get(), threads * requestsPerThread);
            Assert.assertTrue(permitted.get() > 0);
            Assert.assertTrue(highWaterMark.get() <= max,
                              "Concurrency exceeded the limit, high water mark was " + highWaterMark.get());
            verifyNoLeaks(engine, NAME, max);
        } finally {
            executor.shutdownNow();
        }
    }
}
