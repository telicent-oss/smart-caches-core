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
package io.telicent.smart.cache.distribution.lifecycle.tracker;

import io.telicent.smart.cache.distribution.lifecycle.DistributionLifecycleState;
import io.telicent.smart.cache.distribution.lifecycle.Util;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.LoggingListener;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.distribution.lifecycle.store.global.GlobalDistributionLifecycleStoreMemory;
import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.sources.EventSource;
import io.telicent.smart.cache.sources.EventSourceException;
import io.telicent.smart.cache.sources.memory.InMemoryEventSource;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

// java:S2925 - Thread.sleep is required when waiting on real Kafka/Docker in integration tests
@SuppressWarnings({ "unchecked", "resource", "java:S2925" })
public class TestDistributionLifecycleTracker {

    private static final Duration SHORT_STARTUP_TIMEOUT = Duration.ofMillis(500);
    private static final Duration SHORT_POLL_TIMEOUT = Duration.ofMillis(50);
    private static final Duration SHORT_CHECK_INTERVAL = Duration.ofMillis(100);

    @Test(expectedExceptions = NullPointerException.class, expectedExceptionsMessageRegExp = "Event Source.*")
    public void givenNullEventSource_whenCreatingTracker_thenNPE() {
        // Given, When and Then
        DistributionLifecycleTracker.builder().eventSource(null).build();
    }

    @Test(expectedExceptions = NullPointerException.class, expectedExceptionsMessageRegExp = ".*State store.*")
    public void givenNullStateStore_whenCreatingTracker_thenNPE() {
        // Given, When and Then
        DistributionLifecycleTracker.builder().eventSource(mock(EventSource.class)).stateStore(null).build();
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*must be greater than zero")
    public void givenNegativeListenerThreads_whenCreatingTracker_thenIllegalArgument() {
        // Given, When and Then
        DistributionLifecycleTracker.builder()
                                    .eventSource(mock(EventSource.class))
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(-1)
                                    .build();
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullApplication_whenCreatingTracker_thenNPE() {
        // Given, When and Then
        DistributionLifecycleTracker.builder()
                                    .eventSource(mock(EventSource.class))
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(1)
                                    .application(null)
                                    .build();
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*must be > 0")
    public void givenNegativeCheckInterval_whenCreatingTracker_thenIllegalArgument() {
        // Given, When and Then
        DistributionLifecycleTracker.builder()
                                    .eventSource(mock(EventSource.class))
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(1)
                                    .application("test")
                                    .trackerCheckInterval(Duration.ofMinutes(-1))
                                    .build();
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*must be > 0")
    public void givenZeroCheckInterval_whenCreatingTracker_thenIllegalArgument() {
        // Given, When and Then
        DistributionLifecycleTracker.builder()
                                    .eventSource(mock(EventSource.class))
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(1)
                                    .application("test")
                                    .trackerCheckInterval(Duration.ZERO)
                                    .build();
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*exhausted")
    public void givenExhaustedEventSource_whenCreatingTracker_thenIllegalState() {
        // Given, When and Then
        DistributionLifecycleTracker.builder()
                                    .eventSource(new InMemoryEventSource<>(Collections.emptyList()))
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(1)
                                    .application("test")
                                    .build();
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*closed")
    public void givenClosedEventSource_whenCreatingTracker_thenIllegalState() {
        // Given, When and Then
        final InMemoryEventSource<LazyUUID, LazyEnvelope> eventSource =
                new InMemoryEventSource<>(Collections.emptyList());
        eventSource.close();
        DistributionLifecycleTracker.builder()
                                    .eventSource(eventSource)
                                    .stateStore(mock(DistributionLifecycleStateStore.class))
                                    .listenerThreads(1)
                                    .application("test")
                                    .build();
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*event source identity.*")
    public void givenStateStoreAndEventSourceWithDifferentSourceIdentity_whenCreatingTracker_thenIllegalState() {
        // Given
        try (DistributionLifecycleStateStore stateStore = new GlobalDistributionLifecycleStoreMemory()) {
            stateStore.setSourceIdentity("test");
            final EventSource<LazyUUID, LazyEnvelope> eventSource =
                    new InMemoryEventSource<>(List.of(Util.event(LifecycleAction.DOCUMENT_FORMAT,
                                                                 Util.action(UUID.randomUUID(),
                                                                             "https://example.org/distribution",
                                                                             DistributionLifecycleState.Unregistered,
                                                                             DistributionLifecycleState.Registered))));

            // When and Then
            DistributionLifecycleTracker.builder()
                                        .eventSource(eventSource)
                                        .stateStore(stateStore)
                                        .listenerThreads(1)
                                        .application("test")
                                        .trackerStartupTimeout(Duration.ofSeconds(1))
                                        .build();
        }
    }

    @Test
    public void givenValidConfig_whenCreatingTracker_thenOk() {
        // Given and When
        try (DistributionLifecycleTracker tracker = trackerBuilder(blockingEventSource()).build()) {
            // Then
            Assert.assertTrue(tracker.isRunning());
            tracker.close();
            Assert.assertFalse(tracker.isRunning());
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.CLOSED);
        }
    }

    @Test
    public void givenValidTracker_whenCheckingStateOverTime_thenRemainsRunning() throws InterruptedException {
        // Given and When
        try (DistributionLifecycleTracker tracker = trackerBuilder(blockingEventSource()).trackerCheckInterval(
                SHORT_CHECK_INTERVAL).build()) {
            // Then
            Assert.assertTrue(tracker.isRunning());
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
            long start = System.currentTimeMillis();
            while (System.currentTimeMillis() - start < 1000L) {
                Assert.assertTrue(tracker.isRunning());
                Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
                Thread.sleep(50);
            }
        }
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*exited prematurely")
    public void givenToBeExhaustedEventStore_whenCreatingTracker_thenFails() {
        // Given
        final AtomicInteger exhaustionChecks = new AtomicInteger();
        final EventSource<LazyUUID, LazyEnvelope> eventSource =
                new TestEventSource(() -> exhaustionChecks.incrementAndGet() >= 2, () -> null);

        // When and Then
        trackerBuilder(eventSource).build();
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*projection failed.*")
    public void givenFailingEventStore_whenCreatingTracker_thenFails() {
        // Given
        final EventSource<LazyUUID, LazyEnvelope> eventSource =
                new TestEventSource(() -> false, () -> null, timeout -> {
                    throw new EventSourceException("Authentication failed");
                });

        // When and Then
        trackerBuilder(eventSource).build();
    }

    @Test
    public void givenOnDemandExhaustedEventStore_whenCreatingTracker_thenSucceeds_andSubsequentStateCheckFails() throws
            InterruptedException {
        // Given
        final AtomicBoolean isExhausted = new AtomicBoolean(false);
        final EventSource<LazyUUID, LazyEnvelope> eventSource = new TestEventSource(isExhausted::get, () -> null);

        // When
        try (DistributionLifecycleTracker tracker = trackerBuilder(eventSource).trackerCheckInterval(
                SHORT_CHECK_INTERVAL).build()) {

            // Then
            Assert.assertTrue(tracker.isRunning());
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
            // This will cause the tracker projection to terminate but subsequent state check will return cached state
            // until check interval has expired
            isExhausted.set(true);
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);

            // And
            // Once we wait longer than the check interval then state should be re-checked and report failed
            Thread.sleep(200);
            Assert.assertFalse(tracker.isRunning());
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.FAILED);
            Assert.assertFalse(tracker.isRunning());
        }
    }

    @Test
    public void givenLaggyEventStore_whenCreatingTracker_thenSucceedsOnceLagIsZero() {
        // Given
        final EventSource<LazyUUID, LazyEnvelope> eventSource = laggyEventSource(2);

        // When
        try (DistributionLifecycleTracker tracker = trackerBuilder(eventSource).trackerCheckInterval(
                SHORT_CHECK_INTERVAL).build()) {

            // Then
            Assert.assertTrue(tracker.isRunning());
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
        }
    }

    private static EventSource<LazyUUID, LazyEnvelope> laggyEventSource(int initialLag) {
        AtomicLong lag = new AtomicLong(initialLag);
        return new TestEventSource(() -> false, lag::get, duration ->
                lag.getAndUpdate(value -> Math.max(0L, value - 1)) > 0L ? Util.event(LifecycleAction.DOCUMENT_FORMAT,
                                            Util.action(UUID.randomUUID(), "https://example.org/distribution",
                                                        DistributionLifecycleState.Unregistered,
                                                        DistributionLifecycleState.Registered)) : null);
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*lag.*up to date decisions.*")
    public void givenVeryLaggyEventStore_whenCreatingTracker_thenFailsOnceTimeElapsed() {
        // Given
        final EventSource<LazyUUID, LazyEnvelope> eventSource = laggyEventSource(1_000_000);

        // When
        try (DistributionLifecycleTracker tracker = DistributionLifecycleTracker.builder()
                                                                                .eventSource(eventSource)
                                                                                .stateStore(
                                                                                        mock(DistributionLifecycleStateStore.class))
                                                                                .listeners(
                                                                                        List.of(new LoggingListener()))
                                                                                .listenerThreads(1)
                                                                                .pollTimeout(SHORT_POLL_TIMEOUT)
                                                                                .trackerStartupTimeout(
                                                                                        SHORT_STARTUP_TIMEOUT)
                                                                                .trackerCheckInterval(
                                                                                        SHORT_CHECK_INTERVAL)
                                                                                .application("test")
                                                                                .build()) {

            // Then
            Assert.fail("Expected creation to fail due to high lag");
        }
    }

    @Test
    public void givenVeryLaggyEventStore_whenCreatingTrackerFails_thenProjectionStops() throws InterruptedException {
        // Given
        final EventSource<LazyUUID, LazyEnvelope> eventSource = laggyEventSource(1_000_000);
        final DistributionLifecycleStateStore stateStore = mock(DistributionLifecycleStateStore.class);

        // When
        Assert.expectThrows(IllegalStateException.class, () -> DistributionLifecycleTracker.builder()
                                                                                           .eventSource(eventSource)
                                                                                           .stateStore(stateStore)
                                                                                           .listeners(List.of(
                                                                                                   new LoggingListener()))
                                                                                           .listenerThreads(1)
                                                                                           .pollTimeout(
                                                                                                   SHORT_POLL_TIMEOUT)
                                                                                           .trackerStartupTimeout(
                                                                                                   SHORT_STARTUP_TIMEOUT)
                                                                                           .trackerCheckInterval(
                                                                                                   SHORT_CHECK_INTERVAL)
                                                                                           .application("test")
                                                                                           .build());

        // Then
        // A failed startup must stop the projection, otherwise it carries on consuming events and writing to the state
        // store that startup has already closed
        int callsAfterFailure = mockingDetails(stateStore).getInvocations().size();
        Thread.sleep(500);
        Assert.assertEquals(mockingDetails(stateStore).getInvocations().size(), callsAfterFailure,
                            "State store should receive no further calls once tracker startup has failed");
    }

    @Test(timeOut = 10_000)
    public void givenLastEventStillProcessing_whenLagIsZero_thenWaitsForStateStore() throws Exception {
        CountDownLatch processing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        LifecycleAction action = Util.action(UUID.randomUUID(), "https://example.org/distribution",
                DistributionLifecycleState.Unregistered, DistributionLifecycleState.Registered);
        doAnswer(invocation -> {
            processing.countDown();
            Assert.assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(store).add(action);
        AtomicBoolean delivered = new AtomicBoolean();
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false, () -> 0L,
                timeout -> delivered.getAndSet(true) ? null : Util.event(LifecycleAction.DOCUMENT_FORMAT, action));
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<DistributionLifecycleTracker> startup = executor.submit(() ->
                    trackerBuilder(source).stateStore(store).trackerStartupTimeout(Duration.ofSeconds(5)).build());
            try {
                Assert.assertTrue(processing.await(5, TimeUnit.SECONDS));
                Assert.assertFalse(startup.isDone(), "Zero source lag must not bypass event processing");
            } finally {
                release.countDown();
            }
            try (DistributionLifecycleTracker tracker = startup.get(5, TimeUnit.SECONDS)) {
                Assert.assertTrue(tracker.isRunning());
            }
        }
    }

    @Test(timeOut = 10_000)
    public void givenTwoMinuteTimeout_whenHealthyWithUnknownLag_thenStartsPromptly() {
        try (DistributionLifecycleTracker tracker = trackerBuilder(blockingEventSource())
                .trackerStartupTimeout(Duration.ofMinutes(2)).build()) {
            Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
        }
    }

    @Test(timeOut = 10_000)
    public void givenEmptyTopicWithKnownZeroLag_whenStarting_thenStartsPromptly() {
        AtomicInteger polls = new AtomicInteger();
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false, () -> 0L, timeout -> {
            polls.incrementAndGet();
            return null;
        });
        try (DistributionLifecycleTracker tracker = trackerBuilder(source)
                .trackerStartupTimeout(Duration.ofMinutes(2)).build()) {
            Assert.assertTrue(polls.get() > 0, "Zero lag before the first poll is not proof of connection");
            Assert.assertTrue(tracker.isRunning());
        }
    }

    @Test
    public void givenEmptyPollsWithPositiveLag_whenStarting_thenWaitsUntilLagIsZero() {
        AtomicInteger polls = new AtomicInteger();
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false,
                () -> polls.get() < 4 ? 1L : 0L, timeout -> {
                    polls.incrementAndGet();
                    return null;
                });
        try (DistributionLifecycleTracker tracker = trackerBuilder(source).build()) {
            Assert.assertTrue(polls.get() >= 4);
            Assert.assertTrue(tracker.isRunning());
        }
    }

    @Test
    public void givenEmptyPollWithLag_whenLaterPollFails_thenStartupFailsImmediately() {
        AtomicInteger polls = new AtomicInteger();
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false, () -> 1L, timeout -> {
            if (polls.incrementAndGet() > 1) {
                throw new EventSourceException("Connection lost while catching up");
            }
            return null;
        });
        IllegalStateException failure = Assert.expectThrows(IllegalStateException.class,
                () -> trackerBuilder(source).trackerStartupTimeout(Duration.ofMinutes(2)).build());
        Assert.assertTrue(failure.getMessage().contains("projection failed"));
    }

    @Test(timeOut = 10_000)
    public void givenPollTimeoutLongerThanStartupTimeout_whenStarting_thenStarts_andLongPollsUsedOnceCaughtUp()
            throws Exception {
        CountDownLatch longPoll = new CountDownLatch(1);
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false, () -> 0L, timeout -> {
            if (timeout.equals(Duration.ofMinutes(1))) {
                longPoll.countDown();
            }
            try {
                Thread.sleep(Math.min(timeout.toMillis(), 1_000L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        try (DistributionLifecycleTracker tracker = trackerBuilder(source).pollTimeout(Duration.ofMinutes(1))
                .trackerStartupTimeout(Duration.ofSeconds(5)).build()) {
            Assert.assertTrue(tracker.isRunning());
            Assert.assertTrue(longPoll.await(5, TimeUnit.SECONDS), "Configured timeout should be used once caught up");
        }
    }

    @Test
    public void givenNeverCaughtUpSource_whenStarting_thenUsesOneTimeout() {
        EventSource<LazyUUID, LazyEnvelope> source = new TestEventSource(() -> false, () -> 1L);
        // NB - Long enough that a slow machine can't push a single timeout past the double timeout we're checking for
        Duration timeout = Duration.ofSeconds(3);
        long start = System.nanoTime();
        Assert.expectThrows(IllegalStateException.class,
                            () -> trackerBuilder(source).trackerStartupTimeout(timeout).build());
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        Assert.assertTrue(elapsed.compareTo(timeout) >= 0, "Startup gave up early after " + elapsed);
        Assert.assertTrue(elapsed.compareTo(timeout.multipliedBy(2)) < 0, "Startup used more than one timeout: " + elapsed);
    }

    private static DistributionLifecycleTracker.DistributionLifecycleTrackerBuilder trackerBuilder(
            EventSource<LazyUUID, LazyEnvelope> eventSource) {
        return DistributionLifecycleTracker.builder()
                                           .eventSource(eventSource)
                                           .stateStore(mock(DistributionLifecycleStateStore.class))
                                           .listeners(List.of(new LoggingListener()))
                                           .listenerThreads(1)
                                           .pollTimeout(SHORT_POLL_TIMEOUT)
                                           .trackerStartupTimeout(SHORT_STARTUP_TIMEOUT)
                                           .application("test");
    }

    private static EventSource<LazyUUID, LazyEnvelope> blockingEventSource() {
        return new TestEventSource(() -> false, () -> null);
    }

    private static final class TestEventSource implements EventSource<LazyUUID, LazyEnvelope> {

        private static final long POLL_SLICE_MILLIS = 10L;

        private final BooleanSupplier exhaustedSupplier;
        private final Supplier<Long> remainingSupplier;
        private final Function<Duration, Event<LazyUUID, LazyEnvelope>> poller;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean interrupted = new AtomicBoolean(false);
        private final AtomicReference<Thread> pollingThread = new AtomicReference<>();

        private TestEventSource(BooleanSupplier exhaustedSupplier, Supplier<Long> remainingSupplier) {
            this(exhaustedSupplier, remainingSupplier, null);
        }

        private TestEventSource(BooleanSupplier exhaustedSupplier, Supplier<Long> remainingSupplier,
                                Function<Duration, Event<LazyUUID, LazyEnvelope>> poller) {
            this.exhaustedSupplier = exhaustedSupplier;
            this.remainingSupplier = remainingSupplier;
            this.poller = poller != null ? poller : this::pollWithTimeout;
        }

        @Override
        public boolean availableImmediately() {
            return false;
        }

        @Override
        public boolean isExhausted() {
            return this.closed.get() || this.exhaustedSupplier.getAsBoolean();
        }

        @Override
        public void close() {
            this.closed.set(true);
            interrupt();
        }

        @Override
        public boolean isClosed() {
            return this.closed.get();
        }

        @Override
        public Event<LazyUUID, LazyEnvelope> poll(Duration timeout) {
            if (this.closed.get()) {
                throw new IllegalStateException("Source has been closed");
            }

            this.interrupted.set(false);
            this.pollingThread.set(Thread.currentThread());
            try {
                return this.poller.apply(timeout);
            } finally {
                this.pollingThread.compareAndSet(Thread.currentThread(), null);
            }
        }

        private Event<LazyUUID, LazyEnvelope> pollWithTimeout(Duration timeout) {
            long remainingMillis = Math.max(timeout.toMillis(), 1L);
            while (!this.closed.get() && !this.interrupted.get() && !this.exhaustedSupplier.getAsBoolean()) {
                if (remainingMillis <= 0L) {
                    return null;
                }

                long sleepMillis = Math.min(POLL_SLICE_MILLIS, remainingMillis);
                try {
                    Thread.sleep(sleepMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                remainingMillis -= sleepMillis;
            }
            return null;
        }

        @Override
        public Long remaining() {
            return this.remainingSupplier.get();
        }

        @Override
        public void processed(Collection<Event<?, ?>> processedEvents) {
            // No-op
        }

        @Override
        public void interrupt() {
            this.interrupted.set(true);
            Thread thread = this.pollingThread.get();
            if (thread != null) {
                thread.interrupt();
            }
        }
    }
}
