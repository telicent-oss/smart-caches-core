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
import io.telicent.smart.cache.distribution.lifecycle.Util;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.AcknowledgingListener;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleListener;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.distribution.lifecycle.store.apps.AppDistributionLifecycleStoreFile;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.sources.kafka.BasicKafkaTestCluster;
import io.telicent.smart.cache.sources.kafka.KafkaEventSource;
import io.telicent.smart.cache.sources.kafka.KafkaTestCluster;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeSerializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDSerializer;
import io.telicent.smart.cache.sources.kafka.sinks.KafkaSink;
import org.testcontainers.containers.GenericContainer;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests retrying failed lifecycle events on startup using Kafka's default consumer group join delay.  The test clusters
 * normally disable that delay, which hides problems caused by acknowledgements taking time to be read back.
 */
public class DockerTestDistributionLifecycleRetries {

    private static final String APP_ID = "test";

    private final KafkaTestCluster kafka = new BasicKafkaTestCluster() {
        @Override
        protected GenericContainer createKafkaContainer() {
            return super.createKafkaContainer().withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "3000");
        }
    };

    @BeforeClass
    public void setup() {
        this.kafka.setup();
    }

    @AfterClass
    public void teardown() {
        this.kafka.teardown();
    }

    @DataProvider(name = "listenerDurations")
    private Object[][] listenerDurations() {
        // The slow listener keeps the second event queued, and so still reported as failed, after the tracker catches up
        return new Object[][] { { 0L }, { 5_000L } };
    }

    @Test(dataProvider = "listenerDurations")
    public void givenFailedEvents_whenTrackerRestarts_thenEachIsRetriedExactlyOnce(long listenerMillis) throws
            IOException {
        // Given
        this.kafka.resetTestTopic();
        File stateFile = Files.createTempFile("state", ".json").toFile();
        Files.delete(stateFile.toPath());
        List<UUID> retried = new CopyOnWriteArrayList<>();
        DistributionLifecycleListener listener = action -> {
            retried.add(action.getEventId());
            try {
                Thread.sleep(listenerMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        LifecycleAction first = Util.action(UUID.randomUUID(), "first", DistributionLifecycleState.Unregistered,
                                            DistributionLifecycleState.Registered);
        LifecycleAction second = Util.action(UUID.randomUUID(), "second", DistributionLifecycleState.Unregistered,
                                             DistributionLifecycleState.Registered);

        try (DistributionLifecycleStateStore store = AppDistributionLifecycleStoreFile.builder()
                                                                                      .app(APP_ID)
                                                                                      .stateFile(stateFile)
                                                                                      .build()) {
            for (LifecycleAction action : List.of(first, second)) {
                store.add(action);
                store.add(APP_ID, Util.ack(action.getEventId(), action.getDistributionId(), ApplicationState.Requested));
                store.add(APP_ID, Util.ack(action.getEventId(), action.getDistributionId(), ApplicationState.Failed));
            }

            // When
            try (DistributionLifecycleTracker tracker = createTracker(store, listener)) {
                // Then
                Util.verifyApplicationState(store, first.getEventId(), APP_ID, ApplicationState.Completed);
                Util.verifyApplicationState(store, second.getEventId(), APP_ID, ApplicationState.Completed);
                Thread.sleep(listenerMillis + 2_000L);
                Assert.assertEquals(retried.stream().sorted().toList(),
                                    List.of(first.getEventId(), second.getEventId()).stream().sorted().toList());
                Assert.assertEquals(tracker.getTrackerState(), TrackerState.RUNNING);
                Assert.assertTrue(tracker.isRunning());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Assert.fail("Interrupted");
            }
        } finally {
            Files.deleteIfExists(stateFile.toPath());
        }
    }

    // No DLQ is configured so that any rejected acknowledgement stops the tracker, failing the test
    private DistributionLifecycleTracker createTracker(DistributionLifecycleStateStore store,
                                                       DistributionLifecycleListener listener) {
        KafkaSink<LazyUUID, LazyEnvelope> sink = KafkaSink.<LazyUUID, LazyEnvelope>create()
                                                          .bootstrapServers(this.kafka.getBootstrapServers())
                                                          .topic(KafkaTestCluster.DEFAULT_TOPIC)
                                                          .producerConfig(this.kafka.getClientProperties())
                                                          .noAsync()
                                                          .noLinger()
                                                          .keySerializer(LazyUUIDSerializer.class)
                                                          .valueSerializer(LazyEnvelopeSerializer.class)
                                                          .build();
        return DistributionLifecycleTracker.builder()
                                           .eventSource(KafkaEventSource.<LazyUUID, LazyEnvelope>create()
                                                                        .bootstrapServers(
                                                                                this.kafka.getBootstrapServers())
                                                                        .topic(KafkaTestCluster.DEFAULT_TOPIC)
                                                                        .consumerGroup("retries-" + UUID.randomUUID())
                                                                        .consumerConfig(
                                                                                this.kafka.getClientProperties())
                                                                        .keyDeserializer(LazyUUIDDeserializer.class)
                                                                        .valueDeserializer(
                                                                                LazyEnvelopeDeserializer.class)
                                                                        .fromBeginning()
                                                                        .commitOnProcessed()
                                                                        .build())
                                           .stateStore(store)
                                           .listeners(List.of(AcknowledgingListener.builder()
                                                                                   .application(APP_ID)
                                                                                   .version("1.2.3")
                                                                                   .listener(listener)
                                                                                   .sink(sink)
                                                                                   .stateStore(store)
                                                                                   .build()))
                                           .listenerThreads(1)
                                           .application(APP_ID)
                                           .trackerStartupTimeout(Duration.ofSeconds(15))
                                           .build();
    }
}
