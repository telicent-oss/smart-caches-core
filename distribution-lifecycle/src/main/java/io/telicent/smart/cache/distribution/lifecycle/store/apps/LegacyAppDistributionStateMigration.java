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
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.DistributionOffsets;
import io.telicent.smart.cache.payloads.Envelope;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Temporary, one-way JSON-to-H2 compatibility boundary. Owns legacy discovery, recovery,
 * deserialization and import SQL. It neither commits nor closes the caller's connection: the
 * store commits the import and its ownership metadata together.
 *
 * Remove this class and the single import hook in the store when legacy upgrades are retired.
 */
final class LegacyAppDistributionStateMigration {
    private LegacyAppDistributionStateMigration() { }

    private static final String TMP_EXTENSION = ".tmp";
    private static final String BAK_EXTENSION = ".bak";

    static void importIfPresent(Connection db, String application, File file) throws SQLException {
        if (file.exists() || new File(file + TMP_EXTENSION).exists() || new File(file + BAK_EXTENSION).exists()) {
            importSnapshot(db, read(application, file));
        }
    }

    private static Snapshot read(String application, File file) {
        IOException failure = null;
        File[] candidates = { file, new File(file + TMP_EXTENSION), new File(file + BAK_EXTENSION) };
        for (File candidate : candidates) {
            if (!candidate.exists()) { continue; }
            final Snapshot snapshot;
            try {
                snapshot = Envelope.JSON.readValue(candidate, Snapshot.class);
                if (!candidate.equals(file)) {
                    Files.move(candidate.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
                }
            } catch (IOException e) {
                if (failure == null) { failure = e; } else { failure.addSuppressed(e); }
                continue;
            }
            if (!Objects.equals(application, snapshot.application())) {
                throw new IllegalStateException("State file " + file + " is from a different application ("
                                                + snapshot.application() + ")");
            }
            return snapshot;
        }
        throw new IllegalStateException("Application distribution lifecycle state file unreadable: " + file, failure);
    }

    private static void importSnapshot(Connection db, Snapshot legacy) throws SQLException {
        for (LifecycleAction action : legacy.actions().values()) {
            execute(db, "INSERT INTO DLS_ACTIONS (event_id, action_json, last_updated) VALUES (?, ?, NULL)",
                    action.getEventId(), actionJson(action));
        }
        for (var distribution : legacy.distributions().entrySet()) {
            execute(db, "INSERT INTO DLS_DISTRIBUTIONS VALUES (?, ?)", distribution.getKey(), distribution.getValue().name());
        }
        for (var state : legacy.states().entrySet()) {
            execute(db, "INSERT INTO DLS_ACKS VALUES (?, ?, NULL)", state.getKey(), state.getValue().name());
        }
        if (legacy.ingestStatuses() != null) { writeOffsets(db, legacy.ingestStatuses()); }
        if (legacy.sourceId() != null) {
            execute(db, "INSERT INTO DLS_META VALUES (?, ?)", "sourceIdentity", legacy.sourceId());
        }
        execute(db, "INSERT INTO DLS_META VALUES (?, ?)", "legacyTimestampPolicy", "unknown");
    }

    private static String actionJson(LifecycleAction action) {
        try {
            return Envelope.JSON.writeValueAsString(action);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to serialize imported lifecycle action", e);
        }
    }

    private static void execute(Connection db, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) { statement.setObject(i + 1, parameters[i]); }
            statement.executeUpdate();
        }
    }

    private static void writeOffsets(Connection db, DistributionOffsets offsets) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(
                "MERGE INTO DLS_OFFSETS KEY(distribution_id, partition_id) VALUES (?, ?, ?)")) {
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

    private record Snapshot(String application, String sourceId, Map<UUID, LifecycleAction> actions,
                            Map<UUID, ApplicationState> states, Map<String, DistributionLifecycleState> distributions,
                            DistributionOffsets ingestStatuses) {
        Snapshot {
            Objects.requireNonNull(application, "Legacy state is missing its application");
            actions = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(actions)));
            states = Map.copyOf(Objects.requireNonNull(states));
            distributions = Map.copyOf(Objects.requireNonNull(distributions));
        }
    }
}