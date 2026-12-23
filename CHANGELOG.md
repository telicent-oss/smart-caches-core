# Change Log

## 1.12.4
- Distribution Lifecycle improvements:
    - `DistributionLifecycleTracker` now starts as soon as it has connected to the lifecycle topic and caught up, rather
      than always waiting for the whole of `DISTRIBUTION_LIFECYCLE_STARTUP_TIMEOUT`.  One time limit now covers all of the
      startup checks, including the event source identity check, previously it could be used several times over.
    - **Behaviour change**: a tracker that is not assigned any partitions of the lifecycle topic now fails to start, as it
      cannot see lifecycle events.  Each running instance **MUST** use its own consumer group.
    - A lifecycle event that the application reported as `Failed` is now only retried again once the application has
      responded to the previous retry, so a slow response no longer causes it to be run twice.
- Projector Driver improvements:
    - Added `pollTimeoutSupplier()` to `ProjectorDriverBuilder` to allow the poll timeout to vary while running.

## 1.12.3

- Data Security improvements:
    - Added a `defaultLabel` method to `DatasetGraphLabelled`, which by default returns `Optional.empty()`
- Build improvements:
    - OpenTelemetry SDK upgraded to 1.69.0
    - Smart Cache Storage upgraded to 0.17.0
    - Debug tools Docker image base upgraded to `telicent-java21` 1.2.90
    - Various build and test plugins upgraded to latest available
    - Fixed processing of results in the authorization engine benchmarks

## 1.12.2
- Bug fix: kafka no longer stops after restore. 
- Event Source improvements:
    - `KafkaEventSource.remaining()` now asks the broker for the topic end offsets once after each poll of the
      consumer, rather than for every event delivered, and the event buffer is counted in constant time.  This cuts
      the time taken to ingest a topic of many small events by 40 to 45% for consumers that called 
      `remaining()` frequently.
    - **Behaviour change**: the lag part of `remaining()` is now a snapshot taken once per poll.  Events produced to
      the topic while the buffer is being drained are only counted once the consumer is next polled, so while a
      producer is writing `remaining()` can under-count by up to what arrived during one buffer's worth of reading,
      and may report 0 shortly before the next poll finds more events.  The buffered count is still exact.

## 1.12.1
- Bug fix: corrected App Distribution Lifecycles state store behaviour
- Dependency updates:
  - Apache Jena v6.3.0

## 1.12.0

- Distribution Lifecycle improvements:
    - Added new `DistributionAcceptanceSink` which is a sink that standardises the logic that lifecycle-aware services
      use to decide whether to accept an event for ingest, or to reject/discard it.
- JAX-RS Base Server improvements:
    - Verified JWTs are now cached which speeds up authentication when user presents the same token repeatedly and we
      have already verified it
    - Fixed a bug in `ServiceLoadedServerConfigInit` where a failing initialiser could cause initialisers after it in
      the priority order to never be called leading to potentially incomplete initialisation/destruction
- Build improvements:
    - Apache Commons Lang upgraded to 3.22.0
    - Fuseki Kafka upgraded to 3.4.4
    - Jackson 3 upgraded to 3.3.0
    - JWT Servlet Auth upgraded to 5.0.0
    - Logback upgraded to 1.6.7
    - LZ4 Java upgraded to 1.14.1
    - OpenTelemetry SDK upgraded to 1.68.0
    - Smart Cache Storage upgraded to 0.16.0
    - Various build and test plugins upgraded to latest available

## 1.11.0

- Distribution Lifecycle improvements:
    - Track and detect changes in the distribution lifecycle event source so invalid state can be discarded and rebuilt
      appropriately
    - **BREAKING CHANGE** This added new API methods to `DistributionLifecycleStateStore` to facilitate this, if you are
      using the base classes from the `distribution-lifecycle` module then implementations are provided **but** you may
      still need to adapt any custom persistence code in your implementations to ensure this new information is
      persisted.  Implementors that implement the interface directly without using a base class will need to update
      their implementations accordingly.
- JAX-RS Base Server improvements:
    - Added new rate limiting feature that allows `@RateLimit` annotations to be added to resource classes and methods
      to automatically apply rate limiting to endpoints
- Build improvements:
    - Additional SonarQube suppressions
    - Fuseki Kafka upgraded to 3.4.3
    - Jackson upgraded to 2.23.0
    - Jackson Annotations upgraded to 2.23
    - Logback upgraded to 1.6.6
    - LZ4 Java upgraded to 1.14.0
    - OpenTelemetry Agent upgraded to 2.32.0
    - Smart Cache Storage upgraded to 0.15.3
    - Snappy upgraded to 1.1.10.12
    - Various build and test plugins upgraded to latest available

## 1.10.2

- Build improvements:
    - Overrode the transitive `snappy-java` dependency from `kafka-clients` with 1.1.10.9 to fix CVE-2026-108106
    - Jackson upgraded to 2.22.4 (Jackson 3 to 3.2.4)
    - LZ4 upgraded to 1.12.1
    - Error Prone upgraded to 2.51.0
    - Maven Surefire and Failsafe plugins upgraded to 3.6.1

## 1.10.1
- Build improvements:
  - Adding Telicent wide suppression for all non-relevant SonarQube rules.

## 1.10.0

- Data Security Plugin improvements:
    - **BREAKING** The RDF-ABAC implementation of the Data Security Plugin, the `data-security-plugin-rdf-abac` and
      `data-security-plugin-rdf-abac-registration` modules, has moved to the
      [RDF-ABAC repository](https://github.com/telicent-oss/rdf-abac) and is no longer built or released from here.  The
      Maven coordinates (`io.telicent.smart-caches`) are unchanged, but the artifacts are now versioned with RDF-ABAC
      (from 4.2.0), so applications must stop using the Smart Caches Core version for them and instead depend on the
      RDF-ABAC version.  Versions up to and including Smart Caches Core 1.9.0 remain available.
- Build improvements:
    - Removed the `dependency.rdf-abac` property and managed `rdf-abac-core` dependency, as Smart Caches Core no longer
      depends on RDF-ABAC

## 1.9.0

- JAX-RS Base Server improvements:
    - **BREAKING** `jaxrs-base-server` no longer has a dependency on `rdf-abac-core`.  Applications that relied on it
      arriving transitively must now declare `io.telicent.jena:rdf-abac-core` themselves.
    - Removed the unused test classes `AttributesResource` and `MockAttributesApplication`, which were the only
      remaining users of RDF-ABAC in this module and are included in its published `tests` jar
    - `TelicentAuthorizationFilter` now logs successfully authorized requests at `DEBUG` rather than `INFO`, as this
      happens on nearly every request and dominated application logs.  Rejected requests are still logged as warnings.
      Authorization reasons are now only formatted when they are logged or returned.
- Distribution Lifecycle improvements:
    - Made the expected exceptions in some of the `AbstractDistributionLifecycleStoreTests` more specific to match
      expectations of callers like the `DistributionLifecycleProjector`.  A `DistributionLifecycleStateStore` that does
      not follow the test suite correctly may lead to runtime failures.
- Data Security Plugin improvements:
    - `AbstractDataSecurityPluginTests` no longer depends on RDF-ABAC.  It gains an overridable
      `createLabelledDataset()` method that plugins can use to supply the plugin specific dataset needed by the
      applicator test, defaulting to a plain in-memory dataset.  Plugin test suites that relied on the previous RDF-ABAC
      dataset must override this method.
    - `DataSecurityPluginLoader.load()` no longer takes a global lock on every call, it now uses double-checked locking
      so the lock is only taken while the plugin is first being loaded
- Build improvements:
    - `storage` upgraded to 0.15.2
    - `versions-maven-plugin` upgraded to 2.23.0
    - Removed the test dependency of `data-security-core` on `rdf-abac-core`
    - Removed the unused `jena-fuseki-kafka-module` dependency from `data-security-core`
    - `telicent/telicent-java21` Docker base image upgraded to 1.2.74

## 1.8.0

- New `PausableEventSource` interface for event sources whose delivery can be paused and resumed without disconnecting:
  while paused `poll()` returns `null`, and `wasPausedOnLastPoll()` reports whether a `null` was due to the pause
    - `KafkaEventSource` implements it. While paused it keeps polling its consumer with all its assigned partitions
      paused, so the consumer stays in its consumer group (instead of being removed once `max.poll.interval.ms`
      elapses) and keeps taking part in rebalances.
    - On its first poll while paused it discards any events buffered but not yet delivered, rewinding their partitions,
      so they're fetched again after resuming. That way the consumer is never polled with undelivered events buffered,
      so a rebalance can't leave it holding (and later delivering) events from a partition another consumer now owns.
      Records for partitions assigned during a paused poll are likewise rewound rather than lost.
    - `AbstractBufferedEventSource` reports no events as `availableImmediately()` while paused
- `ProjectorDriver` no longer aborts when a `PausableEventSource` reported events as available but was paused before the
  following `poll()`, which then returned nothing
- Data Security Plugin improvements:
    - Added a `DatasetGraphLabelled` interface, a `DatasetGraph` whose quads carry security labels independently of
      the underlying security implementation.  This allows applications such as Smart Cache Graph to apply, remove and
      maintain labels without depending on RDF-ABAC, and is supplied by the new
      `DataSecurityPlugin.prepareLabelledDataset()` method
    - Added `RdfAbacDatasetGraphLabelled`, an RDF-ABAC implementation of `DatasetGraphLabelled`
    - `DatasetGraphLabelled` exposes the underlying labels store (as a Smart Cache Storage `LabelsStore`), label
      metrics, and the name of the labels graph
    - Added `DataSecurityPlugin.labelsGraphName()`
    - Deprecated `RdfAbacSink` and `DataSecurityPlugin.prepareFusekiSink()`, applications should now provide their own
      Kafka sink using `DatasetGraphLabelled`
    - Deprecated `DataSecurityPlugin.prepareLabelsBackup()`, `prepareLabelsRestore()` and `prepareLabelsCompact()`,
      applications should now use `DatasetGraphLabelled.labelsStore()` to find these capabilities
    - Deprecated `DataSecurityPlugin.prepareLabelsRemover()` and `SecurityLabelsRemover`, applications should now use
      `DatasetGraphLabelled.removeLabels()`
- Build improvements:
    - Fixed Maven Central publishing for the `benchmarks` module (now skipped via `skipPublishing`) and the
      `data-security-plugin-rdf-abac-registration` module (added the configuration needed to pass Central validation)
    - Upgraded Maven Central Publishing plugin to 0.12.0 to fix a bad interaction with Maven 3.10.x that prevented
      releases to Maven Central from succeeding
    - Caffeine upgraded to 3.3.1
    - OpenTelemetry Agent upgraded to 2.23.0
    - OpenTelemetry SDK upgraded to 1.67.0
    - RDF-ABAC upgraded to 4.1.2
    - Various build and test plugins upgraded to latest available

## 1.7.3
- Build improvements:
    - Performance upgrades incorporating v0.15.1 of SC Storage.

## 1.7.2
- Build improvements:
  - Performance upgrades and incorporating v4.1.2 of RDF-ABAC with similar improvements.

## 1.7.1

- Build improvements:
    - Apache Commons Lang upgraded to 3.21.0
    - Fuseki Kafka upgraded to 3.4.0
    - Logback upgraded to 1.6.5
    - LZ4 Java upgraded to 1.12.0
    - RDF-ABAC upgraded to 4.1.0
    - Smart Cache Storage upgraded to 0.15.0
    - Improved Maven pom.xml configurations to reduce unnecessary build output and warnings
    - Various build and test dependencies updated to latest available

## 1.7.0

- Event Source improvements:
    - Added a `LazyUUID` payload type, and corresponding `LazyUUIDSerializer`/`LazyUUIDDeserializer` Kafka serdes, that
      lazily parse a `UUID` key using the same logic as Kafka's own `UUIDSerializer`/`UUIDDeserializer`.  A malformed
      key no longer throws from within `EventSource.poll()`, which previously blocked the pipeline as the failure
      occurred before there was any `Event` that could be routed to a DLQ.
- Distribution Lifecycle improvements:
    - **BREAKING** The Distribution Lifecycle APIs now use `LazyUUID` in place of `UUID` as their event key type.
      Applications constructing their own event sources/sinks for the lifecycle topic must switch to
      `LazyUUIDDeserializer`/`LazyUUIDSerializer`.
    - Events with a malformed key are now rejected by `AbstractLifecycleListenerSink` (via the new overridable
      `handleBadKey()`) and quarantined to the DLQ, subsequent valid events continue to be processed.
    - If the state store is empty then the `DistributionLifecycleTracker` created by
      `DistributionLifecycleConfiguration.createTracker()` now configures the Kafka read policy to replay all lifecycle
      events and automatically rebuild the state store.
- Security Plugin improvements:
    - `DistributionLifecycleStateFile` helper has better state file validity checks to avoid incorrectly reporting state
      as unavailable on a clean fresh installation
- Build improvements:
    - Caffeine upgraded to 3.3.0
    - Jackson upgraded to 2.22.3
    - Jackson 3 upgraded to 3.2.3
    - SLF4J upgraded to 2.0.20
    - Excluding unused Bouncy Castle dependency to address critical level CVE-2026-8763 (& high level CVE-2026-13506)
    - Various build and test dependencies updated to latest available

## 1.6.1

- Build improvements:
    - Excluding unused Bouncy Castle dependency to address critical level CVE-2026-8763 (& high level CVE-2026-13506)

## 1.6.0

- Kafka improvements:
    - Further improved the `KafkaRetryHandler` mechanism by adding explicit type parameters
    - `DlqRetryHandler` now takes an optional custom blank value as `null`'ing the value can fail to prepare an event
      for retry if the DLQ is used in a pipeline where the keys are `null` since both key and value cannot be `null`
- CLI improvements:
    - **BREAKING** Deprecated some overloads of `prepareDeadLetterSink()` in favour of new overloads that require the
      caller to provide the appropriate blank value for the `DlqRetryHandler`

## 1.5.0

- Kafka improvements:
    - Added new `KafkaRetryHandler` interface for use in conjunction with `KafkaSink`, this allows creating configurable
      retry policies that can modify events and re-attempt send in the event of send failures.  Call `retryHandler()` on
      the sink builder to configure your desired retry handler.
    - Added `DlqRetryHandler` as a concrete implementation of this for sinks built for DLQ purposes that retries events
      that report `RecordTooLargeException` by stripping the value.  This fixes an edge case where an input event
      at/near the maximum Kafka event size that is malformed/unprocessable cannot be sent to the DLQ because once DLQ
      headers are added it is too large.  As DLQ headers typically contain pointers to the input event the problematic
      event can still be traced back and events can be safely sent to the DLQ.  Call `forDlq()` on the sink builder to
      automatically configure this.
    - Avoid updating the observed lag on `KafkaEventSource`'s too frequently as this can impact performance.
- Distribution Lifecycle improvements:
    - Improved how the `DistributionLifecycleTracker` performs some of its startup checks so that it detects a caught up
      event source sooner and reduces startup checking wait time.
- Security Plugin improvements:
    - **BREAKING** Labels backup/restore/compact factories now accept a dataset and return the generic
      `BackupRestoreCapable`/`CompactCapable` interfaces. Dataset ownership is retained by the caller.
    - Removed SC-Graph JSON reporting and maintenance implementations and their bespoke interfaces from the plugin API.
      SC-Graph now owns that orchestration. Coordinate deployment with SC-Graph and RDF-ABAC 4.0.0.
    - The RDF-ABAC plugin exposes only dictionary-store capabilities and no longer references the legacy store.
- Build improvements:
    - Fuseki Kafka upgraded to 3.3.2
    - LZ4 Java upgraded to 1.11.3
    - OpenTelemetry Agent upgraded to 2.31.1
    - OpenTelemetry SDK upgraded to 1.66.0
    - RDF-ABAC upgraded to 4.0.0
    - Smart Cache Storage added as a dependency at 0.14.1
    - Various build and test dependencies upgraded to latest available

# 1.4.0

- Distribution Lifecycle improvements:
    - `AcknowledgingListener` no longer regenerates acknowledgements or triggers the inner listener if the state store
      indicates the application has already reached a `Completed` state for the event.  This avoids generating invalid
      acknowledgements and re-applying actions in the event of replay/duplicate event receipt.
    - **BREAKING** Removed `flush()` mechanics from `DistributionLifecycleStateStore` and related classes in favour of
      having state stores be immediately persistent as this reduces the potential for out-of-sync state store and event
      processing.
    - States stores now throw a `LifecycleEventRejectedException` when receiving an invalid event
    - `DistributionLifecycleProjector` and `DistributionLifecycleStateStoreSink` now reliably DLQs invalid/rejected
      events
- Build improvements:
    - Lombok upgraded to 1.18.48
    - SLF4J upgraded to 2.0.19
    - Fixed Maven failsafe configuration for the project
    - Various build and test dependencies upgraded to latest available

# 1.3.2

- Data Security Plugin (RDF ABAC) improvements:
    - Distribution lifecycle filtering can no longer be bypassed by a query that names a graph explicitly, e.g.
      `ASK { GRAPH <distribution-uri> { ?s ?p ?o } }`.  `DistributionLifecycleDatasetFilterProvider` passed the active
      distribution set to `DatasetGraphFilteredView` as its visible graph collection only, and that collection is
      applied to graph *enumeration* (`listGraphNodes()`, the union graph) rather than to `find()`.  With a `null`
      quad filter a directly named graph was therefore returned unfiltered, so a `Withdrawn` distribution stayed
      queryable by anyone who knew its URI.  The provider now also supplies a quad filter that enforces the same
      policy, leaving default graph data unaffected.
- Distribution Lifecycle improvements:
    - New `LifecycleActionFingerprint` provides a canonical, portable fingerprint of a `LifecycleAction` computed from
      its semantic fields only, i.e. `eventId`, `distributionId`, `datasetId`, `state.from`, `state.to` and `user`.
      State stores now use it, instead of Java object equality, to decide whether a repeated Event ID is an idempotent
      duplicate or a conflicting reuse of that ID, and the resulting error reports exactly which fields differ.  Since
      the canonical form is a defined encoding rather than generated `equals()` behaviour, other services can compute
      the same fingerprint and reach the same verdict.  The encoding is specified in terms of UTF-8 bytes, including
      its length prefixes, so implementations in other languages agree with this one for values containing non-ASCII
      or non-BMP characters.

# 1.3.1 
- Projectors Core improvements:
    - Fixed a race condition in `CircuitBreakerSink` where an item sent while the circuit breaker was draining its
      queue could overtake the last queued item, because that item was removed from the queue before it had actually
      been forwarded to the destination.  Draining and sending are now co-ordinated so queued items always reach the
      destination ahead of subsequent items, as documented.
- Event Sources Kafka improvements:
    - Fixed `DockerTestKafkaPollingTimeout` polling for a re-read event for less time than the consumer group's
      rebalance timeout, so the test could fail whenever a rejoin took longer than 3 seconds
- Build improvements:
    - Distribution Lifecycle tracker improvements 

# 1.3.0

- JAX-RS Base Server improvements:
    - New `RequireContextFilter` and `RequireContextAttribute` annotation to reduce boilerplate code for applications
      that utilise shared objects stored in the `ServletContext`
- JWT Auth Common improvements:
    - Added constants for new Distribution Lifecycle State related permissions
- Build improvements:
    - Fuseki Kafka upgraded to 3.2.1
    - Jackson upgraded to 2.22.2
    - Jackson 3 upgraded to 3.2.2
    - Added explicit definition for help plugin to avoid intermittent plugin resolution error in CI/CD
    - Various build and test dependencies upgraded to latest available

# 1.2.2

- Projector Driver improvements:
    - Fixed a bug where a stalled projector on a quiet topic never regained control between polls, so it could not
      observe external state changes such as a request from another thread that it pause at a safe point
    - Added `StallAwareProjector.idle()`, called on every poll of the event source that returns no events.  Has a
      default no-op implementation so existing projectors are unaffected.  `stalled()` continues to be called only on
      the first of a run of consecutive stalls, so expensive reactions to a stall still belong there.
- Build improvements:
    - Fixed pom configurations so that several modules that were silently not reporting test coverage now do so, with
      test coverage improved where needed to meet the configured levels
    - Addressed a large number of SonarQube code quality issues across the codebase
    - RDF-ABAC upgraded to 3.1.6
    - Jena Fuseki Kafka module upgraded to 3.1.1
    - OpenTelemetry upgraded to 1.65.0
    - Logback upgraded to 1.6.3
    - `telicent/telicent-java21` base image upgraded to 1.2.58

# 1.2.1

- Security Plugin API
    - Fixed a bug in the RDF-ABAC plugin that caused it to incorrectly close the labels store at the conclusion of some
      operations which left it unusable afterwards

# 1.2.0

- Distribution Lifecycle Improvements:
    - Added additional methods to `DistributionLifecycleStateStore`:
        - `activeDistributions()` with default implementation for listing currently active distributions
        - `getEvent()`, `latestEvent()` and `distributionEvents()` for access to historical events
        - `getAppStateLastUpdated()` for optional access to when application state was last updated
        - Existing abstract implementations now implement these methods appropriately, this will be a **BREAKING**
          change for downstream implementations that do not use the abstract implementations.
        - Improved contract test suite to cover all the new methods and ensure test coverage
- Build Improvements:
    - Where modules are using Lombok `@Jacksonized` annotation we now generate both Jackson 2 and Jackson 3 annotations
      so that relevant types are portable across both Jackson 2 and 3 based systems.
    - Added SonarQube code quality scanning
    - Added Jackson 3.2.1 dependency
    - Upgraded LZ4 Java to 1.11.2
    - Various build and test dependencies upgraded to latest available

# 1.1.0

- Distribution Lifecycle Improvements
    - New helper class `DistributionLifecycleConfiguration` to standardise some of the common configuration pieces
      around distribution lifecycle
    - Added new `activeDistributions()` method to `DistributionLifecycleStateStore` interface with a default
      implementation
- Event Source Improvements:
    - `KafkaConfiguration` now auto-configures DLQ topic when relevant configuration methods are used
    - Fixed a bug in `KafkaConfiguration` that could occur if a configuration is built with `null` client properties
- Documentation Improvements:
    - Document new `DistributionLifecycleConfiguration` helper
    - Document previously undocumented `KafkaConfiguration` helper
- Build Improvements:
    - Removed Jetty dependencies since they weren't actually needed and were causing issues with security
      vulnerabilities for downstream consumers
    - Apache Jena upgraded to 6.2.0
    - Logback upgraded to 1.6.1
    - RDF-ABAC upgraded to 3.1.5
    - Various build and test dependencies upgraded to latest available

# 1.0.5

- Build improvements:
    - Jetty is now excluded from the Jena Fuseki dependencies in `data-security-core` and `data-security-plugin-rdf-abac`
      and pinned via dependency management, addressing CVE-2026-10050
    - `jetty-security` added to dependency management so its version is pinned consistently
    - Removed dependency exclusions that are no longer needed now the upstream issues are fixed
      (`junit-platform-suite-engine` from Jena, `lz4-java` from `kafka-clients`, `log4j-slf4j-impl` from
      `rdf-abac-core`)
    - Fixed a flaky `TestCachingUserInfoLookup` test

# 1.0.4

- Distribution Lifecycle:
    - `DistributionLifecycleTracker` now exposes its current state, with additional startup state checks
    - `DistributionLifecycleStateFile` now exposes an `available()` method
    - Fixed a potential resource leak when a tracker fails to start up, and a potential `NullPointerException` from
      listeners supplied to the tracker constructor
    - More thorough tracker closure behaviour
- Event Source improvements:
    - Added new `lastRawHeader()` method to `Event` with default implementation and concrete implementations in
      relevant Event implementations
- Data Security Plugin improvements:
    - Core API was incorrectly leaking RDF ABAC dependency into compile scope
    - `DataSecurityPlugin` API added new `areLabelsStringSafe()` method to indicate whether a plugins label schema
      permits safe UTF-8 string encoding of labels
    - `SecurityLabelsApplicator` now exposes the applicable default label via a `defaultLabel()` method
    - RDF-ABAC plugin improvements:
        - Labels parser now return `null` label for null input
        - Preparing an applicator for non `DatasetGraphABAC` implementations now works correctly
        - When applicator is prepared with both RDF-ABAC `LabelsStore` and a default label the default label is now used
          as the fallback label when no more specific label applies
        - Applicator now closes the `LabelsStore` it owns for non-`DatasetGraphABAC` datasets
        - `SecurityLabels` implementations now provide `equals()` and `hashCode()`
        - `RdfAbacLabels` has improved `toString()` for easier debugging
- Build improvements:
    - `io.telicent.jena:jena-fuseki-kafka-module` upgraded to 3.1.0
    - `telicent/telicent-java21` Docker base image upgraded to 1.2.55
    - JWT Servlet Auth upgraded to 4.1.4
    - License Maven plugin upgraded to 5.1.1
    - Fixed flaky Kafka tests

# 1.0.3

- Build improvements:
    - `telicent/telicent-java21` Docker base image upgraded to 1.2.54
    - `com.github.rvesse:airline` upgraded to 3.3.0

# 1.0.2

- Distribution Lifecycle:
    - **BREAKING** `DistributionLifecycleStateFile` moved from `data-security-plugin-rdf-abac` into `data-security-core`
      and is now public API
    - **BREAKING** `DataSecurityPlugin.prepareFusekiSink` now takes an additional `DistributionLifecycleStateFile`
      parameter
    - `RdfAbacSink` now enforces distribution lifecycle state on ingest: it dead-letters the first event for a `Deleted`
      or `Unregistered` distribution and drops subsequent ones, and rejects events with a missing distribution id or
      unavailable lifecycle state
- JAX-RS Base Server improvements:
    - `DataSecurityPluginContextFilter` no longer logs warnings for authenticated non-JWT requests, reducing log noise
- Build improvements:
    - `data-security-core` now depends on the `distribution-lifecycle` module
    - Removed a redundant `maven-dependency-plugin` execution from `jaxrs-base-server`
    - Increased test coverage for `event-source-file` module

# 1.0.1

- Authorization improvements:
    - Added `TelicentPermissions.Organisations` permission constants for organisations administration
- Build improvements:
    - RDF-ABAC security plugin (`data-security-plugin-rdf-abac`) now explicitly excludes the Log4j2 SLF4J provider so
      it does not conflict with the default Logback logging in downstream repositories
    - Logback upgraded to 1.5.38
    - OpenTelemetry SDK and API upgraded to 1.64.0

# 1.0.0

- New Data Security Plugin API:
    - Adds new `data-security-core` module which defines an API for making Data Security label enforcement pluggable
      within Smart Caches
    - New `data-security-plugin-rdf-abac` module as the only concrete implementation wrapping existing RDF ABAC logic
      into the new API
- JAX-RS Base Server improvements:
    - New `SecurityPluginContextFilter` which adds an attribute to the request context to allow applications to get an
      appropriate instance of the new `security-core` `RequestContext` interface as needed
    - **BREAKING** Removed `UserAttributesInitializer` as this has not been the preferred way of obtaining user
      attributes since `0.30.0`
    - **BREAKING** Authorization feature is always on when Authentication is enabled and can no longer be separately
      disabled by feature flag

- Build improvements:
    - Maven Central publishing plugin now uses a `central.deployment.name` property to specify a custom deployment name
      to make it easier to track deployments from different repositories.  Downstream repositories using this as a Maven
      parent **MUST** override this property appropriately
    - **BREAKING** The test and test sources JARs are now skipped by default unless the `skip.testJars` property is set
      to `false`.  This reduces the number of published artifacts for modules whose tests are wholly self-contained. Any
      downstream module whose test JAR contained reusable test harness, contract tests or test utility code that is
      utilised by other modules in its build **MUST** set this property on appropriate modules.

# 0.40.3

- Build improvements
  - Fixing race conditions in test
  - Return 403 for unauthorised access not 401
  - Consolidating Repeated Log Message filter

# 0.40.2

- Observability Improvements: 
    - Printing runtime info now includes Max, Total and Free Memory
    - CLI and JAX-RS servers will periodically report runtime memory information over the lifetime of the application
    - For testing `MetricTestUtils` now has additional verification methods and the `MetricsCollector` now collects
      metrics from more instrument types
- Distribution Lifecycle
    - Futher strengthen API contract to verify additional behavioural edge cases
- Build improvements:
    - Jersey upgraded to 3.1.12

# 0.40.1
- Distribution Lifecycle
   - Improved API contract for `DistributionLifecycleStateStore` and added fuller contract test suite for
     implementations
- Build improvements:
   - Jackson Annotations upgraded to 2.22
   - Jackson upgraded to 2.22.0
   - JWT Servlet Auth upgraded to 4.1.2
   - Logback upgraded to 1.5.34
   - OpenTelemetry Agent upgraded to 2.28.1
   - OpenTelemetry SDK upgraded to 1.63.0
   - Various build and test dependencies upgraded to latest available

# 0.40.0
- Distribution Lifecycle
  - Added `DistributionLifecycleTracker` for tracking active distribution lifecycle state across partitions
  - Added `DistributionLifecycleTrackerRegistry` for managing multiple tracker instances
  - Added `DistributionLifecycleProjector` for projecting lifecycle events into a state store
  - Added event listener implementations: `AcknowledgingListener`, `DistributionLifecycleStateStoreSink`, and
    `LoggingListener`
  - Fixed: active distribution events are now re-triggered on service restart
  - Added new utility classes `DocumentIdGenerator` and `HexGenerator`
  - Added unit tests for `DocumentIdGenerator` and `HexGenerator`
- CLI improvements:
  - Added `DistributionLifecycleTrackerOptions` to support configuring a distribution lifecycle tracker via CLI
    arguments and environment variables

# 0.39.0
- Build improvements:
  - **BREAKING** Removing unused Live Reporter functionality

# 0.38.0

- Event Source improvements:
    - New abstract `LazyPayload` and `LazyJacksonPayload` types that abstract common logic for lazy payload
      deserialization to make it easier to build applications resistant to Head of Line blocking
- Kafka improvements:
    - **BREAKING** Removed eager parsing support from `RdfPayloadDeserializer` as this feature was never used in
      production and when used could cause Head of Line blocking
    - Added `AbstractLazyJacksonSerializer` and `AbstractLazyJacksonDeserializer` base classes for working with types
      derived from `LazyJacksonPayload`
- New `distribution-lifecycle` module
    - Adds a new `distribution-lifecycle` that will eventually provide APIs for implementing lifecycle aware services
      that are able to receive and react to Distribution Lifecycle events.  Currently only basic state machines for
      modelling distribution lifecycle and application state are provided.
- Build improvements:
    - Apache Jena upgraded to 6.1.0
    - JWT Servlet Auth upgraded to 4.1.0
    - OpenTelemetry Java Agent upgraded to 2.27.0
    - OpenTelemetry SDK upgraded to 1.62.0
    - RDF-ABAC upgraded to 3.1.1
    - SLF4J upgraded to 2.0.18

# 0.37.0

- Event Source improvements:
    - `AbstractBufferedEventSource` pulled up into `event-sources-core` module
    - **BREAKING** `AbstractBufferedEventSource` now has `boolean` return value from `tryFillBuffer()` and more 
      intelligent `poll()` behaviour based on that return value
    - **BREAKING** `Event.source()` now uses a wildcard type reference rather than a raw type to reduce compiler
      warnings
    - **BREAKING** `EventSource.processed()` now uses a wildcard type reference rather than a raw type to reduce
      compiler warnings
- Kafka improvements:
    - `KafkaEventSource` implementations will now ignore tombstone events by default (those with `null` values),
      applications that wish to continue to receive these can now specify `ignoreTombstones(false)` when building their
      source
        - Note that applications that configure their source for manual commits, i.e. `commitOnProcessed()`, should
          consider whether they actually want to ignore tombstones or not.  In this configuration a large sequence of
          trailing tombstones could force a large amount of tombstone reprocessing should the application be restarted.
        - Please see Javadoc on the `ignoreTombstones()` builder method for more details
    - Fixed some edge cases with various Kafka `Serializer`/`Deserializer` implementations around handling of `null`
      values
- Observability improvements:
    - Fixes some bugs where metric abstraction caused wrong kind of OpenTelemetry metric to be generated
- Build improvements:
    - Maven Central publishing plugin changed to waitUntil validated as waitUntil published can exceed our configured
      waitMaxTime if Maven Central is particularly busy or experiences an outage
    - Apache Commons IO upgraded to 2.22.0
    - Caffeine upgraded to 3.2.4
    - Jackson upgraded to 2.21.3
    - Lombok upgraded to 1.18.46
    - LZ4 Java upgraded to 1.11.0
    - OpenTelemetry SDK upgraded to 1.16.0
    - RDF ABAC upgraded to 3.1.0

# 0.36.3

- Build improvements:
  - Upgrade Open Telemetry to v2. 
  - Various build and test dependencies upgraded to latest available.

# 0.36.2

- Build improvements:
    - JWT Servlet Auth upgraded to 4.0.1
    - Lombok upgraded to 1.18.44
    - LZ4 Java upgraded to 1.10.3
    - OpenTelemetry SDK upgraded to 1.60.1
    - RDF ABAC upgraded to 2.0.3
    - Resilience4j upgraded to 2.4.0
    - Maven signing key rotated
    - Various build and test dependencies upgraded to latest available.

# 0.36.1

- Build improvements:
    - Apache Jena upgraded to 6.0.0
    - RDF ABAC upgraded to 2.0.0

# 0.36.0

- Build improvements:
    - **BREAKING** Minimum Java version is now 21
    - Apache Kafka upgraded to 3.9.2
    - Jackson upgraded to 2.21.1
    - JWT Servlet Auth upgraded to 4.0.0
    - Logback upgraded to 1.5.32
    - OpenTelemetry SDK upgraded to 1.59.0
    - Various build and test dependencies upgraded to latest available.

# 0.35.0

- Build improvements:
    - Removed defunct `<repository>` definitions from top-level `pom.xml` that were causing some security scanning tools
      to fail and leading to slower build times due to attempting to resolve dependencies from those repositories
    - Logback upgraded to 1.5.27
    - Various build and test dependencies upgraded to latest available.

# 0.34.0

- JAX-RS Base Server improvements:
    - Picked up performance improvements in JWT Servlet Auth `3.0.0`
        - **BREAKING** Note that there are some changes to how path exclusions for authentication function that may
          affect some applications and require path exclusions to be updated
- Build improvements:
    - The `RandomPortProvider` in the `tests` classifier of `jaxrs-base-server` is improved to reduce the chance of port
      collisions between tests running in parallel threads and/or processes
    - Jackson upgraded to 2.21.0
    - Jackson annotations upgraded to 2.21
    - JWT Servlet Auth upgraded to 3.0.0
    - Logback upgraded to 1.5.26
    - LZ4 Java upgraded to 1.10.3
    - OpenTelemetry SDK upgraded to 1.58.0
    - Various build and test dependencies upgraded to latest available.

# 0.33.0

- Event Source improvements:
    - Added additional overloads to `EventHeaderSink.Builder` for `fixedHeader()` and `fixedHeaderIfMissing()` that
      allow supplying the raw `byte[]` sequence to use as the header value rather than a `String`
    - **BREAKING** Marked the previously deprecated `EventHeaderSink.Builder` method `addDataSourceHeaders()` as
      `forRemoval` so any remaining usage will now trigger compiler errors 
- JAX-RS Base Server improvements:
    - Add new `RejectEmptyBodyFilter` that rejects `POST`/`PUT`/`PATCH` requests to JAX-RS resources that have a 
      `@Consumes` annotation to avoid edge cases where a bad request is made that leads to many errors.  This also
      provides much clearer feedback to API consumers about what was wrong with their request.
    - Abstracts common `ExceptionMapper` logic into base `AbstractExceptionMapper` class.
    - Added `FallbackErrorPageGenerator` to control error response if JAX-RS request handling not reached, e.g.
      malformed `Content-Type` headers.  This ensures that this class of error is now clearly visible in the logs.
- Build improvements:
    - Logback upgraded to 1.5.22
    - Various build and test dependencies upgraded to latest available.

# 0.32.6

- Build improvements:
    - RDF-ABAC upgraded to 1.1.4

# 0.32.5

- JAX-RS Base Server improvements:
    - Added permissions for administration of clients, users, groups, roles and permissions.

# 0.32.4

- Build improvements:
    - `lz4-java` upgraded to 1.10.1

# 0.32.3

- Build improvements:
    - CVE-2025-12183:
        - Excluded vulnerable `lz4-java` library from transitive dependencies of `kafka-client`
        - Added patched fork of `lz4-java` library

# 0.32.2

- JAX-RS Base Server improvements:
    - Improves handling of Jersey `MultiException` to avoid excessive stack trace logging in this scenario
        - **NB** Users may also want to add `<logger name="org.glassfish.jersey.internal.Errors" level="OFF" />` to
          their Logback configuration to avoid Jersery logging the stack traces as well
    - Improves some error handling logging to include what HTTP method, and other relevant request details, led to the
      error
- Build improvements:
    - RDF-ABAC upgraded to 1.1.3
    - Various build and test dependencies upgraded to latest available.

# 0.32.1

- Kafka Event Source improvements:
    - Improves logging from `KafkaEventSource` and related classes so that all logging statements include a `[topics]`
      prefix to make it easier to disambiguate logging statements from different event sources.
    - Removed a lag related warning that has proved spurious in production workloads
- Build improvements:
    - Apache Commons Lang upgraded to 3.20.0
    - JWT Servlet Auth upgraded to 2.0.2
    - RDF ABAC upgraded to 1.1.2
    - Various build and test dependencies upgraded to latest available.

# 0.32.0

**NB** Release failed to due to bad Maven metadata state

# 0.31.1

- JWT Auth Common improvements:
    - Added `CachingUserInfoLookup` to add caching around an underlying lookup to reduce unnecessary network requests
      when several requests from the same user arrive at the same time
- JAX-RS Base Server improvements:
    - When new Authorization feature is enabled the `UserAttributesInitializer` now sets the `AttributesStore`
      implementation to `AttributesStoreAuthServer`
    - `UserInfoFilter` now passes user attributes to `AttributesStoreAuthServer` so that applications have access to the
       necessary attributes to make security label decisions when providing access to data
- Build and Test improvements:
    - Caffeine upgraded to 3.2.3
    - Jackson upgraded to 2.20.1
    - Various build and test dependencies upgraded to latest available.

# 0.31.0

- JWT Auth Common improvements:
    - Improved how policy is located for JAX-RS resources to ensure that policy for inherited methods is properly
      located when those methods are invoked on child resource classes which may be overriding policy at the class level
          - **BREAKING** `PolicyLocator` helper methods gained an additional `Class<?>` argument to support this, this
          is an internal implementation detail so shouldn't affect most users
- Build and Test improvements:
    - Airline upgraded to 3.2.0
    - Apache Jena upgraded to 5.6.0
    - Logback Classic upgraded to 1.5.20
    - OpenTelemetry SDK upgraded to 1.55.0
    - RDF ABAC upgraded to 1.1.1
    - Various build and test dependencies upgraded to latest available.

# 0.30.1

- JWT Auth Common improvements:
    - Improved various utility methods on the `Policy` class based on implementation experience
    - Added `TelicentRoles` and `TelicentPermissions` classes which provide constants related to standard roles and
      permissions within the Telicent Core platform
    - Added builder API for creating `UserInfo` instances, as well as generated utility methods
    - `AuthorizationResult` now provides reasons for both clients/end users and logging purposes, logging reasons may
      divulge details of the authorization policy and **MUST** only be used for logging/audit purposes.
- Build and Test improvements:
    - Upgraded Logback to 1.5.19
    - Upgraded Lombok to 1.18.42
    - Upgraded OpenTelemetry SDK to 1.54.1
    - Various build and test dependencies upgraded to latest available.

# 0.30.0

- Kafka Event Source improvements:
    - Fixed a bug where `KafkaConfiguration.OUTPUT_TOPIC` constant had the incorrect environment variable name.
    - Fix for a bug where trying to serialize `RdfPayload` back to Kafka where the event declares a `Content-Type`
      header for an RDF serialization that does not support `DatasetGraph` serialization would fail. Now provided the
      payload only contains a default graph in the dataset that graph will be successfully serialized. If it doesn't
      then the resulting Kafka `SerializationException` now has a clearer error message.
- JWT Auth Common improvements:
    - New abstract `TelicentAuthorizationEngine` and related helper classes for enforcing roles and permissions based
      authorization policies on Telicent applications
    - New `UserInfoLookup` API with concrete `RemoteUserInfoLookup` implementation for exchanging JWTs for User Info
      from an OAuth2/OIDC servers `/userinfo`, or equivalent, endpoint
- JAX-RS Base Server improvements:
    - When Authentication is enabled new Authorization and User Info Lookup features are also enabled
    - When configured via new `USERINFO_URL` environment variable a new request filter automatically retrieves User Info
      and adds it to the request properties.
    - Authorization policies are enabled by adding annotations to JAX-RS resource classes/methods as needed so
      applications can be safely upgraded without impact and enable authorization policies once they are ready
    - Clarified documentation around both Authentication and Authorization features
    - Removed long deprecated `development` (since `0.16.0`) authentication mode constants and related code
    - Authenticated requests can now have User Info automatically retrieved from a configured OAuth2/OIDC `/userinfo`
      and added to request attributes for other filters to use
    - `MockKeyServer` improvements:
        - Fixed a bug in `MockKeyServer` (used for authentication testing) that broke test isolation and could cause
          test classes to run successfully on their own but fail when run as part of a test suite
        - `MockKeyServer` now provides a `/userinfo` endpoint (see `getUserInfoUrl()`) which creates mock User Info
          responses based on the requests authenticated JWT injecting stub default `roles`, `permissions` and
          `attributes` values
        - **BREAKING** `MockKeyServer` moved AWS ELB endpoints to `/aws/{key}`, provided you were using the
          `registerAsAwsRegion()` method this should be transparent to you. If you were manually configuring custom AWS
          regions for tests you will need to adjust URLs accordingly.
- Build and Test improvements:
    - Adjusted Surefire configuration in some modules to eliminate Mockito related warnings
    - Adjusted Surefire configuration in some modules to ensure test coverage data is gathered and enforced
    - Improved test coverage in some modules where above adjustments showed coverage had fallen below intended levels
    - **BREAKING** Various build and test dependencies upgraded to latest available. This includes a change to Jackson
      version numbering which has now diverged between Jackson Core and Jackson Annotations, requiring the introduction
      of an additional version property in Maven for Jackson Annotations.
- CLI improvements:
    - Many CLI options now have equivalent environment variables that may be used to configure them without needing to
      explicitly specify them.

# 0.29.6

- Projector Driver improvements:
    - Optionally configurable log label for applications that run multiple `ProjectorDriver` instances to help
      distinguish log output from different projections.
- Build and Test Improvements:
    - Jackson upgraded to 2.20.0
    - Lombok upgraded to 1.18.42
    - OpenTelemetry SDK upgraded to 1.54.1
    - Various build and test dependencies upgraded to latest available

# 0.29.5

- Test improvements:
    - Added `LargeMessageKafkaTestCluster` to allow testing of messages up to 6MB in size.

# 0.29.4

- Updating Telicent HEADERS:
    - adding Distribution ID & Data Source Reference.
    - fixed a bug in CORS filtering that prevented allowed methods being recognised

# 0.29.3

- Minor Kafka improvements:
    - `AbstractReadPolicy` includes Kafka Consumer Group ID (if any) in logging of partition lag
    - `-t`/`--topic` option for CLI commands now permits comma separated lists of topics when specified via the `TOPIC`
      environment variable
    - CLI commands can now provide an application controlled default value to `KafkaOptions.getConsumerGroup()` to
      specify a more useful default group ID than the CLI command name derived one
- Build improvements:
    - Addressed some build warnings
    - Apache Commons IO upgraded to 2.20.0
    - Apache Jena upgraded to 5.5.0
    - Jackson upgraded to 2.19.2
    - Various build and test dependencies upgraded to latest available

# 0.29.2

- Projectors Core improvements:
    - Added a new `CircuitBreakerSink` that can be used to insert a circuit breaker into a pipeline.
- Projector Driver improvements:
    - Can now disable processing speed warnings for `ProjectorDriver` instances that will use low throughput event
      sources where processing speed is basically guaranteed to exceed remaining events.
- New `action-tracker` module
    - Provides an `ActionTracker` API that allow coordinating microservices to be made aware when the primary service is
      processing an action and react accordingly e.g. pause operations.
- CLI improvements:
    - New `ActionTrackerOptions` module that can be incorporated into CLI commands that allows microservices to obtain
      and use `ActionTracker` instances as required.
- Kafka Event Source improvements:
    - Fixed a bug where the `KafkaEventSource` could throw an error if trying to commit after being removed from a
      consumer group due to rebalance/timeout. In this scenario a warning is now logged and consumption resumes from
      the most recently committed offset upon the next `poll()` call.
- Build and test improvements:
    - Switched to new Maven Central publishing process
    - Airline upgraded to 3.1.0
    - Apache Commons Lang upgraded to 3.18.0
    - Caffeine upgraded to 3.2.2
    - Jackson upgraded to 2.19.1
    - JWT Servlet Auth upgraded to 1.0.3
    - OpenTelemetry SDK upgraded to 1.52.0
    - Various build and test dependencies upgraded to latest available

# 0.29.1

- Projectors Core improvements:
    - Fixed a bug where calling `ThroughputTracker.itemsProcessed(int)` with irregular increments could cause reporting
      to not trigger as intended
- Build and test improvements:
    - Upgraded Apache Kafka to 3.9.1
    - Upgraded OpenTelemetry SDK to 1.50.0
    - Upgraded various build and test dependencies to latest available

# 0.29.0

- Event Source Improvements:
    - **BREAKING** Introduced an `EventHeader` interface which the existing `Header` class implements
        - Various APIs that interact with `Event` have breaking signature changes on some methods to use the
          `EventHeader` interface rather than the `Header` implementation
        - Added new `RawHeader` implementation for event sources that treat header values as byte sequences e.g. Kafka
- Build and test improvements:
    - Apache Commons Collections upgraded to 4.5.0
    - Apache Commons IO upgraded to 2.19.0
    - Apache Jena upgraded to 5.4.0
    - Jackson upgraded to 2.19.0
    - JWT Servlet Auth upgraded to 1.0.1
    - Logback upgraded to 1.5.18
    - OpenTelemetry SDK upgraded to 1.49.0
    - Various build and test dependencies upgraded to latest available

# 0.28.2

- Build improvements
    - Updating Telicent Java Base Image - v1.2.5

# 0.28.1

- Kafka Event Source Improvements:
    - `KafkaTestCluster` improves how it creates and deletes topics during tests to ensure that topics are more reliably
      created and deleted as needed
    - `KafkaTestCluster` includes additional informative logging around topic creation and deletion to aid debugging
    - Fix a bug observed when running Surefire with multiple forks where `KafkaTestCluster` logging from different forks
      could be interspersed with each others leading to incoherent logs
- Projector Improvements:
    - Added `toString()` methods to most `Sink` implementations to improve developer debugging experience
- Projector Driver Improvements:
    - Added new `StallAwareProjector` interface that can optionally be implemented instead of base `Projector` interface
      if projectors want/need to be informed when projection stalls i.e. no new events are currently available
- Build and Test Improvements:
    - `SmartCacheCommandTester.runAsExternalCommand()` now includes the environment variables being set in the logged
      output and fixes an indentation error in the logged command arguments
    - Unnecessary `Thread.sleep()`'s removed from some test classes that should result in some reduction in build times
    - Upgraded Jackson to 2.18.3
    - Upgraded JWT Servlet Auth to 0.17.6
    - Upgraded Logack to 1.5.17
    - Upgraded SLF4J to 2.0.17
    - Upgraded various build and test dependencies to latest available

# 0.28.0

- Build and Test Improvements:
    - `SmartCacheCommandTester` adds support for easily running commands as external programs to allow writing
      integration tests that more directly represent how commands are run in deployments
    - Added default Maven Failsafe Plugin configuration and version control
    - Moved Code Coverage reporting and enforcement to `verify` phase in case any integration tests record additional
      test coverage data

# 0.27.1

- Build and Test Improvements:
    - Upgraded Apache Jena to 5.3.0
    - Upgraded Jakarta Validation to 3.1.1
    - Upgraded OpenTelemetry to 1.47.0
    - Upgraded OpenTelemetry Semantic Conventions to 1.30.1-alpha
    - Upgraded RDF ABAC to 0.73.4
    - Upgraded various build and test dependencies to latest available
    - Enabled Dependabot for Dockerfiles

# 0.27.0

- Event Source improvements:
    - `RdfPayload` has new `sizeInBytes()` method that exposes the raw byte sequence size, even if the byte sequence has
      been successfully deserialised and discarded.
- Kafka Event Source improvements:
    - Added new `KafkaReadPolicies.fromExternalOffsets()` static method that allows controlling the Kafka offsets from
      an external `OffsetStore`, rather than Kafka's Consumer Group offset tracking.
    - Added new `resetOffsets()` method to `KafkaEventSource` that allows resetting the offsets to either reprocess
      previous events, or skip over events, as desired.
    - `close()` is more tolerant of errors during closure and ensures that for all managed resources appropriate closure
      actions are taken.
- Projector Driver improvements:
    - `ProjectorDriver` explicitly logs unexpected errors that cause projection to be aborted
    - `ProjectorDriver` now provides additional get methods to allow inspecting some aspects of the driver
- Build and Test Improvements:
    - Further unit and integration test cases added around various `KafkaEventSource` behaviours

# 0.26.2

- Build improvements:
    - Fix some incorrect jaxrs-base-server dependency scope changes that could still cause runtime failures in some
      deployment scenarios
    - Jersey upgraded to 3.1.10
    - OpenTelemetry SDK upgraded 1.46.0

# 0.26.1

- Build improvements:
    - Revert incorrect movement of some jaxrs-base-server dependencies into test scope that was causing runtime failures

# 0.26.0

- Build improvements:
    - Revert upgrade to JAX-RS 4.0 as was causing cryptic build/runtime compatibility issues on some downstream projects
    - New `analyze.failOnWarnings` property can be overridden in modules/projects to skip `dependency:analyze-only` goal
      if the module/project is not yet ready for stricter dependency analysis.

# 0.25.2

- Build improvements
    - Minor dependency cleanup

# 0.25.1

- JAX-RS Base Server improvements:
    - Fixed a bug where `Problem` responses would default to `application/octet-stream` unexpectedly in some cases, it
      should now make best effort to conform to an appropriate `Content-Type` based on clients `Accept` header and any
      content negotation the JAX-RS framework has done prior to the problem being generated as a response.
        - A new `toResponse(HttpHeaders)` overload is added to facilitate this behaviour

# 0.25.0

- Projector improvements:
    - Added new `RejectSink` for explicitly rejecting items that don't match a filter condition.
- Event Source improvements:
    - Added new `EventHeaderSink` for modifying events by adding headers based upon generator functions, including
      built-in support for generating Telicent standard headers.
    - `TelicentHeaders` adds constants for more Telicent standard headers.
    - Adds missing documentation for the existing and new event sinks
- JAX-RS Base Server improvements:
    - Added support for serializing `Problem` response as plain text

# 0.24.2

- Projector improvements:
    - Added new `CleanupSink` to help with scenarios where a projection pipeline may require some `Closeable` resources
      that are not encapsulated in the pipeline itself, e.g. they're only used for initial setup/health probes. This
      new sink allows those to be encapsulated into a pipeline step so that however a pipeline exits it guarantees to
      `close()` those resources.
- Live Reporter improvements:
    - `LiveReporter` now logs a warning if destination sink fails to accept a heartbeat rather than aborting
      unexpectedly.
    - `LiveErrorReporter` now logs a warning if destination sink fails to accept an error report rather than erroring
      unexpectedly.
- Observability improvements:
    - `RuntimeInfo.printRuntimeInfo()` now includes available processors information.
- CLI improvements:
    - `LiveReporterOptions` now offers safer `teardown()` method that handles any unexpected teardown errors such that
      they don't confuse/hide the actual causes of the application termination. Old teardown methods are marked as
      `@Deprecated` with pointers to use the new method.

# 0.24.1

- Kafka Event Source improvements:
    - Improved `KafkaSink` error handling so any Kafka producer errors are reliably surfaced via `SinkException`'s when
      interacting with the sink
- CLI improvements:
    - `AbstractProjectorCommand` more proactively cancels the `ProjectorDriver` on receiving an interrupt, this mainly
      affected scenarios where a command was run in the background for integration tests
- Build improvements:
    - Apache Kafka upgraded to 3.9.0
    - Jackson upgraded to 2.18.1
    - Logback upgraded to 1.5.12
    - OpenTelemetry SDK upgraded to 1.44.1
    - Various build and test plugins upgraded to latest available

# 0.24.0

- Kafka Event Source improvements:
    - `KafkaTestCluster` abstract class now has a `getClientProperties()` method to supply a default set of additional
      client properties needed to connect to the Kafka cluster type being tested. This simplifies writing unit and
      integration tests against secure clusters in particular
- CLI improvements:
    - Fix several cases where extra Kafka configuration is not passed into ancillary components - Live Reporter and DLQs
    - `debug` CLI commands modified to work with secured Kafka configuration
- Build improvements:
    - Apache Jena upgraded to 5.2.0
    - Jersey upgraded to 3.1.9
    - JWT Servlet Auth upgraded to 0.17.4
    - Logback upgraded to 1.5.11
    - OpenTelemetry SDK upgraded to 1.43.0
    - RDF ABAC upgraded to 0.72.0
    - Various build and test dependencies upgraded to latest available

# 0.23.2

- JAX-RS Base Server improvements:
    - Improved error messages when API parameters are defined via `@BeanParam` annotated parameters
- Build improvements:
    - JWT Servlet Auth upgraded to 0.17.3
    - Various build and test dependencies upgraded to latest available

# 0.23.1

- Build improvements:
    - Addressing Trivy OOM errors in pipeline

# 0.23.0

- Kafka Event Source improvements:
    - **BREAKING:** `KafkaTestCluster` is now an abstract class, use `BasicKafkaTestCluster` for the default
      implementation of the interface
    - New `MutualTlsKafkaTestCluster` can be used to create a single node mTLS Authenticated Kafka Cluster provided
      that suitable Key and Trust Stores are generated
    - New `certs-helper` artifact provides helper scripts to enable generating these in other modules and test
      environments
- CLI improvements:
    - Added new `--kafka-login-type` option to select between different SASL mechanisms
    - Added new `--kafka-property` option to supply custom Kafka configuration properties directly at command line
    - Added new `--kafka-properties` option to supply Kafka properties file where more complex configuration is
      necessary, or users don't want to expose sensitive values in the CLI arguments
- Build improvements:
    - Excluded `protobuf-java` from transitive dependencies due to CVE-2024-7254 and adding explicit dependency on
      4.28.2
    - Removed `apache-jena-libs` from dependency management in favour of explicit dependencies on specific Jena
      libraries we use
    - JWT Servlet Auth upgraded to 0.17.0
    - Logback upgraded to 1.5.8
    - OpenTelemetry SDK upgraded to 1.42.1
    - RDF ABAC upgraded to 0.71.8
    - Various build and test dependencies upgraded to latest available

# 0.22.0

- JAX-RS Base Server improvements:
    - `ServerBuilder` now defaults to listening on `0.0.0.0`, i.e. all interfaces, rather than `localhost` which reduces
      inadvertent configuration errors where the server only listens on `localhost` and isn't accessible in some
      deployment scenarios e.g. running in a container.
    - `ServerBuilder` adds new `allInterfaces()` method to make it explicit that you want to listen on all interfaces
      when building your server.
    - New `RandomPortProvider` in `tests` module to make it easier to manage generating a sequence of psuedo-random port
      numbers to avoid port collisions between tests.
    - `AbstractHealthResource` now caches the computed `HealthStatus` for 30 seconds to remove the ability for a
      malicious user to DoS attack a server (and its underlying services where those are probed as part of computing the
      health status) via its `/healthz` endpoint.
    - **BREAKING:** `AbstractApplication` **MUST** now override a new `getHealthResourceClass()` method to supply either
      a resource class derived from `AbstractHealthResource` or `null` if it does not want to provide a `/healthz`
      endpoint. This change is designed to ensure that all application developers at least consider whether a health
      resource is needed and to ensure they receive the DoS attack mitigation also included in this release.
- Build improvements:
    - Removed unnecessary `logback.xml` from some library modules as these could conflict with application provided
      logging configurations
    - Removed Jetty dependency since only a tiny piece of utility code was being used and was replaced by usage of
      Apache Commons Lang
    - Apache Commons Lang upgraded to 3.17.0
    - Jersey upgraded to 3.1.8
    - JWT Servlet Auth upgraded to 0.16.0
    - Logback upgraded to 1.5.7
    - OpenTelemetry Agent upgraded to 1.33.6
    - OpenTelemetry SDK upgraded to 1.41.0
    - OpenTelemetry Semantic Convetions upgraded to 1.27.0-alpha
    - SLF4J upgraded to 2.0.16
    - Various build and test dependencies upgraded to latest available

# 0.21.2

- Build improvements:
    - Apache Commons Lang upgraded to 3.15.0
    - Apache Jena upgraded to 5.1.0
    - Apache Kafka upgraded to 3.8.0
    - Jetty upgraded to 12.0.12
    - JWT Servlet Auth upgraded to 0.15.3
    - OpenTelemetry Agent upgraded to 1.33.5
    - OpenTelemetry Semantic Conventions upgraded to 1.26.0-alpha
    - RDF ABAC upgraded to 0.71.4
    - Various build and test dependencies upgraded to latest available

# 0.21.1

- CLI improvements:
    - `HealthProbeServer` now runs on a background daemon thread with a more minimal thread pool footprint to improve
      health probe responsiveness and reduce resource consumption
    - `HealthProbeServer` now listens on `0.0.0.0` so is more reliably usable in containerised environments
- General improvements:
    - Several background threads that may be run by various APIs now explicitly set the thread name where possible to
      make it easier to debug applications using these features.

# 0.21.0

- CLI improvements:
    - New `cli-probe-server` module provides an embeddable `HealthProbeServer` that allows adding a minimalist HTTP
      server into CLI apps to provide suitable endpoints for Liveness and Readiness checks.
    - New `HealthProbeServerOptions` class in `cli-core` for adding this capability into your commands
    - **BREAKING** `AbstractProjectorCommand` now automatically includes `HealthProbeServerOptions` and sets up the
      server, derived classes need to implement a new `Supplier<HealthStatus> getHealthProbeSupplier()` method to supply
      a function that computes their applications readiness status.
- JAX-RS Base Server Improvements:
    - `HealthStatus` now provides a builder API
- Build Improvements:
    - Debug tools image now runs as `telicent-service` user instead of `root`
    - Jackson upgraded to 2.17.2
    - Jetty upgraded to 12.0.11
    - JWT Servlet Auth upgraded to 0.15.1
    - Apache Kafka upgraded to 3.7.1
    - Lombok upgraded to 1.18.34
    - OpenTelemetry upgraded to 1.40.0
    - Servlet API upgraded to 6.1.0
    - Various build plugins upgraded to latest available

# 0.20.2

- Build Improvements:
    - Nexus Staging plugin is now defined in a profile `telicent-oss` allowing it to be disabled for projects using this
      as a parent which don't wish to deploy via Sonatype OSS repositories

# 0.20.1

- JAX-RS Base Server Improvements:
    - `FallbackExceptionMapper` explicitly logs the stack trace for otherwise unhandled exceptions to aid in diagnosis
      of the underlying issues
- Build Improvements:
    - Upgraded various plugins to latest available

# 0.20.0

- Build improvements:
    - Reverted target JDK to 17 to increase portability
    - Upgraded JWT Servlet Auth to 0.15.0

# 0.19.0

- First public release to Maven Central
- Build improvements:
    - Added Maven GPG Plugin and Sonatype Nexus Plugin to facilitate release to Maven Central

# 0.18.1

- Build improvements:
    - Add some missing metadata towards meeting Maven Central release requirements
    - Jersey upgraded to 3.1.7
    - Jetty upgraded to 12.0.10
    - JWT Servlet Auth upgraded to 0.14.0
    - OpenTelemetry Agent upgraded to 1.33.3
    - OpenTelemetry upgraded to 1.39.0
    - RDF ABAC upgraded to 0.71.2
    - Various build plugins upgraded to latest available

# 0.18.0

- Bug Fixes:
    - Fixed a bug with how `PropertiesSource` resolves configuration values in some cases that could cause configuration
      to not be picked up correctly
- Build improvements:
    - Target JDK is now 21
    - JWT Servlet Auth upgraded to 0.12.0

# 0.17.0

- New `jwt-auth-common` module abstracts some constants and common configuration functionality out of
  `jaxrs-base-server` module to make it easier to reuse this in services that aren't using our JAX-RS base server.
    - **BREAKING** `AuthConstants` class moved to a new package in the `jwt-auth-common` module to avoid package overlap
      between this and the `jaxrs-base-server` module
- Build improvements:
    - Jetty upgraded to 12.0.8
    - JWT Servlet Auth upgraded to 0.11.1
    - OpenTelemetry upgraded to 1.38.0
    - Various test dependencies upgraded to latest available

# 0.16.1

- Build improvements:
    - Fix wrong dependency scope on some dependencies in the configurator module

# 0.16.0

- JAX-RS Base Server improvements:
    - `JwtAuthInitializer` refactored to utilise automated configuration support in `jwt-servlet-auth` libraries
    - JWT Authentication now supports additional configuration:
        - Default configuration amended to support common deployments better
        - Header Names and Prefixes used to detect and extract tokens may now be configured
        - Username claims may now be configured
    - New `MockKeyServer` in the `tests` module for creating a key server that can mock JWKS and AWS ELB key lookup and
      provide private keys for signing tokens in tests
    - Removed `development` mode authentication and authorization as it was fundamentally insecure and could lead to a
      false sense of security.
- Build improvements:
    - JWT Servlet Auth upgraded to 0.10.0
    - Logback upgraded to 1.5.6
    - OpenTelemetry upgraded to 1.33.2
    - RDF-ABAC upgraded to 0.71.0
    - Various plugins and test dependencies upgraded to latest available

# 0.15.1

- Logging improvements:
    - Standardised logging configuration for CLI tools
    - Reduced test logging to minimalise unnecessary build output
    - Added optional `logback-debug.xml` configuration file for use during tests via
      `-Dlogback.configurationFile=logback-debug.xml`
- Build improvements:
    - Various plugins and test dependencies upgraded to latest available

# 0.15.0

- Event Source improvements:
    - Malformed `RdfPayload`'s can also be written back to a Kafka topic as-is allowing them to be pushed to a DLQ for
      further analysis.
- CLI improvements:
    - **BREAKING** Type signature for `AbstractProjectorCommand.prepareDeadLetterSink()` changed to better reflect
      intended API usage and permit for creating multiple sinks for different points in the pipeline where desired.
- Build improvements:
    - Various dependencies upgraded:
        - Logback upgraded to 1.5.5
        - OpenTelemetry upgraded to 1.37.0
        - SLF4J upgraded to 2.0.13
        - Various plugins and test dependencies upgraded to latest available

# 0.14.1

- Event Source improvements:
    - `RdfPayload`'s are now lazily deserialized to avoid Kafka Head-of-Line blocking.
- Internal improvements:
    - Micro-optimisation of some internal logic to use more optimal code paths
- CLI improvements:
    - Some debugging scripts renamed to have explicit `.sh` extensions
- JAX-RS Base Server improvements:
    - `ServerBuilder` now exposes some ability to provide configuration around HTTP Header limits (quanity and size)
- Build improvements:
    - Various dependencies upgraded:
        - Apache Jena upgraded to 5.0.0
        - Jackson upgraded to 2.17.0
        - Jersey upgraded to 3.1.6
        - Jetty upgraded to 12.0.8
        - Kafka upgraded to 3.7.0
        - Logback upgraded to 1.5.3
        - OpenTelemetry upgraded to 1.36.0
        - Various plugins upgraded to latest available
        - Various test dependencies upgraded to latest available

# 0.14.0

- Build improvements:
    - Various dependencies upgraded:
        - Apache Jena upgraded to 5.0.0-RC1
        - Jetty upgraded to 12.0.6
        - JWT Servlet Auth upgraded to 0.8.0
        - OpenTelemetry upgraded to 1.35.0
        - RDF ABAC upgraded to 0.70.0
        - SLF4J upgraded to 2.0.12
        - Various test dependencies upgraded to latest available

# 0.13.4

- Minor non-breaking additional factory methods on metric events.

# 0.13.3

- Build improvements:
    - Various dependencies upgraded:
        - Jackson upgraded to 2.16.1
        - Jersey upgraded to 3.1.5
        - Jetty upgraded to 12.0.5
        - JWT Servlet Auth upgraded to 0.7.0
        - OpenTelemetry upgraded to 1.34.0
        - resilience4j upgraded to 2.2.0
        - SLF4J upgraded to 2.0.10
        - Various test dependencies upgraded to latest available
        - Various build plugins upgraded to latest available

# 0.13.2

- Build improvements:
    - Reverted maven-source-plugin due to a bug when doing a mvn release:perform

# 0.13.1

**NOTE** Due to a Maven plugin issue that causes mvn release:perform to fail 0.13.1 is not published as a release

- Build improvements:
    - Various dependencies upgraded:
        - resilience4j upgraded to 2.1.0
        - OpenTelemetry upgraded to 1.33.0
        - Airline upgraded to 3.0.0
        - Various test dependencies upgraded to latest available
        - Various build plugins upgraded to latest available

# 0.13.0

- Build improvements:
    - Various dependencies upgraded:
        - Apache Commons Lang upgraded to 3.14.0
        - Jackson upgraded to 2.16.0
        - Jersey upgraded to 3.1.4
        - Jetty upgraded to 12.0.4
        - Servlet API upgraded to 6.0.0
        - RDF ABAC upgraded to 0.50.0
        - Kafka upgraded to 3.6.1
        - Logback Classic upgraded to 1.4.14
        - OpenTelemetry upgraded to 1.32.0
        - Various build plugins upgraded to latest available
    - Added Cyclone-DX Plugin for generating Bill of Materials (BOM) for each module
- Event Source improvements:
    - Reverted `AbstractKafkaEventSourceBuilder.topic()` method to be consistent with pre 0.12.4 behaviour of setting a
      singular topic for the source
- CLI improvements:
    - Added new `-dlq`/`--dlq-topic` option for configuring a Dead Letter Topic for suitably enabled Kafka processing
      commands
- JAX-RS Base Server improvements:
    - Added new `MockAttributesServer` into the `tests` artifact for simpler testing of server applications that require
      an external authorisation source

# 0.12.5

- JAX-RS Base Server improvements:
    - Adds a new default filter into `AbstractApplication` declared classes so that any request failure (status >= 400)
      is explicitly logged with the failure reason (if available)
- Add CLI configuration parameters for DLQ topic, and provide a default implementation sink for indexing errors, when
  configured.

# 0.12.4

- Event Source Improvements:
    - New `OffsetStore` API for external offset storage
    - `KafkaEventSource`'s can now be configured with an external `OffsetStore` for use as offset storage in addition to
      the existing usage of Kafka consumer groups
    - A `KafkaEventSource` can now read from multiple topics
- Build Improvements:
    - Various dependencies updated to latest releases as appropriate

# 0.12.3

- Observability
    - Add events model to allow components' behaviour to be observed.
    - Add metrics model so components' processing can be observed as metrics.
    - Create `OpenTelemetryMetricsAdapter` to bridge our observable metrics to [Open
      Telemetry](https://opentelemetry.io/).

# 0.12.2

- Add dead letter queue message header, `TelicentHeaders.DEAD_LETTER_REASON`

# 0.12.1

- JAX-RS Base Server improvements:
    - Fix a bug where `ServerBuilder.contextPath()` could not be called with a plain `/` as the context path even though
      that is the default value indicating the root context.
    - Added a new `ServerBuilder.rootContextPath()` method to explicitly configure `/` as the desired context path.
- Build Improvements:
    - When `-DskipTests` is used on a build code coverage enforcement is now also skipped

# 0.12.0

- General Improvements:
    - Builder APIs that provide base classes now use self-referential type parameters to make their APIs more fluent and
      remove compiler constraints on calling the derived and base methods in any particular order.
    - `Sink` is now a Java `@FunctionalInterface` and has a default no-op `close()` implementation allowing simple sinks
      to be defined using lambdas.
    - Various dependencies upgraded to latest versions as appropriate.
- Event Source Improvements:
    - New `consumerConfig()` and `producerConfig()` methods on relevant builders to allow injecting arbitrary Kafka
      configuration properties.
    - New `plainLogin()` methods on relevant builders to allow providing credentials for Kafka clusters that enable
      authentication via Plaintext SASL.
    - New `SecureKafkaTestCluster` test harness for writing unit and integration tests against Kafka with Plaintext SASL
      login enabled.
    - `KafkaEvent` now exposes a `getConsumerRecord()` which provides access to the underlying Kafka `ConsumerRecord`
      instance where necessary.
- CLI Improvements:
    - `SmartCacheCommand` now provides `--verbose`, `--trace` and `--quiet` options that can reconfigure the root
      logging level at runtime. These are automatically provided to and honoured by any command that uses the
      `SmartCacheCommand` API to run itself. Since only the root logger level is changed any application logging
      configuration that explicitly sets the level for another logger remains honoured.
    - `SmartCacheCommand` processing will now dump runtime environment information (Memory, Java Version and OS) during
      command startup unless disabled via new `--no-runtime-info` option.
    - Added `--kafka-username` and `--kafka-password` options for supplying Kafka credentials for use with Plaintext
      SASL authentication.
    - **BREAKING** Deprecated `Defaults` class in favour of new `Configurator` API
- JAX-RS Base Server improvements:
    - Added `Accept`, `Content-Disposition` and `Content-Type` into `Access-Control-Allowed-Headers` response to CORS
      requests. While `Accept` and `Content-Type` were implicitly permitted due to the CORS safe-list not all values for
      those headers were permitted which prevented some APIs being called from a browser.
    - **BREAKING** Deprecated `CorsResponseFilter` in favour of `CrossOriginFilter` (from Jetty)
    - Added new `CorsConfigurationBuilder` for configuring CORS as desired.  `ServerBuilder` gains new `withCors()` and
      `withoutCors()` methods for passing in/manipulating this configuration as needed.
    - Default automatic server initialisation now includes printing runtime environment information (Memory, Java
      Version and OS).
- Debugging Improvements:
    - Packaged the `debug` CLI into a Docker image and provides some wrapper scripts for invoking common debug
      functionality needed by developers.
- New `configurator` module
    - Provides a minimalist lightweight abstraction for obtaining configuration values
    - Makes it much easier for developers to write unit and integration tests that require specific configurations

# 0.11.2

- Fix `KafkaEventSource` shutdown interruption being overly aggressive preventing actual graceful shutdown
- JaCoCo Code Coverage plugin configuration in parent `pom.xml` sets `append` to true so modules that run their tests
  via multiple independent Maven SureFire/FailSafe invocations have all their coverage collected and reported

# 0.11.1

- Event Source improvements:
    - `KafkaEventSource`:
        - Now handles a background thread calling `processed()` correctly by delaying offset commits until the thread
          that owns the underlying `KafkaConsumer` next accesses it.
        - Logging has been toned down to be less noisy at default log level (`INFO`) and some warnings are now issued
          less frequently
        - Topic existence checking used to avoid flooding the logs with Unknown Topic or Partition errors
        - Blocking `poll()` calls should be promptly interrupted when an application is shutting down
- Projector Driver changes:
    - **BREAKING**: Removed `pollWarnThreshold()` and associated logging from `ProjectorDriver` and its builder since
      this logging has proved to be unnecessary noise.
    - Toned down various aspects of the logging and made some statements be issued less frequently
- CLI Improvements:
    - If a projector command dies with an unexpected `Throwable` we now print the stack trace to standard error

# 0.11.0

- New `live-reporter` module
    - Provides a `LiveReporter` for reporting application status heartbeats for use by our Telicent Live monitoring
      application.
    - Provides a `LiveErrorReporter` for reporting application errors for use by our Telicent Live monitoring
      application.
- Event Source changes:
    - **BREAKING**: `event-source-file` module has refactored the internal implementation of `YamlEventSource` to reuse
      the Kafka serializers and deserializers to remove special case code. This involved some breaking changes to the
      internal APIs and implementations that are reflected elsewhere in these libraries.
        - Added a new `SingleFileEventSource` for special case of just ingesting a single file
        - Added a new `RdfFileEventSource` for ingesting plain RDF files (only `Content-Type` header derived from file
          format and no key support)
        - Added new `FileEventFormatProvider` interface driven by JVM `ServiceLoader` with `FileEventFormats` registry
- Projector Driver changes:
    - **BREAKING**: `ProjectorDriver` no longer has a public constructor and must now be built using a Builder pattern
      via `ProjectorDriver.create()`
    - **BREAKING**: Moved all driver related classes into `driver` package to avoid split package between this module
      and `projectors-core`
- CLI improvements:
    - Added new `--live-reporter`/`--no-live-reporter` option to relevant commands for enabling/disabling the new Live
      Reporter feature.
    - Added `--live-reporter-topic` and `--live-reporter-interval` options for configuring the Kafka topic to which
      status heartbeats are sent and how frequently they are sent.
    - Added `--live-bootstrap-servers` option for configuring the Kafka bootstrap topic for commands that wouldn't
      normally involve a Kafka connection.
    - Improved the restrictions related to configuring the event source, this should make it easier to use file event
      sources for testing when desired.
    - Added new `--source-file` option for providing a single file as an event source
    - Improved `--source-format` and `--capture-format` options to more actively reflect supported event file formats
- Base Server improvements:
    - Added new `RequestIdFilter` to the base application specification. This adds a `Request-ID` header to all HTTP
      requests and places it into the Logging `MDC` so logging configuration can include it in their patterns.
    - `CorsResponseFilter` now permits additional headers in pre-flight requests and responses.
    - When running in blocking mode on a background thread ensures that the server is stopped when that background
      thread is cancelled/interrupted
- **BREAKING**: `entity-collector` and `ies-configuration` modules removed:
    - These module have been migrated into the Smart Cache Search repository
- Dependencies
    - Various dependencies upgraded to latest minor/patch versions as appropriate

## 0.10.6

- Upgrade to jwt-servlet-auth 0.4.0
- JAX-RS Base Server improvements:
    - `JwtAuthEngineWithProblemChallenges` now supports configuring multiple possible authentication header sources
    - `JwtAuthInitializer` now defaults to supporting both `Authorization` and `X-Amzn-OIDC-Data` headers even when AWS
      token verification is not configured. AWS mode continues to only support `X-Amzn-OIDC-Data` header.

## 0.10.5

- **NB** Due to incorrect merge of 0.11.0-SNAPSHOT features into branch this release was removed

## 0.10.4

- Upgrade to rdf-abac 0.8.0

## 0.10.3

- Entity Collector changes:
    - Added new `PrimaryImageConverter`

## 0.10.2

- Entity Collector changes:
    - `MetadataConverter` can now exclude the usage of `GeneratedAtConverter` which can lead to making every generated
      document unique leading to unnecessary document processing

## 0.10.1

- Entity Collector changes:
    - `Ies4DocumentProviderV1` and `Ies4DocumentProviderV2` documentation updated to reflect some practical experience
      of their usage.

## 0.10.0

- Dependencies
    - Bump various dependencies and Maven plugins to latest available releases
- Event Source improvements:
    - Added new `RdfPayload` container type that can hold either an additive RDF Dataset or a mutative RDF Patch
    - Corresponding Kafka serializer/deserializer support for the new type
    - New `KafkaRdfPayloadSource` and corresponding builder
- Entity Collector improvements:
    - `EntityCentricProjector` now operates over events with `RdfPayload` value
    - `EntityToMapSink` now preserves the input `Entity` value as the key of the output event
    - New `EntityDocumentFormatProvider` interface for providing `ServiceLoader` driven selection of desired output
      document format expressed as a set of `EntityMapOutputConverter` instances
    - New `EntityToMapOutputConverter` implementations for adding metadata to generated documents
- CLI improvements:
    - `AbstractKafkaRdfProjectionCommand` now defined in terms of `RdfPayload` instead of `DatasetGraph`
    - `SmartCacheCommandTester` now captures standard output and error for each test to files, or optionally tee's them
      directly to actual standard output and error to aid in debugging failing tests

## 0.9.0

- Removed Prometheus Metrics in favour of Open Telemetry, added a new `observability-core` module to provide some helper
  utilities around this
- Added a new `/version-info` endpoint to the `jaxrs-base-server`
- `entity-collector` improvements:
    - Added `hasAnyLiterals()` method to `Entity` class
    - Added new `EntityToMapOutputConverter` implementations that produce more upsert friendly document structures
- CLI improvements:
    - `cli-core` tests classifier artifact now provides a framework for writing unit test cases around CLI commands via
      `SmartCacheCommandTester`
    - Projector commands now have a configurable `--poll-timeout` option available to configure how long to wait on each
      `poll()` call to the underlying `EventSource`
- `event-source-kafka` improvements:
    - Added a `KafkaSink` for writing `Event` instances back to Kafka
    - Added a `KafkaTestCluster` into the tests classifier artifact that provides a simple test Kafka cluster via Test
      Containers
    - Fixed a bug where offsets were not correctly committed on `close()` if a `KafkaEventSource` was in auto-commit
      mode and the source was closed precisely when its internal events buffer was empty

## 0.8.7

- Fix bug with automatic configuration of Hierarchy Lookup URL by `UserAttributesInitializer`

## 0.8.6

- Fix bug with default labels not being fully realised in entity to document conversions which can potentially result in
  subsequent overwriting of default labels
    - Also ensures `PrimaryNameConverter` includes fine-grained security labels in its output

## 0.8.5

- Add new `PrimaryNameConverter` for outputting top level `primaryName` field in entity to document pipelines

## 0.8.4

- The `AbstractHealthResource` in `jaxrs-base-server` module now protects against bad derived implementations that fail
  to generate a suitable `HealthStatus` object generating an appropriate 503 Service Unavailable when this is the case
- Upgrade rdf-abac dependency to 0.6.0

## 0.8.3

- Upgrade rdf-abac dependency to 0.5.0
- Added support for plaintext event capture format

## 0.8.2

- Fix `--capture-format` option not generating the correct file extension on event files when using `YAML_GZ` as the
  format

## 0.8.1

- Simplified some APIs around event capture
    - `FileEventReader` and `FileEventWriter` merged into a single interface
    - Added a `GZipEventReaderWriter` as a decorator that compresses and decompresses events with GZip
    - New `CapturingEventSource` as a decorator around another `EventSource` to more cleanly introduce the event capture
      sink

## 0.8.0

- Add Fluent `SinkBuilder` API to make defining pipelines easier
- In `jaxrs-base-server` the `HealthStatus` and `Problem` model classes are now fully deserializable
- `EventSource` now has a `processed()` method that can be called to indicate when events have actually been processed
  allowing implementations to delay relevant state storage e.g. committing Kafka offsets
    - New `EventProcessedSink` as a terminal sink that calls this
- `Event` can now optionally provide a reference back to its `EventSource`
- Fixed some corner case bugs with `KafkaEventSource` and `KafkaReadPolicy` implementations:
    - If re-assigned the same partition multiple times during application lifetime don't seek multiple times
    - Ensure underlying `KafkaConsumer` is explicitly closed when the event source is closed
- Added a `FileEventSource` that supports replaying events from files on disk
    - Added an `EventCapturingSink` for capturing events for later replay
    - Added a `--source-directory` and `--capture-directory` option to abstract commands in `cli-core` that enables this
      as an event source and/or a capture target

## 0.7.2

- Bug fix around handling of namespace prefixes in relation to security labels graph processing

## 0.7.1

- Ensure default security labels are stored with each portion of the document so if defaults change in future events the
  previously applied labels are not overridden

## 0.7.0

- Entity Collector Changes
    - `EntityData` now stores values as `SecurityLabelledNodes` that allow attaching a security label to each node
    - Various `EntityToMapOutputConverter` instances are now able to include security labels in their output
- `ServerBuilder` can now optionally exclude some paths from authentication e.g. `/healthz`

## 0.6.1

- Fixed JAX-RS Base Server not supporting encoded slashes in URIs which is needed as often our IDs are URIs which we
  percent encode for use in an API call and this bug was preventing that from working

## 0.6.0

- Added a new `jaxrs-base-server` module for rapidly spinning up new JAX-RS Server applications
    - Provides a `ServiceLoadedServletContextInitialiser` which means only a single `ServletContextListener` need be
      registered in an application to pull in all the common configuration listeners
        - Includes listeners for setting up JWT Authentication and User Attribute Authorization
    - Provides `Problem` and a selection of base `ExceptionMapper`'s for consistently reporting errors as RFC 7807
      Problem data structures
    - Provides base classes for easily creating JAX-RS server instances for testing and runtime deployment
- Improved Kafka lag instrumentation and reporting
    - `EventSource` can now report its remaining events (if known and/or calculable)
    - `KafakEventSource` and its subclasses will now regularly report current read positions for all assigned partitions
      at a configurable interval (default 1 minute)
    - `ProjectorDriver` checks and reports remaining events when encountering a stall (no events received after
      blocking)
    - New `PeriodicAction` class to avoid flooding the logs with low lag warnings when an application is caught up
- Added Prometheus metrics support to relevant APIs
    - `ThroughputTracker` now reports items received, processed and processing rate
    - `KafkaEventSource` (and derived types) report poll timings, fetch sizes (in number of events) and current lag
    - `cli-core` module now includes `PrometheusOptions` on `SmartCacheCommand` that allows any CLI to opt into exposing
      Prometheus metrics
    - `jaxrs-base-server` module has opt-in support for collecting HTTP request metrics and exporting Prometheus metrics
      from the server
- Fluent API Improvements
    - `ThroughputTracker`'s are now defined via a fluent builder interface
    - `KafkaEventSource` (and derived types) are now defined via a fluent builder interface
- Entity Collector Improvements
    - All `EntityToMapOutputConverter` implementations omit their output field if they generate no output for a given
      entity.
    - `IesTypeSelector` handles some special cases that come up when working with IES knowledge

## 0.5.0

- Introduced an `Event` interface that is now returned from an `EventSource`
    - This provides access to event headers as well as both the key and value
    - `EventSource` must now take both a key and value type parameter
    - Various other types have additional type parameters in order to satisfy this new contract
    - Added `EventKeySink` and `EventValueSink` for transforming from an event to just its key/value
- Added new `KafkaDatasetGraphSource` and associated `DatasetGraphDeserializer`
    - Deprecated the existing `KafkaGraphSource`
- Entity Collection APIs refactored to operate over `Event` instances
    - `Entity` may now have a security labels associated with it
    - `EntityCentricProjector` now operates over `Event<TKey, DatasetGraph>` and projects `Event<TKey, Entity>`
    - `EntityToMapSink` now operates over `Event<TKey, Entity>` and outputs `Event<TKey, Map<String, Object>>`
        - `SecurityLabelsConverter` for outputting security labels
    - `EntitySelector.select()` now takes in security labels as well as the graph to select entities from

## 0.4.0

- Renamed `EventSource.availableInFuture()` to `EventSource.isExhausted()` and clarified associated documentation and
  usage examples

## 0.3.1

- Improved type safety of some `Sink` implementations by providing explicit generic type parameters

## 0.3.0

- Search API moved out of this repository
- Initial documentation provided

## 0.2.0

- Split out into separate repository
- Removed ElasticSearch implementation from this repository

## 0.1.0

- Initial API definitions for common Smart Cache functionality
    - Event Sources
    - Projectors and Sinks
    - Entity Collection
    - Search index management, indexing and search
    - Configurability for all the above
- ElasticSearch Indexing pipeline built upon these APIs
