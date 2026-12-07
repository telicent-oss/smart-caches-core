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
package io.telicent.smart.cache.distribution.lifecycle.store.apps;

import io.telicent.smart.cache.distribution.lifecycle.ApplicationState;
import io.telicent.smart.cache.distribution.lifecycle.DistributionLifecycleState;
import io.telicent.smart.cache.distribution.lifecycle.LifecycleEventRejectedException;
import io.telicent.smart.cache.distribution.lifecycle.events.IngestStatus;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAcknowledgement;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.DistributionOffsets;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.LifecycleActionFingerprint;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.PartitionOffsets;
import io.telicent.smart.cache.payloads.Envelope;
import org.apache.commons.lang3.StringUtils;

import lombok.Builder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-owner application store with incremental JDBC persistence and in-memory lifecycle reads.
 * One connection serves serialized mutations; no ORM or connection pool is needed. All writes commit
 * before publication. Offset mutations and offset reads share the store monitor, while lifecycle
 * lookups remain independent of disk writes. History is loaded on startup; retention is separate work.
 */
public class AppDistributionLifecycleStoreFile extends AbstractAppDistributionLifecycleStore {
    /** Legacy temporary JSON extension, retained for recovery compatibility. */
    public static final String TMP_EXTENSION = ".tmp";
    /** Legacy backup JSON extension, retained for recovery compatibility. */
    public static final String BAK_EXTENSION = ".bak";
    private static final String SCHEMA_VERSION = "1";
    private static final Map<String, String> SCHEMA_QUERIES = Map.of(
            "DLS_META", "SELECT meta_key, meta_value FROM DLS_META WHERE 1 = 0",
            "DLS_ACTIONS", "SELECT sequence_id, event_id, action_json, last_updated FROM DLS_ACTIONS WHERE 1 = 0",
            "DLS_DISTRIBUTIONS", "SELECT distribution_id, lifecycle_state FROM DLS_DISTRIBUTIONS WHERE 1 = 0",
            "DLS_ACKS", "SELECT event_id, app_state, last_updated FROM DLS_ACKS WHERE 1 = 0",
            "DLS_OFFSETS", "SELECT distribution_id, partition_id, ingest_offset FROM DLS_OFFSETS WHERE 1 = 0");
    private static final Map<String, String> COUNT_QUERIES = Map.of(
            "DLS_META", "SELECT COUNT(*) FROM DLS_META",
            "DLS_ACTIONS", "SELECT COUNT(*) FROM DLS_ACTIONS",
            "DLS_DISTRIBUTIONS", "SELECT COUNT(*) FROM DLS_DISTRIBUTIONS",
            "DLS_ACKS", "SELECT COUNT(*) FROM DLS_ACKS",
            "DLS_OFFSETS", "SELECT COUNT(*) FROM DLS_OFFSETS");
    private static final String[] CLEAR_STATEMENTS = {
            "DELETE FROM DLS_ACKS", "DELETE FROM DLS_OFFSETS", "DELETE FROM DLS_ACTIONS", "DELETE FROM DLS_DISTRIBUTIONS"
    };
    private final Connection connection;
    private final FileChannel lockChannel;
    private final FileLock ownershipLock;
    private final Map<UUID, Instant> appStateUpdated = new ConcurrentHashMap<>();
    private boolean resourcesClosed;

    /**
     * Opens the store, atomically importing legacy JSON on the first use of this location.
     * @param app Application identifier
     * @param stateFile Original JSON state location; H2 uses a sibling .h2.mv.db file
     */
    @Builder
    protected AppDistributionLifecycleStoreFile(String app, File stateFile) {
        super(app);
        File canonical = prepareLocation(stateFile);
        Connection opened = null;
        FileChannel channel = null;
        FileLock lock = null;
        try {
            channel = FileChannel.open(new File(canonical + ".h2.app.lock").toPath(),
                                       StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = acquireLock(channel, canonical);
            File initialised = new File(canonical + ".h2.initialised");
            boolean existingDatabase = new File(canonical + ".h2.mv.db").exists();
            AppDistributionStoreCredentials credentials = AppDistributionStoreCredentials.load(canonical);
            opened = credentials.open(canonical);
            this.connection = opened;
            this.lockChannel = channel;
            this.ownershipLock = lock;
            prepareSchema(existingDatabase && initialised.exists());
            credentials.protect(opened);
            opened.setAutoCommit(false);
            initialise(canonical, !initialised.exists());
            markInitialised(initialised);
            load();
        } catch (IOException | SQLException | RuntimeException e) {
            RuntimeException cleanupFailure = closeResources(opened, lock, channel);
            if (cleanupFailure != null) { e.addSuppressed(cleanupFailure); }
            throw new IllegalStateException("Unable to open application lifecycle state store " + stateFile + ": " + e.getMessage(), e);
        }
    }

    private static File prepareLocation(File stateFile) {
        Objects.requireNonNull(stateFile, "State store file cannot be null");
        final File canonical;
        try {
            canonical = stateFile.getCanonicalFile();
            if (canonical.isDirectory() || canonical.getPath().contains(";")) {
                throw new IllegalArgumentException("Invalid lifecycle state location: " + canonical);
            }
            Files.createDirectories(canonical.getParentFile().toPath());
        } catch (IOException e) {
            throw new IllegalArgumentException("Unable to prepare lifecycle state location " + stateFile, e);
        }
        return canonical;
    }

    private static FileLock acquireLock(FileChannel channel, File canonical) throws IOException {
        FileLock lock = channel.tryLock();
        if (lock == null) {
            throw new IllegalStateException("Lifecycle state store is already open: " + canonical);
        }
        return lock;
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private static void markInitialised(File initialised) throws IOException {
        // Do not re-import stale legacy state if the database is subsequently lost.
        if (initialised.exists()) { return; }
        try (FileChannel marker = FileChannel.open(initialised.toPath(), StandardOpenOption.CREATE_NEW,
                                                   StandardOpenOption.WRITE)) {
            marker.write(ByteBuffer.wrap(new byte[] { 1 }));
            marker.force(true);
        }
    }

    private void prepareSchema(boolean previouslyInitialised) throws SQLException {
        Set<String> tables = existingTables();

        String owner = null;
        String version = null;
        if (tables.contains("DLS_META")) {
            validateColumns("DLS_META");
            owner = metadata("application");
            version = metadata("schemaVersion");
        }
        if (owner != null || version != null) {
            validateOwnership(owner, version);
            validateCompleteSchema(tables);
            return;
        }
        if (previouslyInitialised) {
            throw new IllegalStateException("Initialised state database is missing ownership metadata");
        }

        // An interrupted first initialization can leave empty tables because H2 DDL commits
        // independently. Only this empty, unowned case may create or finish creating the schema.
        validateEmptySchema(tables);
        createSchema();
    }

    private Set<String> existingTables() throws SQLException {
        // Refuse to silently adopt a global store or an earlier experimental Hibernate database.
        Set<String> tables = new HashSet<>();
        try (ResultSet existing = this.connection.getMetaData().getTables(null, "PUBLIC", "%", null)) {
            while (existing.next()) {
                String table = existing.getString("TABLE_NAME");
                String type = existing.getString("TABLE_TYPE");
                if (!SCHEMA_QUERIES.containsKey(table) || !("BASE TABLE".equals(type) || "TABLE".equals(type))) {
                    throw new IllegalStateException("State database contains an unsupported table: " + table);
                }
                tables.add(table);
            }
        }

        return tables;
    }

    private void validateCompleteSchema(Set<String> tables) throws SQLException {
        Set<String> missing = new java.util.TreeSet<>(SCHEMA_QUERIES.keySet());
        missing.removeAll(tables);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("State database schema is incomplete; missing tables " + missing);
        }
        for (String table : tables) { validateColumns(table); }
    }

    private void validateEmptySchema(Set<String> tables) throws SQLException {
        for (String table : tables) {
            validateColumns(table);
            try (var statement = this.connection.createStatement(); var rows = statement.executeQuery(COUNT_QUERIES.get(table))) {
                rows.next();
                if (rows.getLong(1) != 0) {
                    throw new IllegalStateException("Refusing to adopt an unowned non-empty database");
                }
            }
        }
    }

    private void validateColumns(String table) throws SQLException {
        try (var statement = this.connection.prepareStatement(SCHEMA_QUERIES.get(table))) {
            statement.executeQuery().close();
        }
    }

    private void validateOwnership(String owner, String version) {
        if (!SCHEMA_VERSION.equals(version)) {
            throw new IllegalStateException("Unsupported application state schema version: " + version);
        }
        if (owner == null) {
            throw new IllegalStateException("State database is missing application ownership metadata");
        }
        if (!Objects.equals(owner, this.application)) {
            throw new IllegalStateException("State store belongs to a different application: " + owner);
        }
    }

    private void createSchema() throws SQLException {
        try (var statement = this.connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS DLS_META (meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)");
            statement.execute("CREATE TABLE IF NOT EXISTS DLS_ACTIONS (sequence_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, "
                    + "event_id UUID NOT NULL UNIQUE, action_json VARCHAR NOT NULL, last_updated TIMESTAMP(9) WITH TIME ZONE NULL)");
            statement.execute("CREATE TABLE IF NOT EXISTS DLS_DISTRIBUTIONS (distribution_id VARCHAR PRIMARY KEY, lifecycle_state VARCHAR NOT NULL)");
            statement.execute("CREATE TABLE IF NOT EXISTS DLS_ACKS (event_id UUID PRIMARY KEY, app_state VARCHAR NOT NULL, "
                    + "last_updated TIMESTAMP(9) WITH TIME ZONE NULL, FOREIGN KEY (event_id) REFERENCES DLS_ACTIONS(event_id))");
            statement.execute("CREATE TABLE IF NOT EXISTS DLS_OFFSETS (distribution_id VARCHAR NOT NULL, partition_id VARCHAR NOT NULL, "
                    + "ingest_offset BIGINT NOT NULL, PRIMARY KEY(distribution_id, partition_id))");
        }
    }

    private void initialise(File legacyFile, boolean allowImport) throws SQLException {
        transact(db -> {
            String owner = metadata("application");
            if (owner != null) {
                validateOwnership(owner, metadata("schemaVersion"));
                return;
            }
            validateEmptySchema(SCHEMA_QUERIES.keySet());
            // Temporary compatibility hook: remove this block and the migration class when JSON upgrades end.
            if (allowImport) {
                LegacyAppDistributionStateMigration.importIfPresent(db, this.application, legacyFile);
            }
            execute(db, "INSERT INTO DLS_META VALUES (?, ?)", "application", this.application);
            execute(db, "INSERT INTO DLS_META VALUES (?, ?)", "schemaVersion", SCHEMA_VERSION);
        });
    }

    private String metadata(String key) throws SQLException {
        try (PreparedStatement query = this.connection.prepareStatement("SELECT meta_value FROM DLS_META WHERE meta_key = ?")) {
            query.setString(1, key);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private void load() throws SQLException, IOException {
        try (var statement = this.connection.createStatement()) {
            loadActions(statement);
            loadDistributions(statement);
            loadAcknowledgements(statement);
            loadOffsets(statement);
        }
        this.sourceIdentity = metadata("sourceIdentity");
        this.connection.commit();
    }

    private void loadActions(Statement statement) throws SQLException, IOException {
        try (ResultSet rows = statement.executeQuery("SELECT event_id, action_json FROM DLS_ACTIONS ORDER BY sequence_id")) {
            while (rows.next()) {
                this.events.put(rows.getObject(1, UUID.class), Envelope.JSON.readValue(rows.getString(2), LifecycleAction.class));
            }
        }
    }

    private void loadDistributions(Statement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery("SELECT distribution_id, lifecycle_state FROM DLS_DISTRIBUTIONS")) {
            while (rows.next()) {
                this.distributions.put(rows.getString(1), DistributionLifecycleState.valueOf(rows.getString(2)));
            }
        }
    }

    private void loadAcknowledgements(Statement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery("SELECT event_id, app_state, last_updated FROM DLS_ACKS")) {
            while (rows.next()) {
                UUID event = rows.getObject(1, UUID.class);
                this.appStates.put(event, ApplicationState.valueOf(rows.getString(2)));
                OffsetDateTime updated = rows.getObject(3, OffsetDateTime.class);
                if (updated != null) { this.appStateUpdated.put(event, updated.toInstant()); }
            }
        }
    }

    private void loadOffsets(Statement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery("SELECT distribution_id, partition_id, ingest_offset FROM DLS_OFFSETS")) {
            DistributionOffsets offsets = new DistributionOffsets();
            while (rows.next()) {
                partitionsFor(offsets, rows.getString(1)).setOffset(rows.getString(2), rows.getLong(3));
            }
            if (!offsets.getAllOffsets().isEmpty()) { this.ingestStatuses.put(this.application, offsets); }
        }
    }

    private static PartitionOffsets partitionsFor(DistributionOffsets offsets, String distribution) {
        PartitionOffsets partitions = offsets.getOffsets(distribution);
        if (partitions == null) {
            partitions = new PartitionOffsets();
            offsets.setOffsets(distribution, partitions);
        }
        return partitions;
    }

    /** A JDBC mutation executed in a single transaction. */
    @FunctionalInterface
    protected interface SqlMutation {
        /**
         * Applies changes using the transaction's connection.
         * @param db Connection owning the transaction
         * @throws SQLException If a statement fails
         */
        void apply(Connection db) throws SQLException;
    }

    /**
     * Commits a mutation before the caller publishes its in-memory changes.
     * @param mutation Database changes
     */
    protected void persist(SqlMutation mutation) {
        ensureNotClosed();
        try {
            transact(mutation);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to persist application lifecycle state", e);
        }
    }

    private void transact(SqlMutation mutation) throws SQLException {
        boolean committing = false;
        try {
            mutation.apply(this.connection);
            committing = true;
            this.connection.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                this.connection.rollback();
            } catch (SQLException rollbackError) {
                e.addSuppressed(rollbackError);
                committing = true;
            }
            // A commit error has an uncertain outcome. Stop serving the potentially stale memory view.
            if (committing) {
                try { close(); } catch (RuntimeException closeError) { e.addSuppressed(closeError); }
            }
            throw e;
        }
    }

    private static void execute(Connection db, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) { statement.setObject(i + 1, parameters[i]); }
            statement.executeUpdate();
        }
    }

    private static String json(LifecycleAction action) {
        try {
            return Envelope.JSON.writeValueAsString(action);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to serialize lifecycle action", e);
        }
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    @Override
    public synchronized void add(LifecycleAction action) {
        ensureNotClosed();
        Objects.requireNonNull(action, "Action cannot be null");
        LifecycleAction existing = this.events.get(action.getEventId());
        if (existing != null) {
            if (!LifecycleActionFingerprint.matches(existing, action)) {
                throw new LifecycleEventRejectedException("A Lifecycle Action Event " + action.getEventId()
                        + " with differing content is already known to this state store: "
                        + LifecycleActionFingerprint.describeDifference(existing, action));
            }
            return;
        }
        if (!getLifecycleState(action.getDistributionId()).canTransition(action.getState().getTo())) {
            throw new LifecycleEventRejectedException("Invalid distribution lifecycle transition");
        }
        String serialized = json(action);
        Instant updated = Instant.now();
        persist(db -> {
            execute(db, "INSERT INTO DLS_ACTIONS (event_id, action_json, last_updated) VALUES (?, ?, ?)",
                    action.getEventId(), serialized, timestamp(updated));
            execute(db, "MERGE INTO DLS_DISTRIBUTIONS KEY(distribution_id) VALUES (?, ?)",
                    action.getDistributionId(), action.getState().getTo().name());
        });
        super.add(action);
    }

    private boolean isOwnApplication(String application, Object event) {
        ensureNotClosed();
        Objects.requireNonNull(event, "Event cannot be null");
        if (StringUtils.isBlank(application)) { throw new IllegalArgumentException("Application ID cannot be null/blank"); }
        return Objects.equals(this.application, application);
    }

    @Override
    public synchronized void add(String application, LifecycleAcknowledgement ack) {
        if (!isOwnApplication(application, ack)) { return; }
        if (!this.events.containsKey(ack.getEventId())) {
            throw new LifecycleEventRejectedException("Unknown lifecycle action: " + ack.getEventId());
        }
        ApplicationState current = this.appStates.get(ack.getEventId());
        ApplicationState target = getTargetState(ack, current);
        if (current == target) { return; }
        Instant updated = Instant.now();
        persist(db -> execute(db, "MERGE INTO DLS_ACKS KEY(event_id) VALUES (?, ?, ?)",
                              ack.getEventId(), target.name(), timestamp(updated)));
        this.appStates.put(ack.getEventId(), target);
        this.appStateUpdated.put(ack.getEventId(), updated);
    }

    @Override
    public Instant getApplicationStateLastUpdated(UUID eventId, String application) {
        getApplicationState(eventId, application); // Preserve validation and application scoping.
        return Objects.equals(application, this.application) ? this.appStateUpdated.get(eventId) : null;
    }

    @Override
    public synchronized void add(String application, IngestStatus status) {
        if (!isOwnApplication(application, status)) { return; }
        DistributionOffsets changed = changedOffsets(application, status.getOffsets());
        if (changed.getAllOffsets().isEmpty()) { return; }
        persist(db -> writeOffsets(db, changed));
        publishOffsets(application, changed);
    }

    private DistributionOffsets changedOffsets(String application, DistributionOffsets update) {
        DistributionOffsets changed = new DistributionOffsets();
        update.getAllOffsets().forEach((distribution, partitions) -> {
            if (partitions == null) { return; }
            PartitionOffsets delta = changedPartitions(application, distribution, partitions);
            if (!delta.getOffsets().isEmpty()) { changed.setOffsets(distribution, delta); }
        });
        return changed;
    }

    private PartitionOffsets changedPartitions(String application, String distribution, PartitionOffsets update) {
        PartitionOffsets delta = new PartitionOffsets();
        update.getOffsets().forEach((partition, offset) -> {
            Long previous = storedOffset(application, distribution, partition);
            if (offset != null && (previous == null || offset > previous)) { delta.setOffset(partition, offset); }
        });
        return delta;
    }

    private void publishOffsets(String application, DistributionOffsets changed) {
        // Called after commit, under the same monitor used by all offset readers.
        DistributionOffsets current = this.ingestStatuses.computeIfAbsent(application, ignored -> new DistributionOffsets());
        changed.getAllOffsets().forEach((distribution, delta) -> {
            PartitionOffsets partitions = partitionsFor(current, distribution);
            delta.getOffsets().forEach(partitions::setOffset);
        });
    }

    private static void writeOffsets(Connection db, DistributionOffsets offsets) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement("MERGE INTO DLS_OFFSETS KEY(distribution_id, partition_id) VALUES (?, ?, ?)")) {
            for (var distribution : offsets.getAllOffsets().entrySet()) {
                for (var partition : distribution.getValue().getOffsets().entrySet()) {
                    statement.setString(1, distribution.getKey());
                    statement.setString(2, partition.getKey());
                    statement.setLong(3, partition.getValue());
                    statement.addBatch();
                }
            }
            statement.executeBatch();
        }
    }

    private Long storedOffset(String application, String distribution, String partition) {
        DistributionOffsets offsets = this.ingestStatuses.get(application);
        PartitionOffsets partitions = offsets == null ? null : offsets.getOffsets(distribution);
        return partitions == null ? null : partitions.getOffset(partition);
    }

    @Override
    public synchronized Map<String, PartitionOffsets> getIngestStatuses(String application) {
        return super.getIngestStatuses(application);
    }

    @Override
    public synchronized PartitionOffsets getIngestStatus(String application, String distributionId) {
        return super.getIngestStatus(application, distributionId);
    }

    @Override
    public synchronized Long getIngestOffset(String application, String distributionId, String partition) {
        ensureNotClosed();
        if (StringUtils.isBlank(application) || StringUtils.isBlank(distributionId) || StringUtils.isBlank(partition)) {
            throw new IllegalArgumentException("Application, distribution and partition cannot be null/blank");
        }
        return storedOffset(application, distributionId, partition);
    }

    @Override
    public synchronized Map<String, Map<String, PartitionOffsets>> getAllIngestStatuses() {
        return super.getAllIngestStatuses();
    }

    @Override
    public synchronized void setSourceIdentity(String sourceId) {
        ensureNotClosed();
        if (StringUtils.isNotBlank(this.sourceIdentity) && !Objects.equals(this.sourceIdentity, sourceId)) {
            throw new IllegalStateException("Cannot change source identity without clearing the store");
        }
        if (Objects.equals(this.sourceIdentity, sourceId)) { return; }
        persist(db -> execute(db, "MERGE INTO DLS_META KEY(meta_key) VALUES (?, ?)", "sourceIdentity", sourceId));
        this.sourceIdentity = sourceId;
    }

    @Override
    public synchronized void clear() {
        ensureNotClosed();
        persist(db -> {
            for (String sql : CLEAR_STATEMENTS) { execute(db, sql); }
            execute(db, "DELETE FROM DLS_META WHERE meta_key NOT IN ('application', 'schemaVersion')");
        });
        super.clear();
        this.appStateUpdated.clear();
    }

    @Override
    public synchronized void close() {
        if (this.resourcesClosed) { return; }
        this.resourcesClosed = true;
        super.close();
        // Listener shutdown may already have interrupted this thread. H2's close-time compaction
        // uses interruptible locks; finish resource cleanup, then restore the caller's interrupt.
        boolean interrupted = Thread.interrupted();
        try {
            RuntimeException failure = closeResources(this.connection, this.ownershipLock, this.lockChannel);
            if (failure != null) { throw failure; }
        } finally {
            if (interrupted) { Thread.currentThread().interrupt(); }
        }
    }

    private static RuntimeException closeResources(AutoCloseable... resources) {
        RuntimeException failure = null;
        for (AutoCloseable resource : resources) {
            if (resource == null) { continue; }
            try {
                resource.close();
            } catch (Exception e) {
                if (failure == null) { failure = new IllegalStateException("Unable to close lifecycle state resources", e); }
                else { failure.addSuppressed(e); }
            }
        }
        return failure;
    }

}
