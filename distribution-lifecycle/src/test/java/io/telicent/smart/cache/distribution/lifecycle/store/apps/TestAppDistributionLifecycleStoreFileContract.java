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

import io.telicent.smart.cache.distribution.lifecycle.store.AbstractDistributionLifecycleStoreTests;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import org.apache.commons.io.FileUtils;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class TestAppDistributionLifecycleStoreFileContract extends AbstractDistributionLifecycleStoreTests {

    private Path directory;
    private File stateFile;

    @BeforeMethod
    public void setup() throws IOException {
        // A private directory per test: H2 scans the database's directory on every open and close
        this.directory = Files.createTempDirectory("app-distro-state");
        this.stateFile = this.directory.resolve("state.json").toFile();
    }

    @AfterMethod
    public void cleanup() {
        FileUtils.deleteQuietly(this.directory.toFile());
    }

    @Override
    public DistributionLifecycleStateStore newStore() {
        return new AppDistributionLifecycleStoreFile(APP_ID, this.stateFile);
    }

    @Override
    public DistributionLifecycleStateStore reopenStore() {
        return newStore();
    }

    @Override
    public boolean isApplicationScoped() {
        return true;
    }

    @Override
    public boolean tracksLastAppStateUpdated() {
        return true;
    }
}
