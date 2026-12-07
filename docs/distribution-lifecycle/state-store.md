# Application distribution lifecycle file store

`AppDistributionLifecycleStoreFile` in Core's `distribution-lifecycle` module is the standard application
store. Its existing builder and constructor signatures now use embedded JDBC H2 internally. The existing
`DistributionLifecycleConfiguration.createStateStore(application)` factory constructs it directly.
There is no provider discovery, separate Storage module or backend-selection setting. Graph, Search and
Documents obtain H2 through the same API they already use. The central service's Hibernate store remains
separate and unchanged.

```java
var store = AppDistributionLifecycleStoreFile.builder()
        .app("your-app-id").stateFile(new File("/data/lifecycle-state.json")).build();
```

## Dependencies and runtime behaviour

The implementation uses standard JDBC and the H2 driver, with no Hibernate, Flyway, HikariCP,
Hypersistence or PostgreSQL dependency. Core already supplies its lifecycle classes, Jackson and Commons
Lang. The only added external runtime JAR is H2 (about 2.57 MiB). One connection serves serialized mutations;
there is no pool or ORM initialization. This is a JAR-footprint measurement, not a heap/RSS estimate.

The small, versioned schema is created with idempotent DDL before the first transactional import.
Existing initialized databases are checked for ownership, supported version, required tables and
required columns before any schema creation. Missing tables or columns are startup errors, not an
invitation to recreate empty tables and lose progress. Unknown versions and unrelated databases are
also rejected. Empty, unowned remnants of an interrupted first initialization can be completed safely.

Each mutation commits with H2 `WRITE_DELAY=0` before changing the in-memory state. Actions update an
individual history row and distribution state; acknowledgements update one application-state row;
ingest statuses update only changed partition rows. Offset maps are updated in place after commit
under the same monitor used by offset readers. Snapshot getters still copy the result requested by
the caller. Distribution-state lookups used by ingestion do not acquire the persistence monitor or
open transactions. A failed commit stops the store from serving a potentially stale memory view.

## State location and migration

`DISTRIBUTION_LIFECYCLE_STATE_FILE=/data/state.json` identifies the legacy JSON path. JDBC H2 stores
its state in `/data/state.json.h2.mv.db`, with `.h2.app.lock` for exclusive process ownership,
`.h2.password` for per-store JDBC credentials, and `.h2.initialised` to remember that this location
has been initialized. Mount the containing directory on persistent local storage and give each
process its own location. Keep the credential and initialization marker with the database.
If the database is subsequently lost, retained JSON is not re-imported: the store
starts empty so the lifecycle tracker replays the topic from the beginning.

Stop the old JSON writer before migration; do not run old and new versions against the same state location.
Legacy JSON is imported once, in the same transaction as the application owner and schema version.
Its existing temporary/backup recovery rules apply. A failed import rolls back all rows and can be
retried. The JSON is retained without further updates. `clear()` retains the ownership/version markers
and does not re-import legacy state. Identifiers use unbounded H2 VARCHAR columns, avoiding the old
Hibernate schema's 500-character distribution-ID limit.

The original JSON is an import source and retained backup, not a live snapshot after migration. Older
application versions reading that JSON require a proper export or state rebuild/replay before downgrade.
Stop the application before backing up or moving the database. Earlier experimental Hibernate app
databases are rejected; the supported migration source is the production JSON format.

### Upgrading an existing application

No SQL or standalone conversion script is required. Migration runs when the upgraded application
opens its existing `AppDistributionLifecycleStoreFile`.

1. **Stop the old application instance.** Ensure no old writer is still using this state location.
   Container rollouts must stop that writer before starting the replacement against the same volume.
2. **Back up the stopped application's state.** Copy the original JSON and any `.tmp`/`.bak` recovery
   files that exist. Keep the backup separately from the working directory.
3. **Keep the existing configuration.** Retain the same application ID, Kafka source/consumer
   configuration and `DISTRIBUTION_LIFECYCLE_STATE_FILE` value, for example `/data/state.json`.
   The configured path remains the JSON path; the implementation appends the H2 filename suffix.
   Ensure the new Core dependency and its transitive H2 driver are included in the application package.
4. **Persist the whole parent directory.** It must be writable and have room for both the retained JSON
   and the new database. A mount containing only the JSON file does not persist the new sibling files.
5. **Start the upgraded application.** On first open it reads the JSON, recovers from `.tmp`/`.bak` if
   needed, verifies the application ID, then imports actions, current distribution states,
   acknowledgement states, ingest offsets and source identity in one transaction. It commits the
   ownership/version metadata in that same transaction, then writes the initialization sidecar.
6. **Verify normal startup and lifecycle readiness.** For `/data/state.json`, expect:

   ```text
   /data/state.json                 retained legacy JSON
   /data/state.json.h2.mv.db        live H2 database
   /data/state.json.h2.initialised  initialization marker
   /data/state.json.h2.app.lock     ownership-lock file
   /data/state.json.h2.password     generated database credential
   ```

   Check the application's normal lifecycle readiness after topic catch-up, rather than using file
   presence alone as proof of success. Subsequent starts read H2 and do not repeat the JSON import.

If import fails, startup fails and the import transaction rolls back. Leave the files in place,
correct the reported problem and retry. A crash after the import commit but before sidecar creation
is also retryable: committed ownership metadata prevents duplicate import. A damaged existing H2
schema requires a consistent database restore or a deliberate state rebuild with sufficient retained
topic history; startup will not silently replace missing tables or fall back to stale JSON.

The retained JSON stops updating once H2 is in use. Rolling back after new events have been processed
requires a consistent state/consumer-offset restore or a suitable full replay, rather than merely
starting the older binary against that JSON. Keep the backup until the upgraded deployment is verified.

### Database credentials

Each store generates a random 256-bit JDBC password and persists it atomically in
`<state-path>.h2.password`. No new application configuration or explicit H2 dependency is required.
On POSIX filesystems the new credential file is created readable/writable only by its owner (`0600`).
On other filesystems, restrict the containing directory's inherited access controls to the application
identity. Credentials are not logged or placed in the JDBC URL.

Persist and back up the credential file together with the stopped database and initialization marker.
A lost or incorrect credential cannot reset an already password-protected database; restore its
matching credential backup. JDBC authentication is not database-file encryption, so protect access to
both the database and credential files with filesystem permissions.

Existing passwordless H2 stores are upgraded automatically: startup authenticates the old database,
validates its ownership and schema, then sets the generated password before loading or serving state.
This narrow compatibility path is the only passwordless connection, with a documented local Sonar
suppression. New stores always open with a non-empty password. A crash before the password upgrade
finishes is retryable with the generated credential sidecar left in place.

### Retiring JSON migration support

All production JSON migration logic lives in the package-private
`LegacyAppDistributionStateMigration`: discovery, `.tmp`/`.bak` recovery, the old JSON model,
import SQL and unknown-timestamp provenance. It uses the caller's transaction, and never commits,
closes the connection or writes H2 ownership metadata. Normal H2 persistence does not call into it.

Once direct upgrades from JSON-only deployments are no longer supported:

1. Remove the marked `LegacyAppDistributionStateMigration.importIfPresent(...)` block in
   `AppDistributionLifecycleStoreFile.initialise()` and delete the migration class.
2. Remove migration-specific tests and update the upgrade instructions. Keep the H2 restart,
   ownership, rollback, schema-validation and database-loss tests. `LegacyJsonStore` and the growth
   benchmark are test-only historical baselines and can be retained independently.
3. The store's public `TMP_EXTENSION`/`BAK_EXTENSION` constants are compatibility constants only;
   the migration class owns its own suffixes. Remove the public constants only when API compatibility
   permits it.

Keep the initialization marker and ordinary H2 initialization/ownership checks during this removal;
they are outside the migration boundary. Existing H2 databases need no conversion. Do not delete
existing state files or provenance metadata as part of removing the code. If automatic migration is
removed, JSON-only installations will need to upgrade through a migration-capable release first.

## Timestamp provenance

Legacy JSON has neither per-action timestamps nor acknowledgement update times. Imported action and
acknowledgement rows therefore have `last_updated = NULL`, and metadata records
`legacyTimestampPolicy=unknown`. Import time is never presented as original event time. A subsequent
acknowledgement transition gets a real update timestamp, persisted with nanosecond precision and
returned by `getApplicationStateLastUpdated()`. New action rows also receive their actual storage time.
Duplicate acknowledgements do not rewrite timestamps. Future retention must explicitly handle unknown
ages and exclude them from automatic age-based deletion unless an approved policy says otherwise.

## Growth benchmark

Run from the Core checkout:

```bash
bash benchmarks/run-growth-benchmark.sh /tmp/lifecycle-growth-results
```

This packages the lifecycle module and the benchmark module, then runs each backend sequentially
from the shaded `benchmarks/target/benchmarks.jar` in two fresh standalone JVMs with
`-Xms512m -Xmx512m`. It saves raw CSV files, stderr diagnostics and the Java version. The benchmark's
NOP logging provider keeps application logging out of timed writes.
To vary the sample count or sizes, invoke the Java main class directly or edit the script arguments.

The main class is `io.telicent.smart.caches.benchmarks.AppLifecycleStoreFileBenchmark`. It lives in
`benchmarks/src/main/java` and reuses `LegacyJsonStore` from the lifecycle test JAR; production
lifecycle artifacts do not contain the benchmark or the old JSON implementation.

The main class arguments are `<h2|file> <samples> <sizes...>`. Run each backend in a separate JVM
and repeat the process. The first argument after the backend is the number of measured transitions per case.
Each measured transition consists of one action, a Requested acknowledgement and a Completed
acknowledgement. Arrays of identical events/acknowledgements are prepared before timing.

There are two cases at each size: activation of Registered distributions, and deletion of Active
distributions in a history where 90% are already Deleted. The latter seeds Registered and Active
history for all distributions plus Deleted history for 90%, rather than starting with small actions
and no deletion history. Seeding/import is off-clock; startup/import and restart times are recorded
separately. Each backend gets five off-clock warmup rounds of 100 transitions per path at 1,000 distributions
(1,000 transitions / 3,000 mutations total). CSV reports history
count, file size, transition mean/p50/p95, mean per mutation, restart latency and lookup time over
precomputed IDs. Temporary stores are deleted after each case.

This is a fixed-workload growth comparison, not Rob's JMH `LoadOnceBenchmark` (which is absent from
this checkout), and does not reproduce the ticket's deployment, exact payloads, disk or queueing.
Remaining changes between sizes can still include JVM and filesystem effects. Do not interpret a
falling H2 row as a scalability trend or these microbenchmarks as end-to-end propagation timings.

### Recorded results

These measurements were recorded on the same JDBC persistence code before its consolidation into
`AppDistributionLifecycleStoreFile`. The schema, mutation logic and fixed workloads are unchanged;
JSON is now available only as a test fixture for this comparison.

Two sequential fresh JVM runs per backend, Corretto OpenJDK 22.0.2 on macOS/aarch64,
512 MiB initial/maximum heap, 100 measured transitions per case. The ranges below are the
minimum and maximum **per-fork means**, in milliseconds per complete transition (three mutations).
[Raw measurements](tc-578-h2-growth.csv) include p50/p95, sizes and startup/restart times.

| Distributions | Activation: JSON | Activation: JDBC H2 | Deletion: JSON | Deletion: JDBC H2 |
| ---: | ---: | ---: | ---: | ---: |
| 1,000 | 8.691–21.576 | 0.137–0.149 | 16.216–27.278 | 0.132–0.142 |
| 4,000 | 18.935–29.976 | 0.137–0.140 | 44.753–50.970 | 0.137–0.142 |
| 10,000 | 42.659–49.162 | 0.129–0.143 | 103.158–105.549 | 0.123–0.140 |
| 20,000 | 86.014–91.929 | 0.117–0.125 | 196.577–208.801 | 0.130–0.138 |

The deletion seed at 4k distributions is about 5.2 MB; at 20k it has 58k historical action rows
and is about 26.1 MB. The H2 write timings are approximately flat across these cases after warmup;
small differences and remaining decreases are not evidence that a larger store becomes faster.
JSON transition costs increase with the larger serialized history. Absolute timings differ from
the ticket and should not be treated as a reproduction of its propagation latency.

## Follow-up ticket draft: lifecycle history retention and bounded startup

**Project:** TELICENT CORE TEAM. **Related issue:** TC-578. **Suggested title:**
`[core] Bound lifecycle history growth and startup cost with a safe retention policy`.

Incremental persistence removes whole-store rewrites, but the app store still loads/deserializes all
action rows at startup and retains all action history in memory. History and restart cost therefore
remain unbounded. Define and implement retention separately from TC-578.

Acceptance criteria:

- Measure restart time, heap and disk growth at 20k, 100k and larger representative event histories.
- Define retention eligibility across all relevant applications; unfinished/failed work must remain
  available for restart and retry, and missing acknowledgements must never imply completion.
- Preserve current distribution state and Deleted tombstones so deleted data cannot become ingestible
  or visible again. Preserve source identity, ingest offsets and required idempotency/replay guarantees.
- Define historical API expectations, audit/export needs and handling of replay after Kafka state loss
  or source identity changes before deleting history.
- Distinguish known storage/update times from imported unknown ages. Exclude NULL/unknown timestamps
  from automatic age-based deletion until an explicit migration/retention policy permits it.
- Prefer bounded/lazy history loading where compatible with the contract; prove concurrent retention,
  crash recovery and retries are safe with a documented transactional design.

This is a draft, not a created Jira issue. It can be copied into Jira manually.
