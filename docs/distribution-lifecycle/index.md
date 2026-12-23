# Distribution Lifecycle

This module provides APIs for implementing distribution lifecycle aware services that react to distribution lifecycle
events.

## Core Concepts

Distributions have a [`DistributionLifecycleState`](#distributionlifecyclestate) that indicates whether they are
acceptable for processing, whether their data should be made visible to end users, and whether their data should be
removed from applications.  See the Javadoc on this `enum` for detailed descriptions of what each lifecycle state means.

State is synchronised across the Core Platform via a shared Kafka topic - by default named `distribution-lifecycle` -
that provides access to several different lifecycle event types which are wrapped within our generic
[`Envelope`](../event-sources/index.md#envelope) type.

When a distribution transitions between states a `LifecycleAction` event is published to the shared Kafka topic
indicating the state transition that occurred (see state diagrams below).  Applications also have `ApplicationState`
associated with each unique `LifecycleAction`.  These lifecycle aware applications publish a series of
`LifecycleAcknowledgement` events to the shared Kafka topic indicating their state with regards to applying each
received lifecycle action (again see state diagrams below).

The state transition rules are deliberately replay-tolerant:

- Self-transitions are legal so duplicate/replayed events are harmless.
- Forward-reachable catch-up transitions are legal so consumers can converge even if they miss intermediate updates.
- `Deleted` and `Completed` are terminal states apart from idempotent self-republish.

### `DistributionLifecycleState`

The following diagram shows the possible `DistributionLifecycleState`'s and the legal transitions between them.  Please
note that self transitions have been omitted from the diagram for clearer rendering.

```mermaid
flowchart LR
    Unregistered --> Registered
    Unregistered --> Active
    Unregistered --> Withdrawn
    Unregistered --> Deleted

    Registered --> Active
    Registered --> Withdrawn
    Registered --> Deleted

    Active --> Withdrawn
    Active --> Deleted

    Withdrawn --> Active
    Withdrawn --> Deleted
```

### `ApplicationState`

The following diagram shows the possible `ApplicationState`'s and the legal transitions between them.  Please note that
self transitions have been omitted from the diagram for clearer rendering.

```mermaid
flowchart LR
    Requested --> InProgress
    Requested --> Failed
    Requested --> Completed

    InProgress --> Failed
    InProgress --> Completed

    Failed --> InProgress
    Failed --> Completed
```

## State Stores

Lifecycle aware applications need to keep track of the states of different distributions in order to make decisions
about how distributions are processed and made accessible to end users.  The `DistributionLifecycleStateStore` interface
provides a common API for tracking and querying this information.

From an application perspective the state store is typically used in a read-only capacity from application code.  A
[`DistributionLifecycleTracker`](#lifecycle-tracker) is typically created to listen to the lifecycle events and that
handles all the updating of the state store for an application.

The most common methods an application might want to use are as follows:

- `getLifecycleStates()` which returns a `Map<String, DistributionLifecycleState>` providing the current view of all
  known distributions and their lifecycle states.
- `getLifecycleState(String)` which returns the `DistributionLifecycleState` for a specific distribution ID.
- `getApplicationState(UUID, String)` which returns the `ApplicationState` for a specific Lifecycle Event and
  Application.
- `activeEvents()` which returns a `List<LifecycleAction>` representing lifecycle events that are considered active as
  they have not been acknowledged to `Completed`.

### Event Identity and Conflict Detection

A Lifecycle Action Event ID is immutable, i.e. an Event ID identifies exactly one action for all time.  Seeing the same
Event ID more than once is expected because the lifecycle topic is replayed on startup, so a state store must decide
whether a repeat is a harmless duplicate or a genuine conflict where an Event ID has been reused with different content.

That decision is made by comparing canonical fingerprints rather than Java object equality, which would depend on the
exact class, its declared fields and its generated `equals()`, none of which are stable across services or across
versions of this library.  `LifecycleActionFingerprint` covers the semantic fields of an action only:

- `eventId`
- `distributionId`
- `datasetId`
- `state.from`
- `state.to`
- `user`

```java
String fingerprint = LifecycleActionFingerprint.of(action);

if (!LifecycleActionFingerprint.matches(existing, action)) {
    // Same Event ID, different action, i.e. a conflict
    LOGGER.error("Event {} conflicts with the action already held: {}", action.getEventId(),
                 LifecycleActionFingerprint.describeDifference(existing, action));
}
```

Those fields are written into a canonical form, a deterministic length-prefixed encoding, which is then hashed with
SHA-256 to give the fingerprint.  Because the encoding is defined rather than inherited from Java, any service can
implement it and reach the same verdict, and fingerprints are safe to log, to report over an API and to compare across
processes.  `describeDifference()` reports which fields differ and is intended for log messages, dead letter reasons and
conflict reports.

The encoding is defined in terms of bytes rather than Java `String`s so that an implementation in another language
agrees with this one:

1. Everything is UTF-8, and it is the UTF-8 bytes that are hashed.  `canonicalBytes()` returns exactly the bytes that
   are hashed, `canonicalForm()` returns the same content as text for inspection.
2. The canonical form starts with the version line, then one line per field in the order listed above.  Lines are
   separated by a single line feed (`U+000A`), including a trailing one.
3. Each field line is `name:length:value` where `length` is the number of **UTF-8 bytes** in the value written in
   decimal, or `-1` when the value is absent, in which case the value is empty.  Lengths are byte counts rather than
   character counts because languages disagree about what a character is, e.g. Java counts a UTF-16 code unit so an
   emoji counts twice, whilst Python counts a code point so it counts once.  The length prefix is also what makes the
   encoding unambiguous, a value containing `:` or a line feed cannot be arranged to look like a different set of
   fields.
4. The fingerprint is the SHA-256 of those bytes, rendered as lower case hex.

So a `Registered` to `Active` action for `test-distribution` encodes as:

```text
distribution-lifecycle-action-fingerprint/v1
eventId:36:00000000-0000-0000-0000-000000000001
distributionId:17:test-distribution
datasetId:12:test-dataset
state.from:10:Registered
state.to:6:Active
user:13:test@test.org
```

which fingerprints as `94ce441e65a5d22c9aca91b5522c62dce36abbc674690ce36f9cccac02170ae5`.  That vector, and a second one
containing non-ASCII and non-BMP characters, are asserted as hard coded values in `TestLifecycleActionFingerprint` so
an accidental change to the encoding fails the build.

The canonical form is versioned via `LifecycleActionFingerprint.FINGERPRINT_VERSION`, and that version forms part of
the hashed content.  If the set of covered fields ever changes then the version **MUST** change with it so fingerprints
computed under different rules can never be mistaken for one another.

### Application state stores

`AppDistributionLifecycleStoreFile` retains its original JSON implementation and is deprecated.
Applications should depend on Smart Cache Storage's `distribution-state-hibernate` module and construct
`HibernateDistributionLifecycleStateStore` with the existing `DatabaseConfiguration` and
`H2Configuration` APIs. Core does not choose or configure the application's database backend.

See [application state store configuration](state-store.md) for H2 file configuration and rollout.

## Lifecycle Tracker

The `DistributionLifecycleTracker` class ties together the listening to events on the shared Kafka topic, the updating
of the applications [state store](#state-stores) and provides a [listener API](#listeners) that allows applications to
inject application specific event handling.

As a complex class this is built using a builder pattern e.g.

```java
DistributionLifecycleTracker tracker
  = DistributionLifecycleTracker.builder()
                                .eventSource(yourEventSource)
                                .stateStore(yourStateStore)
                                .listeners(yourListeners)
                                .listenerThreads(Math.max(yourListeners.size(), 1))
                                .application("your-app-id")
                                .dlq(yourDlq)
                                .build();
```

Obviously the above example omits much of the detail about how the various other components -
[`EventSource`](../event-sources/in-memory.md), [State Store](#state-stores) and DLQ are constructed.

### Listeners

The most important aspect from an application developers perspective is the `listeners()` and the `listenerThreads()`.
The `listeners()` are a list of `DistributionLifecycleListener` implementations which `accept(LifecycleAction)` the
`LifecycleAction`'s arriving on the shared Kafka topic, or which the tracker determines the application has previously
failed to `Complete` acknowledgement of.  Listeners may implement as complex or as simple logic as is necessary for
application purposes, for example here is the trivial `LoggingListener` included in this module:

```java
public class LoggingListener implements DistributionLifecycleListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(LoggingListener.class);

    @Override
    public void accept(LifecycleAction action) {
        LOGGER.info("Distribution {} transitioned from {} to {}", action.getDistributionId(),
                    action.getState().getFrom(), action.getState().getTo());
    }
}
```

In reality applications will mostly need to listen for specific state transitions and act accordingly, for example
here's a listener that triggers for distribution deletion:

```java
@AllArgsConstructor
public class ExampleDeletionListener implements DistributionLifecycleListener {

    @NonNull
    private final DataStore store;

    @Override
    public void accept(LifecycleAction action) {
        if (action.getState().getTo() == DistributionLifecycleState.Deleted) {
            this.store.deleteData(action.getDistributionId());
        }
    }
}
```

Note that since listeners may take a long time to perform whatever processing lifecycle events trigger they are run on
background threads.  The `listenerThreads()` method on the builder configures the number of background threads that are
utilised for running `accept()` methods.  Applications should consider whether any of their listeners may be
particularly long running and configure this appropriately.

### Sending Acknowledgements

In order to help with sending the applications acknowledgements this module also provides an `AcknowledgingListener`
which can be used as a decorator around the applications main [listener](#listeners) and automatically triggers sending
the appropriate `LifecycleAcknowledgement` events as the decorating listener runs.

Again this is quite a complex class so it uses a builder pattern to construct:

```java
AcknowledgingListener listener 
  = AcknowledgingListener.builder()
                        .listener(yourApplicationListener)
                        .sink(kafkaSink)
                        .stateStore(yourStateStore)
                        .application("your-app-id")
                        .version("2.4.8")
                        .build();
```

You register this listener when constructing your [`DistributionLifecycleTracker`](#lifecycle-tracker) and then
acknowledgements are sent automatically for you.

### Tracker Registry

The `DistributionLifecycleTrackerRegistry` is a singleton registry that can be used to store your applications lifecycle
tracker so any part of your application can access it without having to pass the reference throughout your application.

There is a `setInstance(DistributionLifecycleTracker)` method for setting the tracker during your application startup
and then a `getInstance()` method for returning your tracker instance as needed.

Finally there is a `reset()` method for releasing the tracker during your application shutdown.  This closes the
registered tracker and clears the registry.  Clearing the registry, and not merely closing the tracker, is the important
part because `setInstance()` refuses to replace an existing instance.  If a closed tracker were left registered then any
part of your application that subsequently created a new tracker would be unable to register it, while anything calling
`getInstance()` would receive a tracker that can no longer be used.  This mostly matters where an application is stopped
and started again within a single JVM, as test suites typically do, rather than in a normal deployment where the process
exits at shutdown.  Calling `reset()` is safe when no tracker is registered, and safe to call more than once.

> **NB** If you use the [CLI Integration](#cli-integration) then the tracker will be automatically registered for you
> unless the command was started with the `--no-singleton` option.

## Acceptance Sink

The `DistributionAcceptanceSink` handles the shared logic around deciding whether or not an event can be accepted by a
lifecycle-aware application based upon the declared `Distribution-Id` for the event and the `DistributionLifecycleState`
reported for it by the [state store](#state-stores).

This sink has the following [behaviours](../sinks/index.md#behaviours):

- Forwarding
- Transforming: Yes
- Batching: No

It either accepts by forwarding, or reject, by throwing a `SinkException`, based on the declared `Distribution-Id`:

1. If no Distribution ID is present then events are always rejected.
2. If the Distribution is currently unregistered then:
    - If this is the first event seen for the unregistered distribution wait up to the grace period to see if the
      distribution will become registered, if so proceed to apply other acceptance criteria.
    - If still unregistered then reject the first event, subsequent events are discarded
3. If the Distribution is for a deleted distribution:
    - If this is the first event seen for the deleted distribution then reject
    - For subsequent events discard
4. If the Distribution is for any other state that accept by forwarding

The sink also produces the following OpenTelemetry metrics:

- `distribution.lifecycle.ingest.accepted` - Count of number of events accepted per Distribution ID.
- `distribution.lifecycle.ingest.rejected` - Count of number of events accepted per Distribution ID.
- `distribution.lifecycle.ingest.processed` - Count of number of events processed per Distribution ID.  That is events
  which were accepted and for which forwarding them on without the destination sink producing an error.  Note that this
  does not guarantee the application has definitely processed the event as the destination sink may be a
  [batching](../sinks/index.md#batching) sink.

Like most sinks it uses a Builder API to create it, this includes the ability to customise various aspects of the
default behaviour such as accepting/rejecting unregistered distributions
(`acceptedUnregistered()`/`rejectUnregistered()`), discarding/rejecting subsequent rejected events
(`discardAfterRejection()`/`rejectAfterRejection()`), grace period (`unregisteredGracePeriod()`) etc.

```java
DistributionAcceptanceSink<Bytes, RdfPayload> sink
  = DistributionAcceptanceSink.<Bytes,RdfPayload>create()
                              .rejectedUnregistered()
                              .unregisteredGracePeriod(Duration.ofMinutes(1), Duration.ofSeconds(5))
                              .stateStore(yourStateStore)
                              .destination(yourDestination)
                              .build();
```

## CLI Integration

For CLI applications that need to be lifecycle aware there is a `DistributionLifecycleTrackerOptions` class provided in
the [`cli-core`](../cli/index.md) that may be added to relevant command classes e.g.

```java
// NB - If deriving from one of our provided command classes 
//      you may have a suitable Kafka options module already provided
@AirlineModule
private KafkaConfigurationOptions kafka = new KafkaConfigurationOptions();

@AirlineModule
private DistributionLifecycleTrackerOptions distLifecycleOptions = new DistributionLifecycleTrackerOptions();
```

Then in your commands actual logic you can configure a `DistributionLifecycleTracker` like so:

```java
AppDistributionLifecycleStoreFile stateStore 
  = AppDistributionLifecycleStoreFile.builder()
                                     .stateFile(stateFile)
                                     .app("your-app-id")
                                     .build();
DistributionLifecycleTracker tracker 
  = this.distLifecycleOptions
        .create(null, 
                "your-consumer-group", 
                this.kafkaOptions,
                "your-app-id",
                stateStore, 
                1,
                List.of(this.distLifecycleOptions
                            .createAckListener(null,
                                              this.kafkaOptions,
                                              "your-app-id",
                                              "2.4.8",
                                              stateStore,
                                              yourListener)));
```

Note that the provided consumer group, `your-consumer-group` in the above example, **MUST** be a unique consumer group
for your application.  If your application may have multiple replicas then this value **MUST** include some
deterministic per-replica component to ensure that each replica can separately listen, and react, to lifecycle events as
needed.  Replicas that share a consumer group compete for the topic's partitions, and a replica that is not assigned any
partitions fails to start once the [startup timeout](#startup-timeout) elapses.

The options class provides two helper methods for application developers:

1. `createAckListener()` for creating our aforementioned [`AcknowledgingListener`](#sending-acknowledgements) as a
wrapper around your actual listener.
2. `create()` for creating the actual lifecycle tracker.

As noted earlier this will be automatically registered with the [registry](#tracker-registry) so your application
doesn't need to actively pass references to the tracker around, instead it can access it via the registry as needed.

## Other Service Integration

Other services may use the `DistributionLifecycleConfiguration` static class to help in configuring distribution
lifecycle related components.  This is used behind the scenes when utilising the [CLI Integration](#cli-integration).

Most importantly an application can check whether this feature is enabled via the `isEnabled()` method, this determines
whether it is enabled by checking for the feature flag `DISTRIBUTION_LIFECYCLE_ENABLED` being set to `true`.  If the
feature is disabled then the other methods described here will all return `null`.

In order to create a [State Store](#state-stores) you can use the `createStateStore()` method e.g.

```java
DistributionLifecycleStateStore stateStore
  = DistributionLifecycleConfiguration.createStateStore("your-app-id");
```

This will resolve the [state file](#file-backed-state-store) via the `DISTRIBUTION_LIFECYCLE_STATE_FILE`
[configuration](../configurator/index.md) variable, if that variable is not set, or the identified file is malformed
then an `IllegalStateException` will be thrown.

Once you have a state store you can create an [acknowledging listener](#sending-acknowledgements) like so:

```java
AcknowledgingListener listener 
  = DistributionLifecycleConfiguration.createAcknowledgingListener(
    kafkaConfig, 
    "your-app-id",
    "1.2.3", 
    stateStore, 
    new LoggingListener());
```

**NB:** This, and other methods, requires providing a [Kafka
Configuration](../event-sources/kafka.md#configuration-helper) object which you build/obtain as appropriate for your
application.

And finally create your [tracker](#lifecycle-tracker):

```java
DistributionLifecycleTracker tracker 
  = DistributionLifecycleConfiguration.createTracker(
      kafkaConfig,
      "your-app-id",
      stateStore,
      DistributionLifecycleConfiguration.resolveListenerThreads(),
      List.of(listener))
```

Here we also use the `resolveListenerThreads()` method which inspects the configuration variable
`DISTRIBUTION_LIFECYCLE_LISTENER_THREADS` defaulting to the value of the `DEFAULT_LISTENER_THREADS` constant (currently
`1`) if not specified.  If the tracker fails to be created for any reason then an `IllegalStateException` will be
thrown.

**NB:** The returned `DistributionLifecycleTracker` **MUST** be explicitly registered with the
[registry](#tracker-registry) if your application requires it, the `createTracker()` method will **NOT** do that for
you!

### Supported Configuration Variables

The following table details the supported configuration variables for the `DistributionLifecycleConfiguration` helper:

| Environment Variable                      | Purpose                                                              | Default |
|-------------------------------------------|----------------------------------------------------------------------|---------|
| `DISTRIBUTION_LIFECYCLE_ENABLED`          | Enables the Distribution Lifecycle feature                           | `false` |
| `DISTRIBUTION_LIFECYCLE_STATE_FILE`       | Specifies the path to the [state file](#file-backed-state-store)     |         |
| `DISTRIBUTION_LIFECYCLE_LISTENER_THREADS` | Specifies number of threads used to dispatch [listeners](#listeners) | `1`     |
| `DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT` | Maximum total time for validation, connection and catch-up (ISO-8601 duration) | `PT15S` |

See also [Supported Kafka Configuration Variables](../event-sources/kafka.md#supported-configuration-variables) if you
will also be obtaining [`KafkaConfiguration`](../event-sources/kafka.md#configuration-helper) from the environment.

### Startup timeout

`DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT` is a maximum total startup time, including source validation,
connection and catch-up (default `PT15S`). Startup returns as soon as the tracker is ready; increasing this
setting does not add a fixed delay. A background failure or premature exit fails startup immediately.
Kafka readiness requires assigned partitions, known zero lag, and all delivered events processed. An empty
topic is healthy. For other event sources, an empty poll after processing all delivered events is sufficient
when `remaining()` cannot report a count; sources must not use empty polls to indicate unfinished connection
setup. Sources reporting a count must report zero before startup can succeed.

A Kafka tracker that is not assigned any partitions, e.g. because another running instance has the same consumer group,
cannot see lifecycle events so fails to start when the timeout elapses. This includes the overlap during a rolling
update, where the old and new instances must not share a consumer group. Kafka may also keep a killed instance in the
group until its session times out (45 seconds by default), so allow for this in the timeout if restarts reuse the group.

## Dependency

These APIs are provided by the `distribution-lifecycle` module which can be depenended upon like so:

```xml
<dependency>
    <groupId>io.telicent.smart-caches</groupId>
    <artifactId>distribution-lifecycle</artifactId>
    <version>VERSION</version>
</dependency>
```

Where `VERSION` is the desired version, see the top level [README](../../README.md) in this repository for that
information.
