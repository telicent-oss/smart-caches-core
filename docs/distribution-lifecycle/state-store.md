# Application distribution lifecycle state stores

The original JSON `AppDistributionLifecycleStoreFile` is retained unchanged and marked `@Deprecated`.
Its builder, persistence format and Core factory remain available for compatibility. Application
wiring uses the existing `HibernateDistributionLifecycleStateStore` from Smart Cache Storage's
`distribution-state-hibernate` module. The storage implementation and schema migrations are used as-is.
Core adds no new store, database driver or JSON importer.

## Application wiring

Applications declare a dependency on
`io.telicent.smart-caches.storage:distribution-state-hibernate`, using an existing release, and
construct:

```java
new HibernateDistributionLifecycleStateStore(
        H2Configuration.prepareFileConnectionProperties(DatabaseConfiguration.fromConfigurator(), null));
```

Set `DATABASE_NAME` to a dedicated absolute H2 database base path, such as
`/data/lifecycle/smart-cache-search-api`. H2 creates `/data/lifecycle/smart-cache-search-api.mv.db`.
Persist the containing directory, make it writable by the application, and give every independently
running service its own database location. The driver is provided transitively by Storage's
`hibernate` module; apps do not need a separate H2 dependency. Do not supply `DATABASE_JDBC_URL`:
the existing H2 file helper rejects explicit URLs. That helper supplies its own local H2 credentials;
applications do not add a separate generated-credential or encryption mechanism.

Query filtering is unchanged: data security plugins still read the JSON file named by
`DISTRIBUTION_LIFECYCLE_STATE_FILE` through `DistributionLifecycleStateFile`. An application whose
filters need its tracker's state publishes it to that file itself. Smart Cache Graph does this with a
lifecycle listener that writes only the current state of each distribution, rather than the full
lifecycle history, and coalesces bursts of events into a single write. Core's existing
`DistributionLifecycleStateStore` interface and replay policy are unchanged, and no Smart Cache Storage
changes are required.

## Rollout and state rebuild

There is no automatic JSON migration. Stop the old instance, retain its state as a rollback backup,
configure a new H2 database location and start the upgraded application.

An empty store makes the lifecycle tracker replay the Distribution Lifecycle topic from the beginning,
even if Kafka's committed consumer offsets are already at the end. Readiness must wait for catch-up.
The topic must retain all lifecycle history needed to reconstruct current state. Where that history
is unavailable, migration or seeding must be handled by the application before rollout.

A retained copy of the old JSON state file stops receiving updates. Rolling back after processing new
events requires a consistent state/consumer-offset restore or sufficient replay; stale files are not
current snapshots. Back up Hibernate database files only while the application is stopped.
