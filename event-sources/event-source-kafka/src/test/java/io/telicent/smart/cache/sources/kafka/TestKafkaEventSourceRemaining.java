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
package io.telicent.smart.cache.sources.kafka;

import io.telicent.smart.cache.sources.Event;
import io.telicent.smart.cache.sources.kafka.policies.KafkaReadPolicies;
import io.telicent.smart.cache.sources.kafka.policies.KafkaReadPolicy;
import io.telicent.smart.cache.sources.memory.SimpleEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@link KafkaEventSource#remaining()} is asked for once for every event a projector takes from the buffer, so it must
 * be cheap.  It is the lag Kafka reported after the last poll (or move of the consumer's position) plus what is
 * buffered: the buffered count is exact at every event, and the lag is worked out again after everything that polls or
 * moves the consumer, but events produced while the buffer is being drained are only counted after the next poll.
 */
public class TestKafkaEventSourceRemaining {

    private static final Duration POLL = Duration.ofMillis(50);
    private static final TopicPartition PARTITION = new TopicPartition(TestKafkaEventSource.TEST_TOPIC, 0);

    private MockKafkaEventSource<Integer, String> sourceToClose;
    private KafkaReadPolicy<Integer, String> policy;

    @AfterMethod
    public void cleanup() {
        if (this.sourceToClose != null) {
            this.sourceToClose.close();
        }
    }

    private MockKafkaEventSource<Integer, String> createSource(int events) {
        return createSource(Set.of(TestKafkaEventSource.TEST_TOPIC), events);
    }

    private MockKafkaEventSource<Integer, String> createSource(Set<String> topics, int events) {
        List<Event<Integer, String>> data = new ArrayList<>();
        for (int i = 0; i < events; i++) {
            data.add(new SimpleEvent<>(Collections.emptyList(), i, "event-" + i));
        }
        this.policy = Mockito.spy(KafkaReadPolicies.<Integer, String>fromBeginning());
        this.sourceToClose = new MockKafkaEventSource<>(TestKafkaEventSource.DEFAULT_BOOTSTRAP_SERVERS,
                                                        topics,
                                                        TestKafkaEventSource.TEST_GROUP,
                                                        StringSerializer.class.getCanonicalName(),
                                                        StringSerializer.class.getCanonicalName(), 100, this.policy,
                                                        false, true, data);
        return this.sourceToClose;
    }

    /**
     * Takes the next event, allowing for polls that return nothing while the consumer is being assigned its partition
     */
    private static void take(MockKafkaEventSource<Integer, String> source) {
        for (int attempt = 0; attempt < 10; attempt++) {
            if (source.poll(POLL) != null) {
                return;
            }
        }
        Assert.fail("No event was delivered");
    }

    /**
     * What {@code remaining()} is defined as, read straight from the consumer
     */
    private static long expected(MockKafkaEventSource<Integer, String> source, int buffered) {
        MockConsumer<Integer, String> consumer = source.getMockConsumer();
        return consumer.currentLag(PARTITION).orElseThrow() + buffered;
    }

    @Test
    public void givenBufferedEvents_whenPolling_thenAssignmentSnapshotDoesNotWaitForAnEmptyPoll() {
        MockKafkaEventSource<Integer, String> source = createSource(3);
        Assert.assertFalse(source.hadPartitionsAssigned());
        take(source);
        Assert.assertFalse(source.getMockConsumer().assignment().isEmpty());
        Assert.assertEquals(source.remaining(), Long.valueOf(2));
        Assert.assertTrue(source.hadPartitionsAssigned(), "Assignment must be visible before any readiness check");
    }

    @Test
    public void givenPartiallyKnownZeroLag_whenCheckingCatchUp_thenWaitsForEveryTopic() {
        String other = TestKafkaEventSource.TEST_TOPIC + "-other";
        MockKafkaEventSource<Integer, String> source = createSource(Set.of(TestKafkaEventSource.TEST_TOPIC, other), 0);
        Mockito.doReturn(0L).when(this.policy).currentLag(TestKafkaEventSource.TEST_TOPIC);
        Mockito.doReturn(null).when(this.policy).currentLag(other);
        Assert.assertNull(source.poll(POLL));
        Assert.assertEquals(source.remaining(), Long.valueOf(0));
        Assert.assertFalse(source.isCaughtUp(), "A partial zero must not count as caught up");
        Mockito.doReturn(0L).when(this.policy).currentLag(other);
        Assert.assertTrue(source.isCaughtUp());
    }

    @Test
    public void givenBufferedEvents_whenAskingRemainingAfterEachEvent_thenItIsRight_andLagIsWorkedOutOncePerFill() {
        // Given
        int total = 50;
        MockKafkaEventSource<Integer, String> source = createSource(total);

        // When and Then
        for (int taken = 1; taken <= total; taken++) {
            take(source);
            Assert.assertEquals(source.remaining(), Long.valueOf(expected(source, total - taken)));
            Assert.assertEquals(source.remaining(), Long.valueOf(total - taken));
        }
        // One fill of the buffer, one calculation of the lag, however many events were delivered from it
        Mockito.verify(this.policy, Mockito.times(1)).currentLag(TestKafkaEventSource.TEST_TOPIC);
    }

    @Test
    public void givenExhaustedBuffer_whenMoreEventsArrive_thenRemainingReflectsThemAfterTheNextFill() {
        // Given
        MockKafkaEventSource<Integer, String> source = createSource(10);
        for (int i = 0; i < 10; i++) {
            take(source);
        }
        Assert.assertEquals(source.remaining(), Long.valueOf(0));

        // When
        MockConsumer<Integer, String> consumer = source.getMockConsumer();
        consumer.updateEndOffsets(Map.of(PARTITION, 15L));
        for (int offset = 10; offset < 15; offset++) {
            consumer.addRecord(new ConsumerRecord<>(PARTITION.topic(), PARTITION.partition(), offset, offset,
                                                    "event-" + offset));
        }

        // Then
        for (int taken = 1; taken <= 5; taken++) {
            take(source);
            Assert.assertEquals(source.remaining(), Long.valueOf(expected(source, 5 - taken)));
            Assert.assertEquals(source.remaining(), Long.valueOf(5 - taken));
        }
    }

    @Test
    public void givenBufferedEvents_whenMoreEventsArriveWhileDraining_thenLagIsASnapshotUntilTheNextPoll() {
        // Given: a fill of 10 events, one delivered, so the lag has been worked out
        MockKafkaEventSource<Integer, String> source = createSource(10);
        take(source);
        Assert.assertEquals(source.remaining(), Long.valueOf(9));

        // When: 5 more events are produced while the buffer is still being drained
        MockConsumer<Integer, String> consumer = source.getMockConsumer();
        consumer.updateEndOffsets(Map.of(PARTITION, 15L));
        for (int offset = 10; offset < 15; offset++) {
            consumer.addRecord(new ConsumerRecord<>(PARTITION.topic(), PARTITION.partition(), offset, offset,
                                                    "event-" + offset));
        }
        take(source);

        // Then: the consumer would now report them, but remaining() keeps the lag it took after the last poll, so it
        // counts only what is buffered.  This is a deliberate change: asking the broker for its end offsets for every
        // event delivered was most of the cost of reading topics of many small events.
        Assert.assertEquals(expected(source, 8), 13L);
        Assert.assertEquals(source.remaining(), Long.valueOf(8));

        // And: once the buffer is drained it reports 0 even though more events are waiting...
        for (int i = 0; i < 8; i++) {
            take(source);
        }
        Assert.assertEquals(source.remaining(), Long.valueOf(0));

        // ...until the next poll, after which they are counted again
        take(source);
        Assert.assertEquals(source.remaining(), Long.valueOf(expected(source, 4)));
        Assert.assertEquals(source.remaining(), Long.valueOf(4));
    }

    @Test
    public void givenATopicWhoseLagIsNotYetKnown_whenAskingRemaining_thenItIsAskedAgainRatherThanLeftOut() {
        // Given: two topics, one of which can't report its lag yet
        String other = TestKafkaEventSource.TEST_TOPIC + "-other";
        MockKafkaEventSource<Integer, String> source = createSource(Set.of(TestKafkaEventSource.TEST_TOPIC, other), 0);
        Mockito.doReturn(5L).when(this.policy).currentLag(TestKafkaEventSource.TEST_TOPIC);
        Mockito.doReturn(null).when(this.policy).currentLag(other);
        // Poll once so that this thread becomes the polling thread
        Assert.assertNull(source.poll(POLL));
        Assert.assertEquals(source.remaining(), Long.valueOf(5));

        // When: its lag becomes known
        Mockito.doReturn(3L).when(this.policy).currentLag(other);

        // Then: it is counted straight away, not only after the next poll
        Assert.assertEquals(source.remaining(), Long.valueOf(8));

        // And: once every topic has reported, the figure is kept
        Mockito.clearInvocations(this.policy);
        Assert.assertEquals(source.remaining(), Long.valueOf(8));
        Mockito.verify(this.policy, Mockito.never()).currentLag(Mockito.anyString());
    }

    @Test
    public void givenBufferedEvents_whenPausedAndResumed_thenRemainingIsRightThroughout() {
        // Given
        int total = 20;
        MockKafkaEventSource<Integer, String> source = createSource(total);
        for (int i = 0; i < 5; i++) {
            take(source);
        }
        Assert.assertEquals(source.remaining(), Long.valueOf(15));

        // When: pausing discards the buffer and moves the consumer back to the first event not delivered
        source.pause();
        Assert.assertNull(source.poll(POLL));

        // Then: nothing is buffered now, and Kafka's lag has grown by what was discarded
        Assert.assertEquals(source.remaining(), Long.valueOf(expected(source, 0)));
        Assert.assertEquals(source.remaining(), Long.valueOf(15));

        // When: the mock consumer does not hold on to records it has returned, so give it again what Kafka would
        // deliver again from the position the consumer was moved back to
        source.resume();
        for (int offset = 5; offset < total; offset++) {
            source.getMockConsumer()
                  .addRecord(new ConsumerRecord<>(PARTITION.topic(), PARTITION.partition(), offset, offset,
                                                  "event-" + offset));
        }

        // Then
        for (int taken = 1; taken <= 15; taken++) {
            take(source);
            Assert.assertEquals(source.remaining(), Long.valueOf(15 - taken));
        }
    }

    @Test
    public void givenReadEvents_whenOffsetsAreReset_thenRemainingIsWorkedOutAgain() {
        // Given
        int total = 20;
        MockKafkaEventSource<Integer, String> source = createSource(total);
        for (int i = 0; i < total; i++) {
            take(source);
        }
        Assert.assertEquals(source.remaining(), Long.valueOf(0));

        // When: on the polling thread, so the reset is applied at once
        source.resetOffsets(Map.of(PARTITION, 5L));

        // Then
        Assert.assertEquals(source.remaining(), Long.valueOf(expected(source, 0)));
        Assert.assertEquals(source.remaining(), Long.valueOf(15));
    }

    @Test
    public void givenPausedSource_whenAResetFromAnotherThreadWakesTheConsumerDuringTheLagLookup_thenRemainingDoesNotThrow_andTheResetIsApplied()
            throws InterruptedException {
        // Given: some events read, then delivery paused, as Smart Cache Graph does before restoring a backup
        int total = 20;
        MockKafkaEventSource<Integer, String> source = createSource(total);
        for (int i = 0; i < total; i++) {
            take(source);
        }
        source.pause();
        Assert.assertNull(source.poll(POLL));

        // When: the restore asks for the offsets to be reset from its own thread, so the reset is deferred to the
        // polling thread and the consumer is woken up to break it out of any poll() in progress...
        Thread restore = new Thread(() -> source.resetOffsets(Map.of(PARTITION, 5L)));
        restore.start();
        restore.join();
        // ...but the polling thread was not in poll(): it was asking the broker for the lag, which is where a real
        // KafkaConsumer throws the pending wakeup (seen in Graph: KafkaConsumer.endOffsets() from calculateLag())
        Mockito.doThrow(new WakeupException()).doCallRealMethod().when(this.policy)
               .currentLag(TestKafkaEventSource.TEST_TOPIC);

        // Then: remaining() must not throw, otherwise the ProjectorDriver calling it aborts and ingest stops for good
        source.remaining();

        // And: the deferred reset is still applied, so after resuming events are delivered again from offset 5
        Assert.assertNull(source.poll(POLL));
        source.resume();
        for (int offset = 5; offset < total; offset++) {
            source.getMockConsumer()
                  .addRecord(new ConsumerRecord<>(PARTITION.topic(), PARTITION.partition(), offset, offset,
                                                  "event-" + offset));
        }
        Event<Integer, String> next = null;
        for (int attempt = 0; attempt < 10 && next == null; attempt++) {
            next = source.poll(POLL);
        }
        Assert.assertNotNull(next, "No event delivered after the reset and resume");
        Assert.assertEquals(next.key(), Integer.valueOf(5));
        Assert.assertEquals(source.remaining(), Long.valueOf(total - 6));
    }
}
