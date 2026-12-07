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

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;

/** Per-store JDBC credentials; callers must hold the store's ownership lock before loading them. */
final class AppDistributionStoreCredentials {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final String password;
    private boolean passwordUpgradeRequired;

    private AppDistributionStoreCredentials(String password) {
        this.password = password;
    }

    static AppDistributionStoreCredentials load(File canonical) throws IOException {
        Path credentialFile = Path.of(canonical + ".h2.password");
        if (!Files.exists(credentialFile)) { createPassword(credentialFile); }
        String password = Files.readString(credentialFile, StandardCharsets.UTF_8).trim();
        if (password.isEmpty()) { throw new IOException("Lifecycle database credential file is empty: " + credentialFile); }
        return new AppDistributionStoreCredentials(password);
    }

    private static void createPassword(Path destination) throws IOException {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        FileAttribute<?>[] permissions = Files.getFileStore(destination.getParent()).supportsFileAttributeView("posix")
                ? new FileAttribute<?>[] { PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")) }
                : new FileAttribute<?>[0];
        Path temporary = Files.createTempFile(destination.getParent(), ".lifecycle-password-", ".tmp", permissions);
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer content = ByteBuffer.wrap(password.getBytes(StandardCharsets.UTF_8));
                while (content.hasRemaining()) { channel.write(content); }
                channel.force(true);
            }
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    Connection open(File canonical) throws SQLException {
        String url = "jdbc:h2:file:" + canonical + ".h2;WRITE_DELAY=0";
        try {
            return DriverManager.getConnection(url, "sa", this.password);
        } catch (SQLException e) {
            if (!"28000".equals(e.getSQLState())) { throw e; }
            // Older H2 stores had no password. Never reset a protected database's password.
            Connection connection = openUnprotectedForUpgrade(url);
            this.passwordUpgradeRequired = true;
            return connection;
        }
    }

    // java:S2115 - compatibility only: the caller validates ownership/schema and immediately sets
    // the generated password before loading or serving data. New databases always use a password.
    @SuppressWarnings("java:S2115")
    private static Connection openUnprotectedForUpgrade(String url) throws SQLException {
        return DriverManager.getConnection(url, "sa", "");
    }

    /** Called only after the store has validated the existing database's ownership and schema. */
    void protect(Connection connection) throws SQLException {
        if (!this.passwordUpgradeRequired) { return; }
        try (var statement = connection.prepareStatement("ALTER USER SA SET PASSWORD ?")) {
            statement.setString(1, this.password);
            statement.executeUpdate();
        }
        this.passwordUpgradeRequired = false;
    }
}
