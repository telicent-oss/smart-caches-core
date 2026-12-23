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
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.AcknowledgingListener;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleListener;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.LoggingListener;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.distribution.lifecycle.store.apps.AppDistributionLifecycleStoreFile;
import io.telicent.smart.cache.distribution.lifecycle.store.global.GlobalDistributionLifecycleStoreMemory;
import io.telicent.smart.cache.observability.LibraryVersion;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyPayloadException;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.projectors.Sink;
import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.sources.EventSource;
import io.telicent.smart.cache.sources.memory.SimpleEvent;
import io.telicent.smart.cache.sources.kafka.BasicKafkaTestCluster;
import io.telicent.smart.cache.sources.kafka.FlakyKafkaTest;
import io.telicent.smart.cache.sources.kafka.KafkaEventSource;
import io.telicent.smart.cache.sources.kafka.KafkaTestCluster;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeSerializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDSerializer;
import io.telicent.smart.cache.sources.kafka.sinks.KafkaSink;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static io.telicent.smart.cache.distribution.lifecycle.Util.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// java:S8924 - qualified Mockito calls are preferred over static imports here
// java:S3577 - test support class, not a test class - no tests to run
@SuppressWarnings({"java:S8924", "java:S3577"})
public class DockerTestDistributionLifecycleTracker {

    public static final String APP_ID = "test";
    public static final String DLQ_TOPIC = "dlq";
    private final KafkaTestCluster kafka = new BasicKafkaTestCluster();
    private final AtomicInteger consumerId = new AtomicInteger(0);
    private File stateFile;

    @BeforeClass
    public void setup() {
        this.kafka.setup();
        this.kafka.createTopic(DLQ_TOPIC);
    }

    @BeforeMethod
    public void setupState() throws IOException {
        this.stateFile = Files.createTempFile("state", ".json").toFile();
        this.stateFile.delete();
    }

    @AfterMethod
    public void cleanup() {
        this.kafka.resetTestTopic();
        this.kafka.resetTopic(DLQ_TOPIC);
        this.stateFile.delete();
    }

    @AfterClass
    public void teardown() {
        this.kafka.teardown();
    }

    /**
     * Creates an event source connected to the Kafka test cluster
     *
     * @return Event source
     */
    private EventSource<LazyUUID, LazyEnvelope> createSource() {
        return createSource(KafkaTestCluster.DEFAULT_TOPIC);
    }

    private EventSource<LazyUUID, LazyEnvelope> createSource(String topic) {
        return KafkaEventSource.<LazyUUID, LazyEnvelope>create()
                               .bootstrapServers(this.kafka.getBootstrapServers())
                               .topic(topic)
                               .consumerGroup("test-" + consumerId.incrementAndGet())
                               .consumerConfig(this.kafka.getClientProperties())
                               .keyDeserializer(LazyUUIDDeserializer.class)
                               .valueDeserializer(LazyEnvelopeDeserializer.class)
                               .fromBeginning()
                               .commitOnProcessed()
                               .build();
    }

    /**
     * Creates a sink connected to the Kafka test cluster
     */
    private Sink<Event<LazyUUID, LazyEnvelope>> createSink() {
        return createSink(KafkaTestCluster.DEFAULT_TOPIC);
    }

    private Sink<Event<LazyUUID, LazyEnvelope>> createSink(String topic) {
        return KafkaSink.<LazyUUID, LazyEnvelope>create()
                        .bootstrapServers(this.kafka.getBootstrapServers())
                        .topic(topic)
                        .producerConfig(this.kafka.getClientProperties())
                        .noAsync()
                        .noLinger()
                        .keySerializer(LazyUUIDSerializer.class)
                        .valueSerializer(LazyEnvelopeSerializer.class)
                        .build();
    }

    /**
     * Creates a state store for the current tests
     *
     * @return State store
     */
    private DistributionLifecycleStateStore createStateStore() {
        return AppDistributionLifecycleStoreFile.builder().app(APP_ID).stateFile(this.stateFile).build();
    }

    private DistributionLifecycleTracker createTracker(DistributionLifecycleStateStore stateStore,
                                                       List<DistributionLifecycleListener> listeners) {
        return DistributionLifecycleTracker.builder()
                                           .eventSource(createSource())
                                           .stateStore(stateStore)
                                           .listeners(listeners)
                                           .listenerThreads(Math.max(listeners.size(), 1))
                                           .application(APP_ID)
                                           .dlq(createSink(DLQ_TOPIC))
                                           .pollTimeout(Duration.ofSeconds(2))
                                           .build();
    }

    /**
     * Creates an {@link AcknowledgingListener} that will send acknowledgements into the given sink
     *
     * @param sink Sink
     * @return Ack'ing listener
     */
    private AcknowledgingListener createAckListener(Sink<Event<LazyUUID, LazyEnvelope>> sink,
                                                    DistributionLifecycleStateStore stateStore) {
        return createAckListener(sink, stateStore, new LoggingListener());
    }

    /**
     * Creates an {@link AcknowledgingListener} that will send acknowledgements into the given sink
     *
     * @param sink     Sink
     * @param listener Listener to wrap
     * @return Ack'ing listener
     */
    private AcknowledgingListener createAckListener(Sink<Event<LazyUUID, LazyEnvelope>> sink,
                                                    DistributionLifecycleStateStore stateStore,
                                                    DistributionLifecycleListener listener) {
        return AcknowledgingListener.builder()
                                    .application(APP_ID)
                                    .version(LibraryVersion.get("distribution-lifecycle"))
                                    .listener(listener)
                                    .sink(sink)
                                    .stateStore(stateStore)
                                    .build();
    }

    private UUID sendDistributionEvent(Sink<Event<LazyUUID, LazyEnvelope>> sink, String distributionId,
                                       DistributionLifecycleState from, DistributionLifecycleState to) {
        UUID eventId = UUID.randomUUID();
        sink.send(event(LifecycleAction.DOCUMENT_FORMAT, action(eventId, distributionId, from, to)));
        return eventId;
    }

    private UUID sendMalformedLifecycleEvent(Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        UUID eventId = UUID.randomUUID();
        UUID envelopeId = UUID.randomUUID();
        String payload = """
                {"id":"%s","metadata":{"generatedBy":"tests","generatedAt":"2026-09-07T00:00:00Z","generatorVersion":"1.0","documentFormat":"distribution-lifecycle-action/v1"},"body":{"eventId":"%s","distributionId":"malformed","datasetId":"dataset","state":{"from":"Unregistered","to":"Garbage"},"user":"test@test.org"}}
                """.formatted(envelopeId, eventId);
        sink.send(new SimpleEvent<>(List.of(), LazyUUID.of(eventId),
                                    LazyEnvelope.of(payload.getBytes(StandardCharsets.UTF_8))));
        return eventId;
    }

    /**
     * Sends a well-formed lifecycle event but with a key that isn't a valid UUID
     *
     * @param sink Sink
     * @return The raw bytes used as the malformed key
     */
    private byte[] sendMalformedKeyLifecycleEvent(Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        final byte[] badKey = "not-a-uuid".getBytes(StandardCharsets.UTF_8);
        sink.send(event(LazyUUID.of(badKey), LifecycleAction.DOCUMENT_FORMAT,
                        action(UUID.randomUUID(), "malformed-key", DistributionLifecycleState.Unregistered,
                               DistributionLifecycleState.Registered)));
        return badKey;
    }

    @Test
    public void givenAssignedConsumerProcessingBacklog_whenStartupTimesOut_thenReportsCatchUpLag() {
        CountDownLatch processing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DistributionLifecycleStateStore stateStore = new GlobalDistributionLifecycleStoreMemory() {
            @Override
            public void add(LifecycleAction action) {
                super.add(action);
                processing.countDown();
                try {
                    // Keep the first event in processing until startup times out and cancellation interrupts us.
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            try (Sink<Event<LazyUUID, LazyEnvelope>> sink = createSink()) {
                for (int i = 0; i < 40; i++) {
                    sendDistributionEvent(sink, "backlog-" + i, DistributionLifecycleState.Unregistered,
                                          DistributionLifecycleState.Registered);
                }
            }
            IllegalStateException failure = Assert.expectThrows(IllegalStateException.class,
                    () -> DistributionLifecycleTracker.builder()
                            .eventSource(createSource()).stateStore(stateStore)
                            .listenerThreads(1).application(APP_ID)
                            .trackerStartupTimeout(Duration.ofSeconds(10)).build());

            Assert.assertEquals(processing.getCount(), 0L, "The consumer must have received and processed an event");
            Assert.assertTrue(failure.getMessage().contains("did not catch up"), failure.getMessage());
            Assert.assertFalse(failure.getMessage().contains("not assigned any partitions"), failure.getMessage());
        } finally {
            release.countDown();
            stateStore.close();
        }
    }

    @Test
    public void givenTracker_whenReceivingEventsFromKafka_thenTrackerUpdatesStateStore() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    UUID registeredEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Unregistered,
                                                  DistributionLifecycleState.Registered);
                    UUID activatedEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Registered,
                                                  DistributionLifecycleState.Active);
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("distro", stateStore, DistributionLifecycleState.Active);
                    verifyDistributionState("other", stateStore, DistributionLifecycleState.Unregistered);
                    verifyApplicationState(stateStore, registeredEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, activatedEvent, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(stateStore.activeEvents().isEmpty());
                }
            }
        }
    }

    @Test
    public void givenTracker_whenReceivingEventsForMultipleDistributionsFromKafka_thenTrackerUpdatesStateStore() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    UUID regAEvent = sendDistributionEvent(kafkaSink, "A", DistributionLifecycleState.Unregistered,
                                                           DistributionLifecycleState.Registered);
                    UUID regBEvent = sendDistributionEvent(kafkaSink, "B", DistributionLifecycleState.Unregistered,
                                                           DistributionLifecycleState.Registered);
                    UUID activateAEvent = sendDistributionEvent(kafkaSink, "A", DistributionLifecycleState.Registered,
                                                                DistributionLifecycleState.Active);
                    UUID deleteBEvent = sendDistributionEvent(kafkaSink, "B", DistributionLifecycleState.Registered,
                                                              DistributionLifecycleState.Deleted);
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("A", stateStore, DistributionLifecycleState.Active);
                    verifyDistributionState("B", stateStore, DistributionLifecycleState.Deleted);
                    verifyDistributionState("C", stateStore, DistributionLifecycleState.Unregistered);
                    verifyApplicationState(stateStore, regAEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, activateAEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, regBEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, deleteBEvent, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(stateStore.activeEvents().isEmpty());
                }
            }
        }
    }

    @Test
    public void givenTrackerWithTemporarilyFailingListener_whenReceivingEventsFromKafka_thenTrackerUpdatesStateStore_andAppEventuallyAckdAsCompleted() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener =
                        createAckListener(kafkaSink, stateStore, new TemporarilyFails(2));
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    UUID registeredEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Unregistered,
                                                  DistributionLifecycleState.Registered);
                    UUID activatedEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Registered,
                                                  DistributionLifecycleState.Active);
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("distro", stateStore, DistributionLifecycleState.Active);
                    verifyDistributionState("other", stateStore, DistributionLifecycleState.Unregistered);
                    Assert.assertTrue(tracker.isRunning());
                    verifyApplicationState(stateStore, registeredEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, activatedEvent, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(stateStore.activeEvents().isEmpty());
                }
            }
        }
    }

    @Test
    public void givenTrackerWithSlowListener_whenReceivingEventsFromKafka_thenTrackerUpdatesStateStore_andAppEventuallyAckdAsCompleted() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DataStore data = new DataStore();
                CountDownLatch allowDeletion = new CountDownLatch(1);
                DistributionLifecycleListener ackListener =
                        createAckListener(kafkaSink, stateStore, new DataStore.Listener(data, allowDeletion));
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    try {
                        // When
                        UUID registeredEvent =
                                sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Unregistered,
                                                      DistributionLifecycleState.Registered);
                        UUID activatedEvent =
                                sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Registered,
                                                      DistributionLifecycleState.Active);
                        UUID deletedEvent = sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Active,
                                                                  DistributionLifecycleState.Deleted);
                        awaitEquals("Data store has data", () -> data.hasData("distro"), true);

                        // Then
                        verifyApplicationState(stateStore, deletedEvent, APP_ID, ApplicationState.InProgress);
                        verifyDistributionState("distro", stateStore, DistributionLifecycleState.Deleted);
                        verifyApplicationState(stateStore, registeredEvent, APP_ID, ApplicationState.Completed);
                        verifyApplicationState(stateStore, activatedEvent, APP_ID, ApplicationState.Completed);
                        allowDeletion.countDown();
                        verifyApplicationState(stateStore, deletedEvent, APP_ID, ApplicationState.Completed);
                        Assert.assertTrue(stateStore.activeEvents().isEmpty());
                        Assert.assertFalse(data.hasData("distro"));
                    } finally {
                        // Release the listener even if an assertion fails, before the tracker closes.
                        allowDeletion.countDown();
                    }
                }
            }
        }
    }

    @Test
    public void givenTracker_whenReceivingBadEventsFromKafka_thenTrackerStillUpdatesStateStoreFromGoodEvents_andBadEventsGoToDlq() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    UUID regOtherEvent =
                            sendDistributionEvent(kafkaSink, "other", DistributionLifecycleState.Unregistered,
                                                  DistributionLifecycleState.Registered);
                    UUID badEvent = sendDistributionEvent(kafkaSink, "other", DistributionLifecycleState.Registered,
                                                          DistributionLifecycleState.Unregistered);
                    UUID registeredEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Unregistered,
                                                  DistributionLifecycleState.Registered);
                    UUID activatedEvent =
                            sendDistributionEvent(kafkaSink, "distro", DistributionLifecycleState.Registered,
                                                  DistributionLifecycleState.Active);
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("distro", stateStore, DistributionLifecycleState.Active);
                    verifyDistributionState("other", stateStore, DistributionLifecycleState.Registered);
                    verifyApplicationState(stateStore, regOtherEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, badEvent, APP_ID, null);
                    verifyApplicationState(stateStore, registeredEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, activatedEvent, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(stateStore.activeEvents().isEmpty());

                    // And
                    EventSource<LazyUUID, LazyEnvelope> dlqSource = createSource(DLQ_TOPIC);
                    Event<LazyUUID, LazyEnvelope> bad = dlqSource.poll(Duration.ofSeconds(5));
                    Assert.assertNotNull(bad);
                    Assert.assertEquals(bad.value().getValue().getBodyAs(LifecycleAction.class).getEventId(), badEvent);
                }
            }
        }
    }

    @Test
    public void givenTracker_whenReceivingMalformedLifecyclePayload_thenItDeadLettersAndContinuesProcessing() {
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    UUID before = sendDistributionEvent(kafkaSink, "before", DistributionLifecycleState.Unregistered,
                                                        DistributionLifecycleState.Registered);
                    UUID malformed = sendMalformedLifecycleEvent(kafkaSink);
                    UUID after = sendDistributionEvent(kafkaSink, "after", DistributionLifecycleState.Unregistered,
                                                       DistributionLifecycleState.Registered);

                    verifyDistributionState("before", stateStore, DistributionLifecycleState.Registered);
                    verifyDistributionState("after", stateStore, DistributionLifecycleState.Registered);
                    verifyApplicationState(stateStore, before, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, after, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(tracker.isRunning());

                    EventSource<LazyUUID, LazyEnvelope> dlqSource = createSource(DLQ_TOPIC);
                    Event<LazyUUID, LazyEnvelope> deadLetter = dlqSource.poll(Duration.ofSeconds(5));
                    Assert.assertNotNull(deadLetter);
                    Assert.assertEquals(deadLetter.key().getValue(), malformed);
                }
            }
        }
    }

    @Test
    public void givenTracker_whenReceivingMalformedLifecycleKey_thenItDeadLettersAndContinuesProcessing() {
        try (final DistributionLifecycleStateStore stateStore = createStateStore()) {
            try (final Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                final DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore);
                try (final DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    final UUID before = sendDistributionEvent(kafkaSink, "before", DistributionLifecycleState.Unregistered,
                                                        DistributionLifecycleState.Registered);
                    final byte[] badKey = sendMalformedKeyLifecycleEvent(kafkaSink);
                    final UUID after = sendDistributionEvent(kafkaSink, "after", DistributionLifecycleState.Unregistered,
                                                       DistributionLifecycleState.Registered);

                    // Then - the malformed key neither wedges the tracker nor stops later events being processed
                    verifyDistributionState("before", stateStore, DistributionLifecycleState.Registered);
                    verifyDistributionState("after", stateStore, DistributionLifecycleState.Registered);
                    verifyApplicationState(stateStore, before, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, after, APP_ID, ApplicationState.Completed);
                    verifyDistributionState("malformed-key", stateStore, DistributionLifecycleState.Unregistered);
                    Assert.assertTrue(tracker.isRunning());

                    // And - the malformed key is written to the DLQ verbatim
                    final EventSource<LazyUUID, LazyEnvelope> dlqSource = createSource(DLQ_TOPIC);
                    final Event<LazyUUID, LazyEnvelope> deadLetter = dlqSource.poll(Duration.ofSeconds(5));
                    Assert.assertNotNull(deadLetter);
                    Assert.assertTrue(deadLetter.key().hasRawData());
                    Assert.assertEquals(deadLetter.key().getRawData(), badKey);
                    Assert.assertThrows(LazyPayloadException.class, () -> deadLetter.key().getValue());
                    Assert.assertEquals(deadLetter.value().getValue().getBodyAs(LifecycleAction.class)
                                                  .getDistributionId(), "malformed-key");
                }
            }
        }
    }

    private void ackToStateStore(DistributionLifecycleStateStore stateStore, UUID eventId, String appId,
                                 ApplicationState... states) {
        for (ApplicationState state : states) {
            stateStore.add(appId, ack(eventId, "distro", state));
        }
    }

    @Test(retryAnalyzer = FlakyKafkaTest.class)
    public void givenTracker_whenStateStoreHasActiveEvents_thenEventsRetriggeredOnStartup() {
        // Given
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            UUID regEvent = UUID.randomUUID();
            UUID activateEvent = UUID.randomUUID();
            UUID deleteEvent = UUID.randomUUID();
            stateStore.add(action(regEvent, "distro", DistributionLifecycleState.Unregistered,
                                  DistributionLifecycleState.Registered));
            stateStore.add(action(activateEvent, "distro", DistributionLifecycleState.Registered,
                                  DistributionLifecycleState.Active));
            stateStore.add(action(deleteEvent, "distro", DistributionLifecycleState.Active,
                                  DistributionLifecycleState.Deleted));
            ackToStateStore(stateStore, regEvent, APP_ID, ApplicationState.Requested, ApplicationState.InProgress,
                            ApplicationState.Completed);
            ackToStateStore(stateStore, activateEvent, APP_ID, ApplicationState.Requested, ApplicationState.InProgress);
            verifyApplicationState(stateStore, regEvent, APP_ID, ApplicationState.Completed);
            verifyApplicationState(stateStore, activateEvent, APP_ID, ApplicationState.InProgress);
            verifyApplicationState(stateStore, deleteEvent, APP_ID, null);
            Assert.assertFalse(stateStore.activeEvents().isEmpty());
            DistributionLifecycleListener listener = Mockito.mock(DistributionLifecycleListener.class);

            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore, listener);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("distro", stateStore, DistributionLifecycleState.Deleted);
                    verifyApplicationState(stateStore, regEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, activateEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, deleteEvent, APP_ID, ApplicationState.Completed);
                    Assert.assertTrue(stateStore.activeEvents().isEmpty());
                    verify(listener, times(2)).accept(any());
                }
            }
        }
    }

    @Test
    public void givenTracker_whenStateStoreHasActiveEventsForOtherApps_thenEventsNotRetriggeredOnStartup() {
        // Given
        try (DistributionLifecycleStateStore stateStore = new GlobalDistributionLifecycleStoreMemory()) {
            UUID regEvent = UUID.randomUUID();
            stateStore.add(action(regEvent, "distro", DistributionLifecycleState.Unregistered,
                                  DistributionLifecycleState.Registered));
            ackToStateStore(stateStore, regEvent, APP_ID, ApplicationState.Requested, ApplicationState.InProgress,
                            ApplicationState.Completed);
            String otherAppId = "other-app";
            ackToStateStore(stateStore, regEvent, otherAppId, ApplicationState.Requested, ApplicationState.InProgress);
            verifyApplicationState(stateStore, regEvent, APP_ID, ApplicationState.Completed);
            verifyApplicationState(stateStore, regEvent, otherAppId, ApplicationState.InProgress);
            Assert.assertFalse(stateStore.activeEvents().isEmpty());
            DistributionLifecycleListener listener = Mockito.mock(DistributionLifecycleListener.class);

            try (Sink<Event<LazyUUID, LazyEnvelope>> kafkaSink = createSink()) {
                DistributionLifecycleListener ackListener = createAckListener(kafkaSink, stateStore, listener);
                try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(ackListener))) {
                    // When
                    Assert.assertTrue(tracker.isRunning());

                    // Then
                    verifyDistributionState("distro", stateStore, DistributionLifecycleState.Registered);
                    verifyApplicationState(stateStore, regEvent, APP_ID, ApplicationState.Completed);
                    verifyApplicationState(stateStore, regEvent, otherAppId, ApplicationState.InProgress);
                    Assert.assertFalse(stateStore.activeEvents().isEmpty());
                    verify(listener, never()).accept(any());
                }
            }
        }
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*Kafka.*do not exist.*")
    public void givenTracker_whenKafkaTopicDoesNotExist_thenTrackerConstructionFails() {
        // Given
        this.kafka.deleteTopic(KafkaTestCluster.DEFAULT_TOPIC);
        try (DistributionLifecycleStateStore stateStore = createStateStore()) {
            // When and Then
            try (DistributionLifecycleTracker tracker = createTracker(stateStore, List.of(new LoggingListener()))) {
                Assert.fail("Should fail due to topic non-existence");
            }
        }
    }

}
