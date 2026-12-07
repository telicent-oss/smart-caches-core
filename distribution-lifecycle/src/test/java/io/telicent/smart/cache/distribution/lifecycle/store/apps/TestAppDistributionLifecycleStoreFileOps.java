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
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import org.apache.commons.io.FileUtils;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static io.telicent.smart.cache.distribution.lifecycle.Util.ack;
import static io.telicent.smart.cache.distribution.lifecycle.Util.action;

public class TestAppDistributionLifecycleStoreFileOps {
    public static final String APP_ID = "test";
    private Path directory;
    private File stateFile;

    @BeforeMethod
    public void setup() throws IOException {
        this.directory = Files.createTempDirectory("app-distro-state");
        this.stateFile = this.directory.resolve("state.json").toFile();
    }

    @AfterMethod
    public void cleanup() {
        FileUtils.deleteQuietly(this.directory.toFile());
    }

    private static void verify(DistributionLifecycleStateStore store, UUID eventId) {
        Assert.assertEquals(store.activeEvents().size(), 1);
        Assert.assertEquals(store.getLifecycleState("distro-1"), DistributionLifecycleState.Registered);
        Assert.assertEquals(store.getApplicationState(eventId, APP_ID), ApplicationState.Requested);
    }

    private static void populate(DistributionLifecycleStateStore store, UUID eventId) {
        store.add(action(eventId, "distro-1", DistributionLifecycleState.Unregistered, DistributionLifecycleState.Registered));
        store.add(APP_ID, ack(eventId, "distro-1", ApplicationState.Requested));
        verify(store, eventId);
    }

    @Test
    public void givenStore_whenPopulatingAndClosing_thenReopenedStoreHasPersistedState() {
        UUID eventId = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile)) { populate(store, eventId); }
        try (var store = new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile)) { verify(store, eventId); }
    }

    @Test
    public void givenStore_whenReopeningWithDifferentAppId_thenRejected() {
        UUID eventId = UUID.randomUUID();
        try (var store = new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile)) { populate(store, eventId); }
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile("other", this.stateFile));
    }

    @Test(dataProvider = "legacyRecoveryFiles")
    public void givenLegacyState_whenRecoveringThenImporting_thenStatePreserved(String extension, boolean corruptPrimary,
                                                                               boolean corruptTemporary) throws IOException {
        UUID eventId = UUID.randomUUID();
        try (var legacy = new LegacyJsonStore(APP_ID, this.stateFile)) { populate(legacy, eventId); }
        Files.copy(this.stateFile.toPath(), new File(this.stateFile + extension).toPath());
        if (corruptPrimary) { Files.writeString(this.stateFile.toPath(), "junk"); }
        else { Files.delete(this.stateFile.toPath()); }
        if (corruptTemporary) { Files.writeString(new File(this.stateFile + ".tmp").toPath(), "junk"); }
        try (var store = new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile)) { verify(store, eventId); }
    }

    @org.testng.annotations.DataProvider(name = "legacyRecoveryFiles")
    public Object[][] legacyRecoveryFiles() {
        return new Object[][] { { ".tmp", true, false }, { ".tmp", false, false },
                                { ".bak", true, false }, { ".bak", false, false }, { ".bak", true, true } };
    }

    @Test
    public void givenUnreadableLegacyState_whenOpening_thenFailsWithoutPublishingAnEmptyStore() throws IOException {
        Files.writeString(this.stateFile.toPath(), "junk");
        Files.writeString(new File(this.stateFile + ".tmp").toPath(), "junk");
        Files.writeString(new File(this.stateFile + ".bak").toPath(), "junk");
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile));
        Assert.assertFalse(new File(this.stateFile + ".h2.initialised").exists());
    }

    @Test
    public void givenOnlyCorruptLegacyRecoveryFiles_whenOpening_thenFailsRatherThanLosingState() throws IOException {
        Files.writeString(new File(this.stateFile + ".tmp").toPath(), "junk");
        Files.writeString(new File(this.stateFile + ".bak").toPath(), "junk");
        Assert.expectThrows(IllegalStateException.class, () -> new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile));
    }

    @Test
    public void givenRelativeFileWithoutParent_whenOpening_thenWorks() throws IOException {
        File relative = new File("test-lifecycle-" + UUID.randomUUID());
        try (var store = new AppDistributionLifecycleStoreFile(APP_ID, relative)) {
            Assert.assertTrue(store.activeEvents().isEmpty());
        } finally {
            for (String suffix : new String[] { "", ".h2.mv.db", ".h2.app.lock", ".h2.initialised", ".h2.trace.db", ".h2.password" }) {
                Files.deleteIfExists(new File(relative + suffix).toPath());
            }
        }
    }
}
