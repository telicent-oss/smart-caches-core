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
package io.telicent.smart.cache.projectors.utils.concurrency;

import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.configuration.sources.PropertiesSource;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;

import java.time.Duration;
import java.util.Properties;

public abstract class AbstractConcurrencyLimitTests {

    protected static final String NAME = "test";

    /**
     * An example limit allowing 2 concurrent requests with no waiting
     */
    protected static final ConcurrencyLimitSpec LIMIT = ConcurrencyLimitSpec.builder()
                                                                            .name(NAME)
                                                                            .maxConcurrency(2)
                                                                            .errorDetail("Only 2 concurrent requests are permitted")
                                                                            .build();

    protected static void verifyPermitted(ConcurrencyLimitResult result) {
        Assert.assertTrue(result.isPermitted());
        Assert.assertFalse(result.isRejected());
    }

    protected static void verifyRejected(ConcurrencyLimitResult result, ConcurrencyLimitStatus expectedStatus) {
        Assert.assertFalse(result.isPermitted());
        Assert.assertTrue(result.isRejected());
        Assert.assertEquals(result.getStatus(), expectedStatus);
        Assert.assertSame(result.getPermit(), ConcurrencyPermit.NONE, "Rejected results must never hold a permit");
    }

    protected static void configureOverrides(Integer maxOverride, Duration waitTimeOverride) {
        Properties properties = new Properties();
        if (maxOverride != null) {
            properties.put(ConcurrencyLimitConfig.overrideKey(NAME, ConcurrencyLimitConfig.CONCURRENCY_LIMIT_MAX_SUFFIX),
                           Integer.toString(maxOverride));
        }
        if (waitTimeOverride != null) {
            properties.put(
                    ConcurrencyLimitConfig.overrideKey(NAME, ConcurrencyLimitConfig.CONCURRENCY_LIMIT_TIMEOUT_SUFFIX),
                    Long.toString(waitTimeOverride.toMillis()));
        }
        Configurator.setSingleSource(new PropertiesSource(properties));
    }

    @BeforeMethod
    public void setup() {
        Configurator.reset();
    }

    @AfterMethod
    public void teardown() {
        Configurator.reset();
    }
}
