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

import io.telicent.smart.cache.distribution.lifecycle.ApplicationState;
import io.telicent.smart.cache.distribution.lifecycle.config.DistributionLifecycleConfiguration;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleListener;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleStateStoreSink;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.projectors.Sink;
import io.telicent.smart.cache.projectors.driver.ProjectorDriver;
import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.sources.EventSource;
import io.telicent.smart.cache.sources.kafka.KafkaEventSource;
import io.telicent.smart.cache.sources.kafka.TopicExistenceChecker;
import lombok.Builder;
import lombok.Getter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * A distribution lifecycle tracker that allows lifecycle aware applications to respond to distribution lifecycle
 * events
 * <p>
 * This manages a background tracker projection thread (using {@link ProjectorDriver} with
 * {@link DistributionLifecycleProjector} and {@link DistributionLifecycleStateStoreSink}) that listens for lifecycle
 * events from the event source passing them through the projector which uses the sink to update your state store
 * ({@link DistributionLifecycleStateStore}) and trigger the applications lifecycle listeners
 * ({@link DistributionLifecycleListener}).
 * </p>
 */
@ToString
// java:S125 - commented-out block retained deliberately for reference
@SuppressWarnings("java:S125")
public final class DistributionLifecycleTracker implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DistributionLifecycleTracker.class);
    /**
     * Default startup timeout used to wait for the tracker to complete its startup checks
     */
    public static final Duration DEFAULT_TRACKER_STARTUP_TIMEOUT = Duration.ofSeconds(5);
    /**
     * Longest poll used until the tracker has caught up.  Readiness is only detected after an empty poll, so polling for
     * the full poll timeout would delay every startup by that long, and fail it if the startup timeout was no longer.
     */
    private static final Duration MAX_STARTUP_POLL = Duration.ofMillis(250);
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(5);

    @ToString.Exclude
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final EventSource<LazyUUID, LazyEnvelope> eventSource;
    @ToString.Exclude
    private final ProjectorDriver<LazyUUID, LazyEnvelope, Event<LazyUUID, LazyEnvelope>> driver;
    @ToString.Exclude
    private final Future<?> future;
    private final List<DistributionLifecycleListener> listeners;
    @Getter
    private final DistributionLifecycleStateStore stateStore;
    private TrackerState trackerState = TrackerState.CREATED;
    private final Duration trackerCheckInterval;
    @ToString.Exclude
    private long lastTrackerCheck;
    private DistributionLifecycleProjector projector;

    /**
     * Creates a new action tracker
     *
     * @param application           Application ID
     * @param eventSource           Event Source from which to read lifecycle events
     * @param stateStore            State store used to track lifecycle event
     * @param listeners             Listeners to those lifecycle events
     * @param listenerThreads       Configures the number of background threads used to fire off listener events, this
     *                              should be configured appropriately depending on whether listeners may require
     *                              significant time to process events
     * @param pollTimeout           Poll timeout when polling the event source for lifecycle events, shorter polls are
     *                              used until the tracker has caught up
     * @param dlq                   DLQ to which malformed/unprocessable lifecycle events should be forwarded
     * @param trackerStartupTimeout Maximum total time for source validation and the tracker projection to
     *                              connect and catch up; startup returns as soon as it is ready
     * @param trackerCheckInterval  How frequently to check that the tracker projection background thread is still
     *                              running
     * @throws NullPointerException     If any of the required parameters are {@code null}
     * @throws IllegalArgumentException If the configured listeners threads is invalid
     * @throws IllegalStateException    If the provided event source is not usable
     */
    @Builder
    private DistributionLifecycleTracker(String application, EventSource<LazyUUID, LazyEnvelope> eventSource,
                                         DistributionLifecycleStateStore stateStore,
                                         List<DistributionLifecycleListener> listeners, int listenerThreads,
                                         Sink<Event<LazyUUID, LazyEnvelope>> dlq, Duration pollTimeout,
                                         Duration trackerStartupTimeout, Duration trackerCheckInterval) {
        this.eventSource = Objects.requireNonNull(eventSource, "Event Source cannot be null");
        this.stateStore = Objects.requireNonNull(stateStore, "Distribution Lifecycle State store cannot be null");
        this.listeners = Objects.requireNonNullElse(listeners, Collections.emptyList());
        if (this.listeners.isEmpty()) {
            LOGGER.warn(
                    "Distribution Lifecycle Tracker created without any listeners, applications should register at least one listener in order to respond to lifecycle events");
        }
        if (listenerThreads <= 0) {
            throw new IllegalArgumentException("Listener Threads must be greater than zero");
        }
        this.trackerCheckInterval = Objects.requireNonNullElse(trackerCheckInterval, Duration.ofSeconds(10));
        if (this.trackerCheckInterval.isNegative() || this.trackerCheckInterval.isZero()) {
            throw new IllegalArgumentException("Tracker Check interval must be > 0");
        }

        // The rest of the constructor occurs in a try {} finally {} block
        // This is so that if any of the startup checks fail, and we mark the tracker state as FAILED, then we clean up
        // the resources we've been given that may leak
        Duration startupTimeout = getStartupTimeout(trackerStartupTimeout);
        long startupDeadline = System.nanoTime() + startupTimeout.toNanos();
        try {
            // Actively validate the given event source is usable
            this.trackerState = TrackerState.STARTING;
            LOGGER.info("Distribution Lifecycle Tracker is starting and performing startup checks...");
            validateEventSource(eventSource, stateStore, startupDeadline);

            // Set up a ProjectorDriver that reads lifecycle events from the event source and updates the state store while
            // firing off the registered application listeners
            DistributionLifecycleStateStoreSink sink = createSink(listenerThreads);
            this.driver = createDriver(sink, application, dlq, pollTimeout);

            retriggerActiveEvents(sink, application);

            // Start the lifecycle tracker running on a background thread
            LOGGER.info("Starting tracker projection...");
            this.future = this.executor.submit(this.driver);

            waitForCatchUp(startupDeadline, startupTimeout);

            // Only if we reach the end of the constructor do we consider the tracker to be running
            this.lastTrackerCheck = System.currentTimeMillis();
            this.trackerState = TrackerState.RUNNING;
            LOGGER.info("Tracker reached running state, current lag is {} events", eventSource.remaining());
        } finally {
            // Any exit from the constructor that did not reach RUNNING is a failed startup, including failures that
            // didn't explicitly mark the tracker as FAILED
            if (this.trackerState != TrackerState.RUNNING) {
                this.trackerState = TrackerState.FAILED;
                // If startup checks failed we clean up the resources we've been passed that might otherwise leak
                // This also increases the chance that even if the caller ignores the error we've thrown to tell them
                // we couldn't create a valid tracker that continuing to use the resources, like the state store,
                // continue to throw errors
                LOGGER.warn("Failed to startup Distribution Lifecycle Tracker, cleaning up resources...");
                // Stop the projection first, and wait for its thread to finish, so that it can't keep consuming
                // events and writing to the state store after we've closed it
                cancelDriver();
                cleanup(this.executor);
                this.listeners.forEach(DistributionLifecycleTracker::cleanup);
                cleanup(stateStore);
                LOGGER.warn("Failed to startup Distribution Lifecycle Tracker, resources cleaned up");
            }
        }
    }

    /**
     * Actively validates that the supplied event source is usable as a source of lifecycle events
     *
     * @param eventSource    Event source to validate
     * @param stateStore     Distribution Lifecycle State Store
     * @param startupDeadline Monotonic deadline shared by all startup checks
     * @throws IllegalStateException If the source is closed, exhausted, or refers to missing Kafka topics
     */
    private void validateEventSource(EventSource<LazyUUID, LazyEnvelope> eventSource,
                                     DistributionLifecycleStateStore stateStore, long startupDeadline) {
        if (eventSource.isClosed()) {
            this.trackerState = TrackerState.FAILED;
            throw new IllegalStateException("Provided event source has already been closed");
        } else if (eventSource.isExhausted()) {
            this.trackerState = TrackerState.FAILED;
            throw new IllegalStateException("Provided event source has already been exhausted");
        } else if (eventSource instanceof KafkaEventSource<LazyUUID, LazyEnvelope> kafkaSource) {
            TopicExistenceChecker checker = kafkaSource.getTopicExistenceChecker();
            if (!checker.allTopicsExist(timeLeft(startupDeadline))) {
                this.trackerState = TrackerState.FAILED;
                throw new IllegalStateException(
                        "Provided Kafka event source uses topics (" + StringUtils.join(kafkaSource.getTopics(),
                                                                                       ", ") + ") one/more of which do not exist");
            }
        }

        validateSourceIdentity(eventSource, stateStore, timeLeft(startupDeadline));

        LOGGER.info("Verified that provided event source appears to be a valid source of lifecycle events");
    }

    private void validateSourceIdentity(EventSource<LazyUUID, LazyEnvelope> eventSource, DistributionLifecycleStateStore stateStore,
                           Duration startupTimeout) {
        // Validate that the recorded source identity (if any) matches the current source identity
        String currentSourceId = null;
        try {
            currentSourceId = DistributionLifecycleConfiguration.determineSourceIdentity(eventSource, startupTimeout);
        } catch (IllegalStateException e) {
            throw new IllegalStateException("Unable to validate event source identity as could not be determined within the given startup timeout");
        }
        String recordedSourceId = stateStore.getSourceIdentity();
        if (recordedSourceId != null) {
            if (!Objects.equals(recordedSourceId, currentSourceId)) {
                this.trackerState = TrackerState.FAILED;
                throw new IllegalStateException(
                        "State store source identity '" + recordedSourceId + "' differs from provided event source identity '" + currentSourceId + "'");
            } else {
                LOGGER.info("State store source identity matches provided event source identity '{}'", currentSourceId);
            }
        } else {
            LOGGER.info("State store had not previously recorded source identity, recording it as '{}' now",
                        currentSourceId);
            stateStore.setSourceIdentity(currentSourceId);
        }
    }

    /**
     * Creates the sink that updates the state store and fires the registered listeners
     *
     * @param listenerThreads Number of listener threads
     * @return State store sink
     */
    private DistributionLifecycleStateStoreSink createSink(int listenerThreads) {
        //@formatter:off
        return DistributionLifecycleStateStoreSink.builder()
                                                      .stateStore(this.stateStore)
                                                      .listeners(this.listeners)
                                                      .executor(Executors.newFixedThreadPool(listenerThreads))
                                                      .build();
        //@formatter:on
    }

    /**
     * Creates the projector driver that reads lifecycle events from the event source
     *
     * @param sink        Destination sink
     * @param application Application ID
     * @param dlq         DLQ for malformed events
     * @param pollTimeout Poll timeout
     * @return Projector driver
     */
    private ProjectorDriver<LazyUUID, LazyEnvelope, Event<LazyUUID, LazyEnvelope>> createDriver(
            DistributionLifecycleStateStoreSink sink, String application, Sink<Event<LazyUUID, LazyEnvelope>> dlq,
            Duration pollTimeout) {
        Duration runningPoll = Objects.requireNonNullElse(pollTimeout, Duration.ofSeconds(5));
        Duration startupPoll = runningPoll.compareTo(MAX_STARTUP_POLL) < 0 ? runningPoll : MAX_STARTUP_POLL;
        //@formatter:off
        this.projector = DistributionLifecycleProjector.builder()
                                                       .store(this.stateStore)
                                                       .application(application)
                                                       .dlq(dlq)
                                                       .startupReady(this::sourceReady)
                                                       .build();
        return ProjectorDriver.<LazyUUID, LazyEnvelope, Event<LazyUUID, LazyEnvelope>>create()
                              .source(this.eventSource)
                              .unlimited()
                              .pollTimeoutSupplier(() -> this.projector.isCaughtUp() ? runningPoll : startupPoll)
                              .projector(projector)
                              .destination(sink)
                              .threadName("DistributionLifecycleTracker")
                              // Distribution Lifecycle topic should be low throughput so processing speed
                              // warnings have no value to us
                              .disabledProcessingSpeedWarnings()
                              .build();
        //@formatter:on
    }

    /**
     * Inspects the state store and immediately re-triggers any events our application had not acknowledged as
     * {@link ApplicationState#Completed}
     *
     * @param sink        Destination sink
     * @param application Application ID
     */
    private void retriggerActiveEvents(DistributionLifecycleStateStoreSink sink, String application) {
        LOGGER.info("Re-triggering any active lifecycle events...");
        int retriggered = 0;
        for (LifecycleAction action : this.stateStore.activeEvents()) {
            ApplicationState state = this.stateStore.getApplicationState(action.getEventId(), application);
            // While activeEvents() should only return events that aren't completed if the state store being used is
            // tracking multiple applications states then it's possible that our application has acknowledged this event
            // as completed BUT other applications MAY not have done.  Thus, we need this extra non-completion check in
            // case the active event has been completed by our application.
            if (state != ApplicationState.Completed) {
                this.projector.retrigger(action, "distribution-lifecycle-tracker", sink);
                retriggered++;
            }
        }
        LOGGER.info("Re-triggered {} active lifecycle events", retriggered);
    }

    /**
     * Called only on the polling thread after an empty poll, once all delivered events have been processed.
     * Kafka needs assigned partitions and complete lag information. Other sources that cannot report lag use a
     * successful empty poll as their readiness signal.
     */
    private boolean sourceReady() {
        if (this.eventSource instanceof KafkaEventSource<?, ?> kafkaSource) {
            return kafkaSource.isCaughtUp();
        }
        Long remaining = this.eventSource.remaining();
        return remaining == null || remaining == 0L;
    }

    private static Duration timeLeft(long deadline) {
        return Duration.ofNanos(Math.max(0L, deadline - System.nanoTime()));
    }

    /**
     * Waits for readiness and observes background failure using the same deadline as source validation.
     */
    private void waitForCatchUp(long startupDeadline, Duration startupTimeout) {
        LOGGER.info("Performing startup checks on tracker projection...");
        while (true) {
            try {
                // Check termination before readiness, including on the final iteration.
                if (this.future.isDone()) {
                    this.future.get();
                    throw prematureExit();
                }
                long remainingNanos = timeLeft(startupDeadline).toNanos();
                if (remainingNanos == 0L) {
                    throw startupTimedOut(startupTimeout);
                }
                if (this.projector.isCaughtUp()) {
                    return;
                }
                // A completed future wakes startup immediately; a timeout simply means readiness should be checked again.
                this.future.get(Math.min(remainingNanos, TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS);
                throw prematureExit();
            } catch (TimeoutException e) {
                // Continue until ready, failed or the shared deadline expires.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for tracker projection startup", e);
            } catch (ExecutionException e) {
                throw new IllegalStateException("Tracker projection failed, see cause for details", e);
            }
        }
    }

    /**
     * Produces the error for a tracker that wasn't ready in time, distinguishing a Kafka source that was never assigned
     * any partitions, as that needs a configuration fix rather than a longer timeout
     *
     * @param startupTimeout Configured startup timeout
     * @return Error
     */
    private IllegalStateException startupTimedOut(Duration startupTimeout) {
        String message;
        if (this.eventSource instanceof KafkaEventSource<?, ?> kafkaSource && !kafkaSource.hadPartitionsAssigned()) {
            message = "Tracker was not assigned any partitions of Kafka topic(s) " + StringUtils.join(
                    kafkaSource.getTopics(), ", ") + " within " + startupTimeout + ", so it cannot see lifecycle events. Check whether another instance is using consumer group '" + kafkaSource.getConsumerGroup() + "', each instance must use its own";
        } else {
            message = "Tracker did not catch up within " + startupTimeout + ", tracker projection has lag of " + this.eventSource.remaining() + " meaning we cannot make up to date decisions about distribution lifecycle";
        }
        LOGGER.error(message);
        return new IllegalStateException(message);
    }

    /**
     * Cleans up {@link AutoCloseable}'s ensuring any errors are logged and don't prevent further cleanups from being
     * applied
     *
     * @param closeable Closeable to clean-up
     */
    private static void cleanup(AutoCloseable closeable) {
        try {
            if (closeable instanceof ExecutorService executorService) {
                executorService.shutdownNow();
                if (!executorService.awaitTermination(CLEANUP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                    LOGGER.warn("Timed out cleaning up executor service {}", closeable.getClass().getSimpleName());
                }
            } else {
                closeable.close();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Interrupted while cleaning up {}", closeable.getClass().getSimpleName());
        } catch (Exception t) {
            LOGGER.warn("Failed to clean up {}:", closeable.getClass().getSimpleName(), t);
        }
    }

    /**
     * Cancels the projector driver, if startup got far enough to create it
     * <p>
     * Cancelling, rather than relying solely on shutting down the executor, is required as the driver may not respond
     * to thread interruption and would otherwise carry on projecting events indefinitely.
     * </p>
     */
    private void cancelDriver() {
        if (this.driver != null) {
            this.driver.cancel();
        }
    }

    /**
     * Produces standardised error when the projector exits prematurely
     *
     * @return Error
     */
    private static IllegalStateException prematureExit() {
        return new IllegalStateException("Tracker projection exited prematurely");
    }

    /**
     * Gets the tracker startup timeout to use when making the initial tracker projection startup check
     * <p>
     * If the configured timeout is {@code null}, zero or negative then the {@link #DEFAULT_TRACKER_STARTUP_TIMEOUT} is
     * used instead.
     * </p>
     *
     * @param trackerStartupTimeout Configured timeout
     * @return Startup timeout, possibly the default if configured timeout is invalid
     */
    private static Duration getStartupTimeout(Duration trackerStartupTimeout) {
        if (trackerStartupTimeout == null || trackerStartupTimeout.isZero() || trackerStartupTimeout.isNegative()) {
            return DEFAULT_TRACKER_STARTUP_TIMEOUT;
        }
        return trackerStartupTimeout;
    }

    /**
     * Closes the action tracker
     * <p>
     * This stops the distribution lifecycle tracker projection so the tracker will no longer keep in sync with
     * distribution lifecycle topic and respond to events
     * </p>
     */
    @Override
    public void close() {
        if (this.trackerState == TrackerState.CLOSED) {
            return;
        }

        LOGGER.info("Closing Distribution Lifecycle Tracker...");
        this.trackerState = TrackerState.CLOSING;
        try {
            // Cancel the driver, this stops us receiving more events, we wait a little while to give the cancellation
            // chance to take effect
            this.driver.cancel();
            this.future.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            // Ignored
            LOGGER.warn("Interrupted while waiting for distribution lifecycle tracker projection to complete");
        } catch (ExecutionException e) {
            LOGGER.warn("Distribution Lifecycle tracker projection exited abnormally: {}", e.getMessage());
        } catch (TimeoutException e) {
            // Ignored
            LOGGER.warn("Timed out waiting for distribution lifecycle tracker projection to complete");
        } finally {
            try {
                // Close the event source, cancelling the driver should close this but no harm in doing it again here
                this.eventSource.close();
            } catch (Throwable e) {
                // Ignored
                LOGGER.warn("Error closing distribution lifecycle event source: {}", e.getMessage());
            } finally {
                // Finally clean up our executor service as we no longer need the threads
                this.executor.shutdownNow();
            }
            this.trackerState = TrackerState.CLOSED;
        }
        LOGGER.info("Distribution Lifecycle Tracker closed");
    }

    /**
     * Gets whether the tracker is actively running
     *
     * @return Running
     */
    public boolean isRunning() {
        return switch (this.trackerState) {
            case CREATED, STARTING -> true;
            case RUNNING -> !this.future.isDone() && !this.future.isCancelled();
            case FAILED, CLOSING, CLOSED -> false;
        };
    }

    /**
     * Gets the current tracker state, if the state was {@link TrackerState#RUNNING} this will periodically double-check
     * whether the tracker is actually still running
     *
     * @return Current tracker state
     */
    public TrackerState getTrackerState() {
        if (this.trackerState == TrackerState.RUNNING) {
            // Check at most every interval seconds
            Duration elapsed = Duration.ofMillis(System.currentTimeMillis() - this.lastTrackerCheck);
            if (elapsed.compareTo(this.trackerCheckInterval) >= 0) {
                this.lastTrackerCheck = System.currentTimeMillis();
                if (this.future.isDone()) {
                    LOGGER.error("Detected tracker projection is no longer running, check earlier log for details");
                    this.trackerState = TrackerState.FAILED;
                }
            }
        }

        return this.trackerState;
    }
}
