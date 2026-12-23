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
package io.telicent.smart.cache.distribution.lifecycle.config;

import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.AcknowledgingListener;
import io.telicent.smart.cache.distribution.lifecycle.events.listeners.DistributionLifecycleListener;
import io.telicent.smart.cache.distribution.lifecycle.sinks.DistributionAcceptanceSink;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.distribution.lifecycle.store.apps.AppDistributionLifecycleStoreFile;
import io.telicent.smart.cache.distribution.lifecycle.tracker.DistributionLifecycleTracker;
import io.telicent.smart.cache.payloads.LazyEnvelope;
import io.telicent.smart.cache.payloads.LazyUUID;
import io.telicent.smart.cache.sources.EventSource;
import io.telicent.smart.cache.sources.kafka.KafkaEventSource;
import io.telicent.smart.cache.sources.kafka.TopicExistenceChecker;
import io.telicent.smart.cache.sources.kafka.config.KafkaConfiguration;
import io.telicent.smart.cache.sources.kafka.policies.KafkaReadPolicies;
import io.telicent.smart.cache.sources.kafka.policies.KafkaReadPolicy;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyEnvelopeSerializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDDeserializer;
import io.telicent.smart.cache.sources.kafka.serializers.LazyUUIDSerializer;
import io.telicent.smart.cache.sources.kafka.sinks.KafkaSink;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import org.apache.kafka.clients.admin.DescribeTopicsResult;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.Uuid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Provides the configuration variables and helper methods shared by the components that produce and consume
 * distribution lifecycle state.  This is the starting point for services that need to support configurable distribution
 * lifecycle.
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class DistributionLifecycleConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(DistributionLifecycleConfiguration.class);

    /**
     * The default distribution lifecycle topic
     */
    public static final String DEFAULT_LIFECYCLE_TOPIC = "distribution-lifecycle";
    /**
     * The default distribution lifecycle DLQ topic
     */
    public static final String DEFAULT_LIFECYCLE_DLQ_TOPIC = "distribution-lifecycle.dlq";

    /**
     * Environment variable controlling whether distribution lifecycle processing is enabled.
     *
     * @see #isEnabled()
     */
    public static final String DISTRIBUTION_LIFECYCLE_ENABLED = "DISTRIBUTION_LIFECYCLE_ENABLED";

    /**
     * Environment variable specifying the file used to persist/read distribution lifecycle tracking state.
     */
    public static final String DISTRIBUTION_LIFECYCLE_STATE_FILE = "DISTRIBUTION_LIFECYCLE_STATE_FILE";

    /**
     * Environment variable specifying the number of threads used to dispatch distribution lifecycle events to
     * listeners.  Default is {@value #DEFAULT_LISTENER_THREADS}.
     */
    public static final String DISTRIBUTION_LIFECYCLE_LISTENER_THREADS = "DISTRIBUTION_LIFECYCLE_LISTENER_THREADS";

    /**
     * Environment variable specifying the startup timeout used by
     * {@link #createTracker(KafkaConfiguration, String, DistributionLifecycleStateStore, int, List)} to control
     * the maximum total time for source validation, connection and catch-up. Startup returns as soon as the tracker
     * is ready, and fails if it exits or cannot catch up within this limit. Default is
     * {@link #DEFAULT_STARTUP_TIMEOUT}.
     */
    public static final String DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT = "DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT";

    /**
     * Default number of listener threads used to dispatch distribution lifecycle events if not explicitly configured.
     */
    public static final int DEFAULT_LISTENER_THREADS = 1;
    /**
     * Default startup timeout used by
     * {@link #createTracker(KafkaConfiguration, String, DistributionLifecycleStateStore, int, List)}, see
     * {@link #DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT} for more information.  The default value is currently 15
     * seconds.
     */
    public static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(15);

    /**
     * Environment variable controlling whether data for unregistered distributions is rejected (default {@code true})
     *
     * @see #acceptanceSinkBuilder(DistributionLifecycleStateStore)
     */
    public static final String REJECT_UNREGISTERED = "DISTRIBUTION_REJECT_UNREGISTERED";
    /**
     * Environment variable giving the grace period, as an ISO-8601 duration, for an unregistered distribution's
     * registration to reach the lifecycle state store (default
     * {@link DistributionAcceptanceSink#DEFAULT_UNREGISTERED_GRACE_PERIOD})
     *
     * @see #acceptanceSinkBuilder(DistributionLifecycleStateStore)
     */
    public static final String UNREGISTERED_GRACE_PERIOD = "DISTRIBUTION_UNREGISTERED_GRACE_PERIOD";
    /**
     * Environment variable giving the grace period, as an ISO-8601 duration, for an unregistered distribution's
     * registration to reach the lifecycle state store (default
     * {@link DistributionAcceptanceSink#DEFAULT_UNREGISTERED_RECHECK_INTERVAL})
     *
     * @see #acceptanceSinkBuilder(DistributionLifecycleStateStore)
     */
    public static final String UNREGISTERED_GRACE_CHECK_INTERVAL = "DISTRIBUTION_UNREGISTERED_GRACE_CHECK_INTERVAL";

    /**
     * Resolves whether distribution lifecycle processing is enabled.
     * <p>
     * For now this defaults to {@code false}, once sufficiently validated this feature will be updated to default to
     * {@code true}.
     * </p>
     *
     * @return True if enabled, false otherwise
     */
    public static boolean isEnabled() {
        return Configurator.get(new String[] { DISTRIBUTION_LIFECYCLE_ENABLED }, Boolean::parseBoolean, false);
    }

    /**
     * Resolves the configured distribution lifecycle listener thread count.
     *
     * @return Listener thread count, will be {@link #DEFAULT_LISTENER_THREADS} it not configured or invalid
     * configuration
     */
    public static int resolveListenerThreads() {
        return Configurator.get(new String[] { DISTRIBUTION_LIFECYCLE_LISTENER_THREADS }, Integer::parseInt,
                                DEFAULT_LISTENER_THREADS);
    }

    /**
     * Resolves the distribution lifecycle state file.
     * <p>
     * This <strong>MUST</strong> be explicitly configured as while we could generate a default location in practise we
     * have no guarantee that the default location would be persistent.  If the location isn't persistent then the
     * applications view of distribution lifecycle states and the event driven view will get out of sync.  Thus, we
     * won't be able to reliably enforce distribution lifecycle.  Therefore, other methods like
     * {@link #createStateStore(String)} which call this method <strong>MUST</strong> throw errors upwards and/or refuse
     * to start applications when this isn't configured when it should be.
     * </p>
     *
     * @return State file, or {@code null} if no relevant configuration
     */
    public static File resolveStateFile() {
        return Configurator.get(new String[] { DISTRIBUTION_LIFECYCLE_STATE_FILE }, File::new, null);
    }

    /**
     * Attempts to create a distribution lifecycle state store based on available configuration, may return {@code null}
     * if this feature is disabled (see {@link #isEnabled()}).
     *
     * @param application Application ID
     * @return Distribution Lifecycle State Store, or {@code null} if feature disabled
     * @throws IllegalStateException If sufficient configuration is present to attempt state store creation but the
     *                               creation fails
     */
    public static DistributionLifecycleStateStore createStateStore(String application) {
        boolean enabled = DistributionLifecycleConfiguration.isEnabled();
        if (!enabled) {
            LOGGER.info(
                    "Distribution lifecycle is disabled ({}=false), service will not react to any distribution events",
                    DistributionLifecycleConfiguration.DISTRIBUTION_LIFECYCLE_ENABLED);
            return null;
        }

        try {
            File stateFile = DistributionLifecycleConfiguration.resolveStateFile();
            if (stateFile == null) {
                throw new IllegalStateException(String.format("Missing configuration %s",
                                                              DistributionLifecycleConfiguration.DISTRIBUTION_LIFECYCLE_STATE_FILE));
            }
            return AppDistributionLifecycleStoreFile.builder().app(application).stateFile(stateFile).build();
        } catch (Throwable t) {
            LOGGER.warn(
                    "Unable to create the Distribution Lifecycle State Store - {} - service will refuse to start as a result",
                    t.getMessage());
            throw new IllegalStateException("Failed to create distribution lifecycle state store: " + t.getMessage(),
                                            t);
        }
    }

    /**
     * Attempts to create an {@link AcknowledgingListener} wrapped around the given listener
     *
     * @param kafkaConfig Kafka Configuration
     * @param application Application ID
     * @param appVersion  Application Version
     * @param stateStore  State Store
     * @param listener    Lifecycle Listener
     * @return Acknowledging listener, or {@code null} if distribution lifecycle feature disabled as reported by
     * {@link #isEnabled()}
     * @throws NullPointerException     If any required argument is {@code null}
     * @throws IllegalArgumentException If any provided argument is invalid
     */
    public static AcknowledgingListener createAcknowledgingListener(KafkaConfiguration kafkaConfig, String application,
                                                                    String appVersion,
                                                                    DistributionLifecycleStateStore stateStore,
                                                                    DistributionLifecycleListener listener) {
        if (!isEnabled()) {
            return null;
        }

        Objects.requireNonNull(kafkaConfig, "Kafka Configuration cannot be null");
        return AcknowledgingListener.builder()
                                    .sink(kafkaConfig.outputBuilder(LazyUUIDSerializer.class,
                                                                    LazyEnvelopeSerializer.class)
                                                     .async()
                                                     .lingerMs(50)
                                                     .build())
                                    .application(application)
                                    .version(appVersion)
                                    .listener(listener)
                                    .stateStore(stateStore)
                                    .build();
    }

    /**
     * Attempts to create a {@link DistributionLifecycleTracker}
     * <p>
     * The application is responsible for installing this as the singleton via
     * {@link
     * io.telicent.smart.cache.distribution.lifecycle.tracker.DistributionLifecycleTrackerRegistry#setInstance(DistributionLifecycleTracker)}
     * if that's appropriate to the application.
     * </p>
     *
     * @param kafkaConfig     Kafka Configuration
     * @param application     Application ID
     * @param stateStore      State Store
     * @param listenerThreads Listener Threads
     * @param listeners       Lifecycle listeners
     * @return Tracker, or {@code null} if distribution lifecycle feature disabled as reported by {@link #isEnabled()}
     * @throws NullPointerException     If any required argument is {@code null}
     * @throws IllegalArgumentException If any provided argument is invalid
     * @throws IllegalStateException    If the tracker cannot be created for any reason
     */
    public static DistributionLifecycleTracker createTracker(KafkaConfiguration kafkaConfig, String application,
                                                             DistributionLifecycleStateStore stateStore,
                                                             int listenerThreads,
                                                             List<DistributionLifecycleListener> listeners) {
        if (!DistributionLifecycleConfiguration.isEnabled()) {
            return null;
        }

        Objects.requireNonNull(stateStore, "State store cannot be null");
        Objects.requireNonNull(kafkaConfig, "Kafka Configuration cannot be null");

        // Reconcile the state store source identity with the event source identity, if they differ then we clear the
        // state store and reload from the new event source
        boolean emptyStateStore = stateStore.isEmpty();
        KafkaEventSource<LazyUUID, LazyEnvelope> source = createKafkaSource(kafkaConfig, stateStore);
        Duration trackerStartupTimeout = resolveTrackerStartupTimeout();
        long startupDeadline = System.nanoTime() + trackerStartupTimeout.toNanos();
        String currentSourceId = determineSourceIdentity(source, trackerStartupTimeout);
        String recordedSourceId = stateStore.getSourceIdentity();
        if (recordedSourceId != null) {
            if (!Objects.equals(currentSourceId, recordedSourceId)) {
                LOGGER.warn(
                        "Distribution Lifecycle event source has changed, state store recorded identity '{}' does not match provided event source identity '{}', discarding conflicting state and replaying events",
                        recordedSourceId, currentSourceId);
                stateStore.clear();
                stateStore.setSourceIdentity(currentSourceId);
                // If the state store was not empty prior to us having cleared it then we MUST now close and recreate
                // our event source with a different read policy to ensure we re-read the lifecycle events from the
                // beginning
                if (!emptyStateStore) {
                    source.close();
                    source = createKafkaSource(kafkaConfig, stateStore);
                }
            }
        } else {
            LOGGER.info("State store had not previously recorded source identity '{}'", currentSourceId);
            stateStore.setSourceIdentity(currentSourceId);
        }

        // The time spent above counts towards the startup timeout, so the tracker only gets what is left of it
        // NB - Must not pass on a zero/negative timeout as the tracker would replace it with its default timeout
        Duration remainingTimeout =
                Duration.ofNanos(startupDeadline - System.nanoTime()).truncatedTo(ChronoUnit.MILLIS);
        if (remainingTimeout.isZero() || remainingTimeout.isNegative()) {
            source.close();
            throw new IllegalStateException(
                    "Distribution Lifecycle startup timeout of " + trackerStartupTimeout + " elapsed while determining the event source identity");
        }

        KafkaSink<LazyUUID, LazyEnvelope> dlq = null;
        if (kafkaConfig.isValidForDlq()) {
            //@formatter:off
            dlq = kafkaConfig.dlqBuilder(LazyUUIDSerializer.class, LazyEnvelopeSerializer.class)
                             .noAsync()
                             .noLinger()
                             .build();
            //@formatter:on
        }
        return DistributionLifecycleTracker.builder()
                                           .application(application)
                                           .eventSource(source)
                                           .dlq(dlq)
                                           .listenerThreads(listenerThreads)
                                           .listeners(listeners)
                                           .stateStore(stateStore)
                                           .pollTimeout(Duration.ofSeconds(5))
                                           .trackerStartupTimeout(remainingTimeout)
                                           .build();
    }

    /**
     * Creates a Kafka event source from the given Kafka configuration
     *
     * @param kafkaConfig Kafka Configuration
     * @param stateStore  State store, used to determine what Kafka {@link KafkaReadPolicy} applies
     * @return Kafka event source
     */
    private static KafkaEventSource<LazyUUID, LazyEnvelope> createKafkaSource(KafkaConfiguration kafkaConfig,
                                                                              DistributionLifecycleStateStore stateStore) {

        return kafkaConfig.inputBuilder(LazyUUIDDeserializer.class, LazyEnvelopeDeserializer.class)
                          .readPolicy(DistributionLifecycleConfiguration.resolveReadPolicy(stateStore))
                          .commitOnProcessed()
                          .build();
    }

    /**
     * Resolves the Kafka read policy that should be used to read the distribution lifecycle topic based upon the
     * current contents of the state store
     * <p>
     * If no state store is supplied, or the supplied store is empty per
     * {@link DistributionLifecycleStateStore#isEmpty()}, then {@link KafkaReadPolicies#fromBeginning()} is used so that
     * the application rebuilds its state store from the full history of the topic.  This is necessary because an
     * application may have previously read and committed offsets for the topic while subsequently losing its state
     * store, e.g. an environment that wipes service storage but does not also wipe Kafka.  Were we to resume from the
     * committed offsets in that scenario the application would start with an empty state store, read no lifecycle
     * events, and thus be entirely unaware of previously registered distributions.
     * </p>
     * <p>
     * Otherwise {@link KafkaReadPolicies#fromEarliest()} is used so that the application resumes from its previously
     * committed offsets, only reading from the start of the topic when it has not read it before.
     * </p>
     *
     * @param stateStore State store, may be {@code null}
     * @param <TKey>     Key type
     * @param <TValue>   Value type
     * @return Kafka read policy
     * @throws IllegalStateException Thrown if the supplied state store is closed
     */
    @SuppressWarnings("java:S119")
    public static <TKey, TValue> KafkaReadPolicy<TKey, TValue> resolveReadPolicy(
            DistributionLifecycleStateStore stateStore) {
        if (stateStore == null || stateStore.isEmpty()) {
            LOGGER.info(
                    "Distribution Lifecycle State Store is empty, reading the distribution lifecycle topic from the beginning so the state store is rebuilt");
            return KafkaReadPolicies.fromBeginning();
        }

        LOGGER.info(
                "Distribution Lifecycle State Store is populated, reading the distribution lifecycle topic from the earliest unread event");
        return KafkaReadPolicies.fromEarliest();
    }

    /**
     * Resolves the tracker startup timeout configuration
     *
     * @return Tracker startup timeout, or {@link #DEFAULT_STARTUP_TIMEOUT} if not explicitly configured
     */
    public static Duration resolveTrackerStartupTimeout() {
        Duration timeout = Configurator.get(new String[] { DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT }, Duration::parse,
                                            DEFAULT_STARTUP_TIMEOUT);
        if (timeout.isNegative() || timeout.isZero()) {
            return DEFAULT_STARTUP_TIMEOUT;
        } else {
            return timeout;
        }
    }

    /**
     * Given an event source determines an identity for it to use with
     * {@link DistributionLifecycleStateStore#getSourceIdentity()}/{@link
     * DistributionLifecycleStateStore#setSourceIdentity(String)}.
     * <p>
     * For Kafka sources the identity is based upon the internal Kafka Topic IDs, these allow us to detect when a topic
     * has been dropped and recreated and react accordingly.  If we cannot obtain this information from Kafka then an
     * {@link IllegalStateException} will be thrown.
     * </p>
     *
     * @param eventSource Event source
     * @param timeout     Maximum time to spend determining source identity
     * @return Source identity
     * @throws NullPointerException  Thrown if the given event source is {@code null}
     * @throws IllegalStateException Thrown if the given timeout is bad.  Or if a Kafka event source is provided, and
     *                               we're unable to determine the source identity for the configured Kafka topics
     */
    public static String determineSourceIdentity(EventSource<LazyUUID, LazyEnvelope> eventSource, Duration timeout) {
        Objects.requireNonNull(eventSource, "Event Source cannot be null");
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalStateException("Cannot determine event source identity within the given timeout");
        }

        if (eventSource instanceof KafkaEventSource<LazyUUID, LazyEnvelope> kafkaSource) {
            Duration kafkaTimeout = timeout.dividedBy(2);
            TopicExistenceChecker checker = kafkaSource.getTopicExistenceChecker();
            if (checker.allTopicsExist(kafkaTimeout)) {
                if (checker.getAdminClient() == null) {
                    throw new IllegalStateException(
                            "Cannot determine Kafka source identity as no Kafka Admin client available for describing topics");
                }
                try {
                    DescribeTopicsResult topics = checker.getAdminClient().describeTopics(kafkaSource.getTopics());
                    Map<String, TopicDescription> descriptions =
                            topics.allTopicNames().get(kafkaTimeout.toMillis(), TimeUnit.MILLISECONDS);
                    return descriptions.values()
                                       .stream()
                                       .sorted(Comparator.comparing(TopicDescription::name))
                                       .map(TopicDescription::topicId)
                                       .map(Uuid::toString)
                                       .collect(Collectors.joining(","));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while determining Kafka source identity");
                } catch (Exception e) {
                    throw new IllegalStateException("Failed to determine Kafka source identity", e);
                }
            } else {
                throw new IllegalStateException(
                        "Cannot determine Kafka source identity as some configured topics do not exist");
            }
        }
        return eventSource.toString();
    }

    /**
     * Creates a builder for a {@link DistributionAcceptanceSink} respecting various configuration settings
     *
     * @param <TKey>   Key type
     * @param <TValue> Value type
     * @return Builder for an acceptance sink
     * @see #UNREGISTERED_GRACE_PERIOD
     * @see #REJECT_UNREGISTERED
     */
    public static <TKey, TValue> DistributionAcceptanceSink.Builder<TKey, TValue> acceptanceSinkBuilder(
            DistributionLifecycleStateStore stateStore) {
        boolean reject = Configurator.get(new String[] { REJECT_UNREGISTERED }, Boolean::parseBoolean, true);
        Duration grace =
                Configurator.get(new String[] { UNREGISTERED_GRACE_PERIOD }, Duration::parse,
                                 DistributionAcceptanceSink.DEFAULT_UNREGISTERED_GRACE_PERIOD);
        Duration checkInterval = Configurator.get(new String[] { UNREGISTERED_GRACE_CHECK_INTERVAL }, Duration::parse,
                                                  DistributionAcceptanceSink.DEFAULT_UNREGISTERED_RECHECK_INTERVAL);
        DistributionAcceptanceSink.Builder<TKey, TValue> builder =
                DistributionAcceptanceSink.<TKey, TValue>create()
                                          .stateStore(stateStore)
                                          .unregisteredGracePeriod(grace, checkInterval);
        return reject ? builder.rejectUnregistered() : builder.acceptUnregistered();
    }
}
