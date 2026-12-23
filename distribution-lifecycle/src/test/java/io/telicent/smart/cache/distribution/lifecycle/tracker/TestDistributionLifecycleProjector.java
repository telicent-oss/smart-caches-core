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
import io.telicent.smart.cache.distribution.lifecycle.DistributionLifecycleState;
import io.telicent.smart.cache.distribution.lifecycle.LifecycleEventRejectedException;
import io.telicent.smart.cache.distribution.lifecycle.events.IngestStatus;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleStateStoreSink;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.projectors.Sink;
import io.telicent.smart.cache.projectors.sinks.CollectorSink;
import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.sources.TelicentHeaders;
import io.telicent.smart.cache.sources.kafka.KafkaEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.telicent.smart.cache.distribution.lifecycle.Util.action;
import static io.telicent.smart.cache.distribution.lifecycle.Util.event;
import static io.telicent.smart.cache.distribution.lifecycle.Util.ingestStatus;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class TestDistributionLifecycleProjector {

    @Test(expectedExceptions = RuntimeException.class, expectedExceptionsMessageRegExp = "Failed")
    public void givenProjectorWithoutDlq_whenSinkFails_thenThrowsUpwards() {
        // Given
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        Sink<Event<LazyUUID, LazyEnvelope>> sink = event -> {throw new RuntimeException("Failed");};
        DistributionLifecycleProjector projector =
                DistributionLifecycleProjector.builder().store(store).application("test").build();

        // When and Then
        projector.project(event(LifecycleAction.DOCUMENT_FORMAT,
                                action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                       DistributionLifecycleState.Deleted)), sink);
    }

    @Test
    public void givenUnreadySource_whenSeveralPollsAreEmpty_thenOnlyCatchesUpOnceReady() {
        AtomicBoolean ready = new AtomicBoolean(false);
        DistributionLifecycleProjector projector = DistributionLifecycleProjector.builder()
                .store(mock(DistributionLifecycleStateStore.class)).application("test")
                .startupReady(ready::get).build();
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            projector.stalled(sink);
            projector.idle(sink);
            Assert.assertFalse(projector.isCaughtUp(), "An empty poll while connecting must not signal readiness");
            ready.set(true);
            projector.idle(sink);
            Assert.assertTrue(projector.isCaughtUp(), "Readiness must be checked on subsequent idle polls");
        }
    }

    @Test
    public void givenFailedEvent_whenStalledBeforeCaughtUp_thenRetriggeredOnceOnCatchingUp_andAgainOnlyAfterResponse() {
        // Given
        AtomicBoolean ready = new AtomicBoolean(false);
        LifecycleAction action = action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                        DistributionLifecycleState.Deleted);
        Event<LazyUUID, LazyEnvelope> other = event(LifecycleAction.DOCUMENT_FORMAT, action);
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        when(store.activeEvents()).thenReturn(List.of(action));
        when(store.getApplicationState(any(), any())).thenReturn(ApplicationState.Failed);
        DistributionLifecycleProjector projector =
                DistributionLifecycleProjector.builder().store(store).application("test").startupReady(ready::get).build();

        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            // When and Then
            projector.stalled(sink);
            projector.idle(sink);
            Assert.assertEquals(sink.get().size(), 0, "Must not retry from out of date states");
            ready.set(true);
            projector.idle(sink);
            Assert.assertEquals(sink.get().size(), 1, "Should retry on catching up");
            projector.project(other, sink);
            projector.stalled(sink);
            Assert.assertEquals(sink.get().size(), 2, "Must not retry again until the application responds");

            // And
            when(store.getApplicationState(any(), any())).thenReturn(ApplicationState.InProgress);
            projector.project(other, sink);
            when(store.getApplicationState(any(), any())).thenReturn(ApplicationState.Failed);
            projector.project(other, sink);
            projector.stalled(sink);
            Assert.assertEquals(sink.get().size(), 5, "Should retry once the application has failed again");
        }
    }

    @Test
    public void givenProjectorWithDlq_whenSinkHasTransientFailure_thenFailureEscapes() {
        // Given
        final DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        final String errorMessage = "Unable to process";
        final Sink<Event<LazyUUID, LazyEnvelope>> sink = event -> {throw new RuntimeException(errorMessage);};
        try (final CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of()) {
            final DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").dlq(dlq).build();

            final RuntimeException thrown = Assert.expectThrows(RuntimeException.class, () -> projector.project(
                    event(LifecycleAction.DOCUMENT_FORMAT,
                          action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                 DistributionLifecycleState.Deleted)), sink));
            Assert.assertEquals(thrown.getMessage(), errorMessage);
            Assert.assertTrue(dlq.get().isEmpty(), "Transient failures must remain retryable");
        }
    }

    @Test(expectedExceptions = RuntimeException.class, expectedExceptionsMessageRegExp = "Failed ingest status")
    public void givenProjectorWithoutDlq_whenIngestStatusHandlingFails_thenThrowsUpwards() {
        // Given
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        doThrow(new RuntimeException("Failed ingest status")).when(store).add(anyString(), any(IngestStatus.class));
        DistributionLifecycleProjector projector =
                DistributionLifecycleProjector.builder().store(store).application("test").build();
        try (DistributionLifecycleStateStoreSink sink = DistributionLifecycleStateStoreSink.builder()
                                                                                           .executor(
                                                                                                   Executors.newSingleThreadExecutor())
                                                                                           .stateStore(store)
                                                                                           .build()) {
            // When and Then
            projector.project(event(IngestStatus.DOCUMENT_FORMAT, ingestStatus("distro", "topic-0", 42L)), sink);
        }
    }

    @Test
    public void givenProjectorWithDlq_whenIngestStatusHandlingHasTransientFailure_thenFailureEscapes() {
        // Given
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        String errorMessage = "Failed ingest status";
        doThrow(new RuntimeException(errorMessage)).when(store).add(anyString(), any(IngestStatus.class));
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of();
             DistributionLifecycleStateStoreSink sink = DistributionLifecycleStateStoreSink.builder()
                                                                                           .executor(
                                                                                                   Executors.newSingleThreadExecutor())
                                                                                           .stateStore(store)
                                                                                           .build()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").dlq(dlq).build();

            RuntimeException thrown = Assert.expectThrows(RuntimeException.class,
                                                           () -> projector.project(event(IngestStatus.DOCUMENT_FORMAT,
                                                                                  ingestStatus("distro", "topic-0", 42L)),
                                                                                   sink));
            Assert.assertEquals(thrown.getMessage(), errorMessage);
            Assert.assertTrue(dlq.get().isEmpty(), "Transient failures must remain retryable");
        }
    }

    @Test
    public void givenProjectorWithFailingDlq_whenRejectedEventCannotBeQuarantined_thenFailureEscapes() {
        // Given
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        String errorMessage = "Unable to process";
        Sink<Event<LazyUUID, LazyEnvelope>> sink = event -> {throw new LifecycleEventRejectedException(errorMessage);};
        DistributionLifecycleProjector projector =
                DistributionLifecycleProjector.builder().store(store).application("test").dlq(sink).build();

        IllegalStateException thrown = Assert.expectThrows(IllegalStateException.class, () -> projector.project(
                event(LifecycleAction.DOCUMENT_FORMAT,
                      action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                             DistributionLifecycleState.Deleted)), sink));
        Assert.assertTrue(thrown.getMessage().contains("Failed to quarantine"));
    }

    @Test
    public void givenProjectorWithDlq_whenLifecycleRecordIsRejected_thenProvenanceAndReasonAreRecorded() {
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        Sink<Event<LazyUUID, LazyEnvelope>> rejectingSink = item -> {
            throw new LifecycleEventRejectedException("Invalid lifecycle payload");
        };
        UUID eventId = UUID.randomUUID();
        LazyEnvelope payload = event(LifecycleAction.DOCUMENT_FORMAT,
                                    action(eventId, "distro", DistributionLifecycleState.Active,
                                           DistributionLifecycleState.Deleted)).value();
        Event<LazyUUID, LazyEnvelope> event = new KafkaEvent<>(
                new ConsumerRecord<>("lifecycle", 3, 42L, LazyUUID.of(eventId), payload), null);
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test-app").dlq(dlq).build();

            projector.project(event, rejectingSink);

            Event<LazyUUID, LazyEnvelope> deadLetter = dlq.get().getFirst();
            Assert.assertTrue(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_REASON)
                                        .contains("LifecycleEventRejectedException"));
            Assert.assertEquals(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_EXCEPTION_CLASS),
                                LifecycleEventRejectedException.class.getName());
            Assert.assertEquals(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_SOURCE_TOPIC), "lifecycle");
            Assert.assertEquals(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_SOURCE_PARTITION), "3");
            Assert.assertEquals(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_SOURCE_OFFSET), "42");
        }
    }

    @Test
    public void givenProjectorWithDlq_whenSinkRejectsLifecycleRecord_thenItIsQuarantined() {
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        Sink<Event<LazyUUID, LazyEnvelope>> rejectingSink = item -> {
            throw new LifecycleEventRejectedException("Invalid lifecycle payload");
        };
        Event<LazyUUID, LazyEnvelope> lifecycleEvent = event(LifecycleAction.DOCUMENT_FORMAT,
                                                          action(UUID.randomUUID(), "distro",
                                                                 DistributionLifecycleState.Active,
                                                                 DistributionLifecycleState.Deleted));
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of()) {
            DistributionLifecycleProjector projector = DistributionLifecycleProjector.builder()
                                                                                      .store(store)
                                                                                      .application("test-app")
                                                                                      .dlq(dlq)
                                                                                      .build();

            projector.project(lifecycleEvent, rejectingSink);

            Event<LazyUUID, LazyEnvelope> deadLetter = dlq.get().getFirst();
            Assert.assertEquals(deadLetter.key(), lifecycleEvent.key());
            Assert.assertTrue(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_REASON)
                                        .contains("Invalid lifecycle payload"));
            Assert.assertNull(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_SOURCE_TOPIC),
                              "Non-Kafka events have no source offset to record");
        }
    }

    @Test
    public void givenProjectorWithDlq_whenStoreRejectsInvalidLifecycleTransition_thenItIsQuarantined() {
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of()) {
            DistributionLifecycleProjector projector = DistributionLifecycleProjector.builder()
                                                                                      .store(store)
                                                                                      .application("test-app")
                                                                                      .dlq(dlq)
                                                                                      .build();

            List<String> semanticRejections = List.of("Invalid lifecycle transition", "Invalid acknowledgement");
            for (String semanticRejection : semanticRejections) {
                Sink<Event<LazyUUID, LazyEnvelope>> rejectingSink = item -> {
                    throw new LifecycleEventRejectedException(semanticRejection);
                };
                projector.project(event(LifecycleAction.DOCUMENT_FORMAT,
                                        action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                               DistributionLifecycleState.Deleted)), rejectingSink);
            }

            Assert.assertEquals(dlq.get().size(), semanticRejections.size());
            Assert.assertTrue(dlq.get().getFirst().lastHeader(TelicentHeaders.DEAD_LETTER_REASON)
                                        .contains("Invalid lifecycle transition"));
        }
    }

    @Test
    public void givenProjectorWithDlq_whenStoreFailureIsNotSemantic_thenItRemainsRetryable() {
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        Sink<Event<LazyUUID, LazyEnvelope>> failingSink = item -> {
            throw new IllegalStateException("State Store is closed");
        };
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of()) {
            DistributionLifecycleProjector projector = DistributionLifecycleProjector.builder()
                                                                                      .store(store)
                                                                                      .application("test-app")
                                                                                      .dlq(dlq)
                                                                                      .build();

            IllegalStateException thrown = Assert.expectThrows(IllegalStateException.class,
                                                                 () -> projector.project(event(
                                                                         LifecycleAction.DOCUMENT_FORMAT,
                                                                         action(UUID.randomUUID(), "distro",
                                                                                DistributionLifecycleState.Active,
                                                                                DistributionLifecycleState.Deleted)),
                                                                                         failingSink));

            Assert.assertEquals(thrown.getMessage(), "State Store is closed");
            Assert.assertTrue(dlq.get().isEmpty(), "Infrastructure failures must remain retryable");

            Sink<Event<LazyUUID, LazyEnvelope>> failureWithoutMessage = item -> {
                throw new IllegalStateException();
            };
            Assert.expectThrows(IllegalStateException.class,
                                () -> projector.project(event(LifecycleAction.DOCUMENT_FORMAT,
                                                              action(UUID.randomUUID(), "distro",
                                                                     DistributionLifecycleState.Active,
                                                                     DistributionLifecycleState.Deleted)),
                                                        failureWithoutMessage));
            Assert.assertTrue(dlq.get().isEmpty(), "Failures without a message must remain retryable");
        }
    }

    @Test
    public void givenProjectorWithoutDlq_whenLifecycleRecordIsRejected_thenItFailsClearly() {
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        Sink<Event<LazyUUID, LazyEnvelope>> rejectingSink = item -> {
            throw new LifecycleEventRejectedException("Invalid lifecycle payload");
        };
        DistributionLifecycleProjector projector = DistributionLifecycleProjector.builder()
                                                                                  .store(store)
                                                                                  .application("test-app")
                                                                                  .build();

        IllegalStateException thrown = Assert.expectThrows(IllegalStateException.class,
                                                             () -> projector.project(event(
                                                                     LifecycleAction.DOCUMENT_FORMAT,
                                                                     action(UUID.randomUUID(), "distro",
                                                                            DistributionLifecycleState.Active,
                                                                            DistributionLifecycleState.Deleted)),
                                                                                     rejectingSink));

        Assert.assertEquals(thrown.getMessage(), "Cannot quarantine rejected lifecycle event because no DLQ is configured");
        Assert.assertTrue(thrown.getCause() instanceof LifecycleEventRejectedException);
    }

    @Test
    public void givenProjector_whenSinkOk_thenEventGoesToSink() {
        // Given
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").build();

            // When
            projector.project(event(LifecycleAction.DOCUMENT_FORMAT,
                                    action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                           DistributionLifecycleState.Deleted)), sink);

            // Then
            Assert.assertEquals(sink.get().size(), 1);
        }
    }

    @Test
    public void givenProjectorWithDlq_whenEventHasMalformedKey_thenItIsQuarantined_andLaterEventsStillProcessed() {
        // Given
        final DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        final byte[] badKey = "not-a-uuid".getBytes(StandardCharsets.UTF_8);
        try (final CollectorSink<Event<LazyUUID, LazyEnvelope>> dlq = CollectorSink.of();
             final DistributionLifecycleStateStoreSink sink = DistributionLifecycleStateStoreSink.builder()
                                                                                           .executor(
                                                                                                   Executors.newSingleThreadExecutor())
                                                                                           .stateStore(store)
                                                                                           .build()) {
            final DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test-app").dlq(dlq).build();

            // When
            projector.project(event(LazyUUID.of(badKey), LifecycleAction.DOCUMENT_FORMAT,
                                    action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                           DistributionLifecycleState.Deleted)), sink);
            final LifecycleAction good = action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                          DistributionLifecycleState.Deleted);
            projector.project(event(LifecycleAction.DOCUMENT_FORMAT, good), sink);

            // Then
            Assert.assertEquals(dlq.get().size(), 1, "Only the event with the malformed key should be quarantined");
            final Event<LazyUUID, LazyEnvelope> deadLetter = dlq.get().getFirst();
            Assert.assertEquals(deadLetter.key().getRawData(), badKey);
            Assert.assertTrue(deadLetter.lastHeader(TelicentHeaders.DEAD_LETTER_REASON).contains("key"));

            // And the subsequent valid event was processed as normal
            verify(store, times(1)).add(good);
        }
    }

    @Test
    public void givenProjector_whenStalled_thenFailedEventsAreRetriggered() {
        // Given
        LifecycleAction action = action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                        DistributionLifecycleState.Deleted);
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        when(store.activeEvents()).thenReturn(List.of(action));
        when(store.getApplicationState(any(), any())).thenReturn(ApplicationState.Failed);

        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").build();

            // When
            projector.project(event(LifecycleAction.DOCUMENT_FORMAT, action), sink);
            projector.stalled(sink);

            // Then
            Assert.assertEquals(sink.get().size(), 2);
        }
    }

    @Test
    public void givenProjector_whenStalledWithSomeCompletedActiveEvents_thenNoEventsAreRetriggered() {
        // Given
        LifecycleAction action = action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                        DistributionLifecycleState.Deleted);
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        when(store.activeEvents()).thenReturn(List.of(action));
        when(store.getApplicationState(any(), any())).thenReturn(ApplicationState.Completed);

        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").build();

            // When
            projector.project(event(LifecycleAction.DOCUMENT_FORMAT, action), sink);
            projector.stalled(sink);

            // Then
            Assert.assertEquals(sink.get().size(), 1);
        }
    }

    @Test
    public void givenProjector_whenStalledWithNoActiveEvents_thenNoEventsAreRetriggered() {
        // Given
        LifecycleAction action = action(UUID.randomUUID(), "distro", DistributionLifecycleState.Active,
                                        DistributionLifecycleState.Deleted);
        DistributionLifecycleStateStore store = mock(DistributionLifecycleStateStore.class);
        when(store.activeEvents()).thenReturn(Collections.emptyList());

        try (CollectorSink<Event<LazyUUID, LazyEnvelope>> sink = CollectorSink.of()) {
            DistributionLifecycleProjector projector =
                    DistributionLifecycleProjector.builder().store(store).application("test").build();

            // When
            projector.project(event(LifecycleAction.DOCUMENT_FORMAT, action), sink);
            projector.stalled(sink);

            // Then
            Assert.assertEquals(sink.get().size(), 1);
        }
    }
}
