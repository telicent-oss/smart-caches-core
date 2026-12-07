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
import io.telicent.smart.cache.distribution.lifecycle.Util;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.payloads.Envelope;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.DriverManager;
import java.sql.Connection;
import java.sql.SQLException;
import org.apache.commons.io.FileUtils;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class TestAppDistributionLifecycleStoreFilePersistence {
    private final List<Path> directories = new ArrayList<>();

    /** Creates a private directory, as H2 scans the database's directory on every open and close. */
    private Path newDirectory(String prefix) throws IOException {
        Path directory = Files.createTempDirectory(prefix);
        this.directories.add(directory);
        return directory;
    }

    @AfterMethod
    public void cleanup() {
        this.directories.forEach(directory -> FileUtils.deleteQuietly(directory.toFile()));
        this.directories.clear();
    }

    private static LifecycleAction action(UUID id) {
        return Util.action(id, "distro", DistributionLifecycleState.Unregistered, DistributionLifecycleState.Registered);
    }

    @Test
    public void migratesLegacyStateOnceWithoutRewritingIt() throws Exception {
        File file = newDirectory("h2-migrate").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(action(id));
            legacy.add("test", Util.ack(id, "distro", ApplicationState.Requested));
            legacy.add("test", Util.ack(id, "distro", ApplicationState.Completed));
            legacy.add("test", Util.ingestStatus("distro", "partition-0", 123L));
            legacy.setSourceIdentity("source");
        }
        byte[] original = Files.readAllBytes(file.toPath());
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertEquals(store.getEvent(id).getEventId(), id);
            Assert.assertEquals(store.getLifecycleState("distro"), DistributionLifecycleState.Registered);
            Assert.assertEquals(store.getApplicationState(id, "test"), ApplicationState.Completed);
            Assert.assertTrue(store.activeEvents().isEmpty());
            Assert.assertEquals(store.getIngestOffset("test", "distro", "partition-0"), Long.valueOf(123));
            Assert.assertEquals(store.getSourceIdentity(), "source");
            store.clear();
        }
        Assert.assertEquals(Files.readAllBytes(file.toPath()), original);
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertTrue(reopened.isEmpty(), "Clear must not trigger a second import of legacy state");
            Assert.assertNull(reopened.getSourceIdentity());
        }
    }

    @DataProvider(name = "initializationMarker")
    public Object[][] initializationMarker() {
        return new Object[][] { { true }, { false } };
    }

    @Test(dataProvider = "initializationMarker")
    public void restartUsesNewerDatabaseStateInsteadOfRetainedLegacyJson(boolean retainMarker) throws Exception {
        File file = newDirectory("h2-restart-after-migration").resolve("state.json").toFile();
        UUID legacyEvent = UUID.randomUUID();
        UUID newEvent = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(action(legacyEvent));
            legacy.add("test", Util.ingestStatus("distro", "partition-0", 10L));
        }
        byte[] original = Files.readAllBytes(file.toPath());
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            store.add(Util.action(newEvent, "distro", DistributionLifecycleState.Registered, DistributionLifecycleState.Active));
            store.add("test", Util.ingestStatus("distro", "partition-0", 20L));
        }
        if (!retainMarker) { Files.delete(new File(file + ".h2.initialised").toPath()); }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertEquals(reopened.getLifecycleState("distro"), DistributionLifecycleState.Active);
            Assert.assertNotNull(reopened.getEvent(newEvent));
            Assert.assertEquals(reopened.distributionEvents("distro").size(), 2);
            Assert.assertEquals(reopened.getIngestOffset("test", "distro", "partition-0"), Long.valueOf(20));
        }
        Assert.assertEquals(Files.readAllBytes(file.toPath()), original);
        Assert.assertTrue(new File(file + ".h2.initialised").exists());
    }

    @Test
    public void rejectsSecondOwnerAndWrongApplication() throws Exception {
        File file = newDirectory("h2-owner").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
            store.add(action(UUID.randomUUID()));
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("other", file));
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertFalse(reopened.isEmpty());
        }
    }

    @Test
    public void rollsBackFailedMutationWithoutPublishingIt() throws Exception {
        File file = newDirectory("h2-rollback").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file) {
            @Override
            protected void persist(SqlMutation mutation) {
                super.persist(em -> {
                    mutation.apply(em);
                    throw new IllegalStateException("Injected failure before commit");
                });
            }
        }) {
            Assert.expectThrows(IllegalStateException.class, () -> store.add(action(id)));
            Assert.assertNull(store.getEvent(id));
            Assert.assertEquals(store.getLifecycleState("distro"), DistributionLifecycleState.Unregistered);
        }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertTrue(reopened.isEmpty());
            reopened.add(action(id));
        }
    }

    @Test
    public void readsCurrentStateWithoutChangingTheApi() throws Exception {
        File file = newDirectory("h2-provider").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertTrue(store instanceof AppDistributionLifecycleStoreFile);
            store.add(action(UUID.randomUUID()));
            for (int i = 0; i < 1000; i++) {
                Assert.assertEquals(store.getLifecycleState("distro"), DistributionLifecycleState.Registered);
            }
        }
    }

    @Test
    public void failedLegacyImportCanBeRetried() throws Exception {
        File file = newDirectory("h2-retry").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("other").stateFile(file).build()) {
            legacy.add(action(id));
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var store = new AppDistributionLifecycleStoreFile("other", file)) {
            Assert.assertNotNull(store.getEvent(id));
        }
    }
    @Test
    public void recoversCommittedStateAfterAbruptProcessExit() throws Exception {
        File directory = newDirectory("h2-crash").toFile();
        File file = new File(directory, "state");
        UUID id = UUID.randomUUID();
        Process child = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                CrashWriter.class.getName(), file.getPath(), id.toString())
                .redirectErrorStream(true).redirectOutput(new File(directory, "child.log")).start();
        try {
            Assert.assertTrue(child.waitFor(60, TimeUnit.SECONDS), "Child writer did not terminate");
            Assert.assertEquals(child.exitValue(), 0, Files.readString(new File(directory, "child.log").toPath()));
            try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
                Assert.assertNotNull(store.getEvent(id));
                Assert.assertEquals(store.getApplicationState(id, "test"), ApplicationState.Requested);
                Assert.assertEquals(store.getIngestOffset("test", "distro", "partition-0"), Long.valueOf(42));
                Assert.assertEquals(store.getSourceIdentity(), "source");
            }
        } finally {
            child.destroyForcibly();
        }
    }

    public static final class CrashWriter {
        public static void main(String[] args) {
            var store = new AppDistributionLifecycleStoreFile("test", new File(args[0]));
            UUID id = UUID.fromString(args[1]);
            store.add(action(id));
            store.add("test", Util.ack(id, "distro", ApplicationState.Requested));
            store.add("test", Util.ingestStatus("distro", "partition-0", 42L));
            store.setSourceIdentity("source");
            Runtime.getRuntime().halt(0);
        }
    }

    @Test
    public void ignoredAndDuplicateChangesDoNotWrite() throws Exception {
        File file = newDirectory("h2-noop").resolve("state").toFile();
        int[] writes = { 0 };
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file) {
            @Override
            protected void persist(SqlMutation mutation) {
                writes[0]++;
                super.persist(mutation);
            }
        }) {
            store.add(action(id));
            store.add("test", Util.ack(id, "distro", ApplicationState.Requested));
            store.add("test", Util.ingestStatus("distro", "partition-0", 42L));
            store.setSourceIdentity("source");
            Assert.assertEquals(writes[0], 4);
            store.add(action(id));
            store.add("test", Util.ack(id, "distro", ApplicationState.Requested));
            store.add("other", Util.ack(id, "distro", ApplicationState.Completed));
            store.add("other", Util.ingestStatus("distro", "partition-0", 100L));
            store.add("test", Util.ingestStatus("distro", "partition-0", 42L));
            store.add("test", Util.ingestStatus("distro", "partition-0", 41L));
            store.setSourceIdentity("source");
            Assert.assertEquals(writes[0], 4);
        }
    }

    @Test
    public void failedImportRollsBackAllRowsBeforeRetry() throws Exception {
        File file = newDirectory("h2-import-rollback").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(action(id));
        }
        ObjectNode state = (ObjectNode) Envelope.JSON.readTree(file);
        ((ObjectNode) state.get("states")).put(UUID.randomUUID().toString(), "Requested");
        Envelope.JSON.writeValue(file, state);
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        ((ObjectNode) state.get("states")).removeAll();
        Envelope.JSON.writeValue(file, state);
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(store.getEvent(id));
            Assert.assertEquals(store.distributionEvents("distro").size(), 1);
        }
    }

    @Test
    public void lostDatabaseDoesNotResurrectRetainedLegacySnapshot() throws Exception {
        File file = newDirectory("h2-lost-database").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(action(id));
        }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(store.getEvent(id));
        }
        Files.delete(new File(file + ".h2.mv.db").toPath());
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertTrue(store.isEmpty(), "Lost databases must trigger a full topic replay, not reuse stale JSON");
        }
    }

    @Test
    public void importedTimestampsStayUnknownAndNewAcknowledgementTimeSurvivesRestart() throws Exception {
        File file = newDirectory("h2-import-time").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(action(id));
            legacy.add("test", Util.ack(id, "distro", ApplicationState.Requested));
        }
        java.time.Instant updated;
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNull(store.getApplicationStateLastUpdated(id, "test"));
            try (var db = DriverManager.getConnection("jdbc:h2:file:" + file.getCanonicalPath() + ".h2", "sa", databasePassword(file));
                 var query = db.createStatement(); var rows = query.executeQuery("SELECT last_updated FROM DLS_ACTIONS")) {
                Assert.assertTrue(rows.next());
                Assert.assertNull(rows.getObject(1), "Legacy action time must not be fabricated");
            }
            store.add("test", Util.ack(id, "distro", ApplicationState.InProgress));
            updated = store.getApplicationStateLastUpdated(id, "test");
            Assert.assertNotNull(updated);
        }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertEquals(store.getApplicationStateLastUpdated(id, "test"), updated);
        }
    }

    @Test
    public void changingOneOffsetDoesNotTraverseAllDistributionsAndFailedWriteDoesNotPublish() throws Exception {
        File file = newDirectory("h2-offset-delta").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file) {
            boolean fail;
            void forbidWholeMapTraversal() {
                var offsets = this.ingestStatuses.get("test");
                var guarded = new io.telicent.smart.cache.distribution.lifecycle.events.utils.DistributionOffsets() {
                    @Override
                    public java.util.Map<String, io.telicent.smart.cache.distribution.lifecycle.events.utils.PartitionOffsets> getAllOffsets() {
                        throw new AssertionError("Single-partition updates must not traverse the distribution map");
                    }
                };
                offsets.getAllOffsets().forEach(guarded::setOffsets);
                this.ingestStatuses.put("test", guarded);
            }
            @Override
            protected void persist(SqlMutation mutation) {
                super.persist(db -> {
                    mutation.apply(db);
                    if (this.fail) { throw new IllegalStateException("Injected write failure"); }
                });
            }
        }) {
            store.add("test", Util.ingestStatus("unchanged", "partition-0", 10L));
            store.add("test", Util.ingestStatus("changed", "partition-0", 20L));
            var before = store.getIngestStatus("test", "changed");
            store.forbidWholeMapTraversal();
            store.add("test", Util.ingestStatus("changed", "partition-0", 21L));
            Assert.assertEquals(store.getIngestOffset("test", "unchanged", "partition-0"), Long.valueOf(10));
            Assert.assertEquals(before.getOffset("partition-0"), Long.valueOf(20), "Returned snapshots must remain immutable to updates");
            store.fail = true;
            Assert.expectThrows(IllegalStateException.class,
                                () -> store.add("test", Util.ingestStatus("changed", "partition-0", 22L)));
            Assert.assertEquals(store.getIngestOffset("test", "changed", "partition-0"), Long.valueOf(21));
        }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertEquals(store.getIngestOffset("test", "changed", "partition-0"), Long.valueOf(21));
        }
    }

    @Test
    public void supportsLongIdentifiersPreviouslyAcceptedByJson() throws Exception {
        File file = newDirectory("h2-long-id").resolve("state.json").toFile();
        String distribution = "urn:distribution:" + "x".repeat(2000);
        UUID id = UUID.randomUUID();
        try (var legacy = LegacyJsonStore.builder().app("test").stateFile(file).build()) {
            legacy.add(Util.action(id, distribution, DistributionLifecycleState.Unregistered, DistributionLifecycleState.Registered));
        }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertEquals(store.getLifecycleState(distribution), DistributionLifecycleState.Registered);
        }
    }

    @Test
    public void rejectsUnrelatedDatabaseWithoutCreatingApplicationTables() throws Exception {
        File file = newDirectory("h2-wrong-schema").resolve("state").toFile();
        String url = "jdbc:h2:file:" + file.getCanonicalPath() + ".h2";
        try (var db = DriverManager.getConnection(url, "sa", ""); var statement = db.createStatement()) {
            statement.execute("CREATE TABLE unrelated (value_number INTEGER)");
            statement.execute("INSERT INTO unrelated VALUES (42)");
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var db = DriverManager.getConnection(url, "sa", ""); var statement = db.createStatement();
             var rows = statement.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema='PUBLIC'")) {
            Assert.assertTrue(rows.next());
            Assert.assertEquals(rows.getString(1), "UNRELATED");
            Assert.assertFalse(rows.next());
        }
    }

    @Test
    public void generatesPrivatePerStorePasswordAndRejectsBlankPassword() throws Exception {
        File file = newDirectory("h2-password").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) { store.add(action(id)); }
        String password = databasePassword(file);
        Assert.assertTrue(password.length() >= 43);
        var failure = Assert.expectThrows(SQLException.class, () -> {
            try (var ignored = DriverManager.getConnection(databaseUrl(file), "sa", "")) { }
        });
        Assert.assertEquals(failure.getSQLState(), "28000");
        Path credential = Path.of(file + ".h2.password");
        if (Files.getFileStore(credential).supportsFileAttributeView("posix")) {
            Assert.assertEquals(Files.getPosixFilePermissions(credential),
                                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) { Assert.assertNotNull(reopened.getEvent(id)); }
        Assert.assertEquals(databasePassword(file), password);
        File second = file.toPath().resolveSibling("second").toFile();
        try (var ignored = new AppDistributionLifecycleStoreFile("test", second)) { }
        Assert.assertNotEquals(databasePassword(second), password);
    }

    @Test(dataProvider = "initializationMarker")
    public void upgradesPasswordlessH2WithoutLosingState(boolean retainCredential) throws Exception {
        File file = newDirectory("h2-password-upgrade").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            store.add(action(id));
            store.add("test", Util.ingestStatus("distro", "partition-0", 91L));
        }
        String original = databasePassword(file);
        // Recreate the previous implementation's passwordless database. Keeping the credential
        // also exercises recovery after a crash between creating the sidecar and setting the password.
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", original); var statement = db.createStatement()) {
            statement.execute("ALTER USER SA SET PASSWORD ''");
        }
        if (!retainCredential) { Files.delete(Path.of(file + ".h2.password")); }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(reopened.getEvent(id));
            Assert.assertEquals(reopened.getIngestOffset("test", "distro", "partition-0"), Long.valueOf(91));
        }
        if (retainCredential) { Assert.assertEquals(databasePassword(file), original); }
        var failure = Assert.expectThrows(SQLException.class, () -> {
            try (var ignored = DriverManager.getConnection(databaseUrl(file), "sa", "")) { }
        });
        Assert.assertEquals(failure.getSQLState(), "28000");
    }

    @Test
    public void wrongCredentialFailsWithoutResettingProtectedDatabase() throws Exception {
        File file = newDirectory("h2-wrong-password").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) { store.add(action(id)); }
        Path credential = Path.of(file + ".h2.password");
        String original = databasePassword(file);
        Files.writeString(credential, "wrong-password");
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        Files.writeString(credential, "");
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        Files.writeString(credential, original);
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) { Assert.assertNotNull(reopened.getEvent(id)); }
    }

    private static String databasePassword(File file) throws IOException {
        Path password = Path.of(file.getCanonicalPath() + ".h2.password");
        return Files.exists(password) ? Files.readString(password).trim() : "";
    }

    private static String databaseUrl(File file) throws IOException {
        return "jdbc:h2:file:" + file.getCanonicalPath() + ".h2";
    }

    private static Set<String> schemaTables(Connection db) throws SQLException {
        Set<String> tables = new TreeSet<>();
        try (var rows = db.getMetaData().getTables(null, "PUBLIC", "%", null)) {
            while (rows.next()) { tables.add(rows.getString("TABLE_NAME")); }
        }
        return tables;
    }

    private static Map<String, Long> rowCounts(Connection db) throws SQLException {
        Map<String, Long> counts = new TreeMap<>();
        for (String table : schemaTables(db)) {
            try (var statement = db.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                rows.next();
                counts.put(table, rows.getLong(1));
            }
        }
        return counts;
    }

    @DataProvider(name = "requiredTables")
    public Object[][] requiredTables() {
        return new Object[][] { { "DLS_META" }, { "DLS_ACTIONS" }, { "DLS_DISTRIBUTIONS" },
                                { "DLS_ACKS" }, { "DLS_OFFSETS" } };
    }

    @Test(dataProvider = "requiredTables")
    public void missingTableInOwnedDatabaseFailsWithoutRecreatingIt(String missingTable) throws Exception {
        File file = newDirectory("lifecycle-missing-table").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            store.add(action(id));
            store.add("test", Util.ack(id, "distro", ApplicationState.Requested));
            store.add("test", Util.ingestStatus("distro", "partition-0", 99L));
            store.setSourceIdentity("source");
        }
        Map<String, Long> before;
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement()) {
            statement.execute("DROP TABLE " + missingTable + " CASCADE");
            before = rowCounts(db);
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file))) {
            Assert.assertFalse(schemaTables(db).contains(missingTable), "Startup must not recreate the missing table");
            Assert.assertEquals(rowCounts(db), before, "Startup must not change surviving row counts");
        }
    }

    @Test
    public void unknownVersionIsRejectedBeforeAnyMissingTableIsCreated() throws Exception {
        File file = newDirectory("lifecycle-future-schema").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) { store.add(action(UUID.randomUUID())); }
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement()) {
            statement.execute("UPDATE DLS_META SET meta_value = '999' WHERE meta_key = 'schemaVersion'");
            statement.execute("DROP TABLE DLS_OFFSETS");
        }
        IllegalStateException error = Assert.expectThrows(IllegalStateException.class,
                () -> new AppDistributionLifecycleStoreFile("test", file));
        Assert.assertTrue(error.getMessage().contains("Unsupported application state schema version: 999"));
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement();
             var rows = statement.executeQuery("SELECT meta_value FROM DLS_META WHERE meta_key = 'schemaVersion'")) {
            Assert.assertTrue(rows.next());
            Assert.assertEquals(rows.getString(1), "999");
            Assert.assertFalse(schemaTables(db).contains("DLS_OFFSETS"));
        }
    }

    @Test
    public void missingColumnInOwnedDatabaseFailsWithoutRepairingIt() throws Exception {
        File file = newDirectory("lifecycle-missing-column").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) { store.add(action(UUID.randomUUID())); }
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement()) {
            statement.execute("ALTER TABLE DLS_OFFSETS DROP COLUMN ingest_offset");
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file));
             var columns = db.getMetaData().getColumns(null, "PUBLIC", "DLS_OFFSETS", "INGEST_OFFSET")) {
            Assert.assertFalse(columns.next());
        }
    }

    @Test
    public void initializedEmptyDatabaseWithMissingOwnershipFailsInsteadOfBeingAdopted() throws Exception {
        File file = newDirectory("lifecycle-missing-owner").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) { Assert.assertTrue(store.isEmpty()); }
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement()) {
            statement.execute("DELETE FROM DLS_META");
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file))) {
            Assert.assertEquals(rowCounts(db).get("DLS_META"), Long.valueOf(0));
        }
    }

    @Test
    public void emptyInterruptedInitializationCanFinishAndImportLegacyJson() throws Exception {
        File file = newDirectory("lifecycle-partial-initialization").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = new LegacyJsonStore("test", file)) {
            legacy.add(action(id));
            legacy.add("test", Util.ingestStatus("distro", "partition-0", 123L));
        }
        byte[] original = Files.readAllBytes(file.toPath());
        // Simulate a crash after the first DDL statement but before importing data or ownership.
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file)); var statement = db.createStatement()) {
            statement.execute("CREATE TABLE DLS_META (meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)");
        }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(store.getEvent(id));
            Assert.assertEquals(store.getIngestOffset("test", "distro", "partition-0"), Long.valueOf(123));
        }
        Assert.assertEquals(Files.readAllBytes(file.toPath()), original);
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", databasePassword(file))) {
            Assert.assertEquals(schemaTables(db).size(), 5);
        }
    }

    @Test
    public void committedImportWithoutSidecarIsNotImportedAgain() throws Exception {
        File file = newDirectory("lifecycle-import-before-sidecar").resolve("state.json").toFile();
        UUID id = UUID.randomUUID();
        try (var legacy = new LegacyJsonStore("test", file)) { legacy.add(action(id)); }
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(store.getEvent(id));
        }
        // Ownership was committed with the import, but simulate losing the subsequent sidecar write.
        Files.delete(new File(file + ".h2.initialised").toPath());
        Files.writeString(file.toPath(), "unreadable legacy JSON must no longer be consulted");
        try (var store = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(store.getEvent(id));
            Assert.assertEquals(store.distributionEvents("distro").size(), 1);
        }
        Assert.assertTrue(new File(file + ".h2.initialised").isFile());
    }

    @Test
    public void unownedNonEmptySchemaIsRejectedWithoutCreatingOtherTables() throws Exception {
        File file = newDirectory("lifecycle-unowned-data").resolve("state").toFile();
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", ""); var statement = db.createStatement()) {
            statement.execute("CREATE TABLE DLS_META (meta_key VARCHAR PRIMARY KEY, meta_value VARCHAR)");
            statement.execute("INSERT INTO DLS_META VALUES ('unexpected', 'data')");
        }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("test", file));
        try (var db = DriverManager.getConnection(databaseUrl(file), "sa", "")) {
            Assert.assertEquals(rowCounts(db), Map.of("DLS_META", 1L));
        }
    }

    @Test
    public void concurrentOffsetSnapshotsRemainSafeDuringUpdates() throws Exception {
        File file = newDirectory("h2-concurrent-offsets").resolve("state").toFile();
        try (var store = new AppDistributionLifecycleStoreFile("test", file);
             var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var writer = executor.submit(() -> {
                for (int i = 0; i < 100; i++) {
                    store.add("test", Util.ingestStatus("distro-" + (i % 10), "partition-0", i));
                }
            });
            var reader = executor.submit(() -> {
                for (int i = 0; i < 200; i++) {
                    store.getIngestStatuses("test").forEach((distribution, offsets) ->
                            Assert.assertNotNull(offsets.getOffset("partition-0")));
                    store.getAllIngestStatuses();
                    store.getIngestStatus("test", "distro-0");
                    store.getIngestOffset("test", "distro-0", "partition-0");
                }
            });
            writer.get(30, TimeUnit.SECONDS);
            reader.get(30, TimeUnit.SECONDS);
            Assert.assertEquals(store.getIngestOffset("test", "distro-0", "partition-0"), Long.valueOf(90));
        }
    }

    @Test
    public void commitFailureClosesTheStoreRatherThanServingStaleMemory() throws Exception {
        File file = newDirectory("h2-commit-error").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile("test", file) {
            @Override
            protected void persist(SqlMutation mutation) {
                super.persist(db -> {
                    mutation.apply(db);
                    db.close(); // Simulate losing the connection before commit can confirm its outcome.
                });
            }
        }) {
            Assert.expectThrows(IllegalStateException.class, () -> store.add(action(id)));
            Assert.expectThrows(IllegalStateException.class, () -> store.getLifecycleState("distro"));
        }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertTrue(reopened.isEmpty());
            reopened.add(action(id));
        }
    }

    @Test
    public void interruptedShutdownClosesTheDatabaseAndPreservesTheInterrupt() throws Exception {
        File file = newDirectory("lifecycle-interrupted-close").resolve("state").toFile();
        UUID id = UUID.randomUUID();
        var store = new AppDistributionLifecycleStoreFile("test", file);
        store.add(action(id));
        Thread.currentThread().interrupt();
        try {
            store.close();
            Assert.assertTrue(Thread.currentThread().isInterrupted(), "Cleanup must preserve the shutdown signal");
        } finally {
            Thread.interrupted();
            store.close();
        }
        try (var reopened = new AppDistributionLifecycleStoreFile("test", file)) {
            Assert.assertNotNull(reopened.getEvent(id));
        }
    }

}
