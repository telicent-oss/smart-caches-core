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
import io.telicent.smart.cache.distribution.lifecycle.LifecycleEventRejectedException;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.observability.LibraryVersion;
import io.telicent.smart.cache.observability.TelicentMetrics;
import io.telicent.smart.cache.payloads.Envelope;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.payloads.Metadata;
import io.telicent.smart.cache.projectors.Projector;
import io.telicent.smart.cache.projectors.Sink;
import io.telicent.smart.cache.projectors.driver.StallAwareProjector;
import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.sources.EventHeader;
import io.telicent.smart.cache.sources.Header;
import io.telicent.smart.cache.sources.TelicentHeaders;
import io.telicent.smart.cache.sources.kafka.KafkaEvent;
import io.telicent.smart.cache.sources.memory.SimpleEvent;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.function.BooleanSupplier;

@Builder
// java:S2143 - java.util.Date is the Jackson-serialised wire type for this model; changing it would alter the JSON format
public class DistributionLifecycleProjector
        implements Projector<Event<LazyUUID, LazyEnvelope>, Event<LazyUUID, LazyEnvelope>>,
                   StallAwareProjector<Event<LazyUUID, LazyEnvelope>, Event<LazyUUID, LazyEnvelope>> {

    private static final Logger LOGGER = LoggerFactory.getLogger(DistributionLifecycleProjector.class);
    private static final LongCounter QUARANTINE_COUNTER = TelicentMetrics.getMeter("distribution-lifecycle")
                                                                        .counterBuilder("distribution.lifecycle.quarantined")
                                                                        .setDescription("Lifecycle records successfully written to a dead letter queue")
                                                                        .build();

    @NonNull
    private final DistributionLifecycleStateStore store;
    @NonNull
    private final String application;
    private final Sink<Event<LazyUUID, LazyEnvelope>> dlq;
    @Getter
    private volatile boolean caughtUp;
    @Builder.Default
    private final BooleanSupplier startupReady = () -> true;
    /**
     * Failed events we've re-triggered but not yet seen the application respond to.  Acknowledgements only update the
     * state store once they've been read back from the event source, so until then the event still appears to be failed
     * and must not be re-triggered again.  Only used by one thread at a time, the tracker hands over to the projection
     * thread when it starts the projection.
     */
    private final Set<UUID> awaitingResponse = new HashSet<>();

    @Override
    public void idle(Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        // Unlike stalled(), idle() runs after every empty poll, including while Kafka is joining its group.
        if (!this.caughtUp && this.startupReady.getAsBoolean()) {
            // Only now are the application states up to date, so do the check that stalled() skipped
            retriggerFailedEvents(sink);
            this.caughtUp = true;
        }
    }

    @Override
    public void project(Event<LazyUUID, LazyEnvelope> event, Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        try {
            sink.send(event);
        } catch (LifecycleEventRejectedException e) {
            quarantine(event, e);
        }
        // Checked after every event, as by the next stall the application may have retried, and failed, again
        this.awaitingResponse.removeIf(id -> !hasFailed(id));
    }

    private boolean hasFailed(UUID eventId) {
        return this.store.getApplicationState(eventId, this.application) == ApplicationState.Failed;
    }

    /**
     * Re-triggers the given action, if our application reported it as failed then it won't be re-triggered again until
     * the application has responded
     *
     * @param action      Action to re-trigger
     * @param generatedBy Component that is re-triggering the action
     * @param sink        Destination sink
     */
    void retrigger(LifecycleAction action, String generatedBy, Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        // NB - In order to push this back into the sink and re-trigger listeners we have to re-wrap it into an Envelope
        //      We inject fresh metadata into the envelope as generally the consumer only cares about the body
        //      representing the action and not the surrounding metadata
        LazyEnvelope envelope = LazyEnvelope.of(
                Envelope.create()
                        .id(UUID.randomUUID())
                        .metadata(Metadata.create()
                                          .generatedAt(Date.from(Instant.now()))
                                          .generatedBy(generatedBy)
                                          .generatorVersion(LibraryVersion.get("distribution-lifecycle"))
                                          .documentFormat(LifecycleAction.DOCUMENT_FORMAT)
                                          .build())
                        .bodyFrom(action)
                        .build());
        if (hasFailed(action.getEventId())) {
            this.awaitingResponse.add(action.getEventId());
        }
        this.project(new SimpleEvent<>(Collections.emptyList(), LazyUUID.of(action.getEventId()), envelope), sink);
    }

    private void quarantine(Event<LazyUUID, LazyEnvelope> event, LifecycleEventRejectedException rejection) {
        String reason = rejection.toString();
        Stream<EventHeader> headers = Stream.of(new Header(TelicentHeaders.DEAD_LETTER_REASON, reason),
                                                new Header(TelicentHeaders.DEAD_LETTER_EXCEPTION_CLASS,
                                                           rejection.getClass().getName()),
                                                new Header(TelicentHeaders.EXEC_PATH, this.application));
        if (event instanceof KafkaEvent<LazyUUID, LazyEnvelope> kafkaEvent) {
            ConsumerRecord<LazyUUID, LazyEnvelope> consumerRecord = kafkaEvent.getConsumerRecord();
            headers = Stream.concat(headers, Stream.of(
                    new Header(TelicentHeaders.DEAD_LETTER_SOURCE_TOPIC, consumerRecord.topic()),
                    new Header(TelicentHeaders.DEAD_LETTER_SOURCE_PARTITION, Integer.toString(consumerRecord.partition())),
                    new Header(TelicentHeaders.DEAD_LETTER_SOURCE_OFFSET, Long.toString(consumerRecord.offset()))));
        }

        if (this.dlq == null) {
            LOGGER.error("Cannot quarantine lifecycle event {} for application {} because no lifecycle DLQ is configured: {}",
                         event.key(), this.application, reason, rejection);
            throw new IllegalStateException("Cannot quarantine rejected lifecycle event because no DLQ is configured",
                                            rejection);
        }

        try {
            this.dlq.send(event.addHeaders(headers));
            QUARANTINE_COUNTER.add(1, Attributes.of(AttributeKey.stringKey("application"), this.application));
            LOGGER.error("Quarantined lifecycle event {} for application {}: {}", event.key(), this.application,
                         reason, rejection);
        } catch (RuntimeException dlqFailure) {
            LOGGER.error("Failed to quarantine lifecycle event {} for application {}; leaving it uncommitted", event.key(),
                         this.application, dlqFailure);
            throw new IllegalStateException("Failed to quarantine rejected lifecycle event", dlqFailure);
        }
    }

    @Override
    public void stalled(Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        if (this.caughtUp) {
            retriggerFailedEvents(sink);
        } else {
            // Application states may be out of date until we've caught up, at which point idle() does this check
            idle(sink);
        }
    }

    /**
     * Re-triggers any active events that our application has reported as failed, and isn't already retrying
     *
     * @param sink Destination sink
     */
    private void retriggerFailedEvents(Sink<Event<LazyUUID, LazyEnvelope>> sink) {
        for (LifecycleAction action : this.store.activeEvents()) {
            if (hasFailed(action.getEventId()) && !this.awaitingResponse.contains(action.getEventId())) {
                LOGGER.info("Re-triggering lifecycle event {} for distribution {} due to application reported failure",
                            action.getEventId(), action.getDistributionId());
                retrigger(action, "distribution-lifecycle-projector", sink);
            }
        }
    }
}
