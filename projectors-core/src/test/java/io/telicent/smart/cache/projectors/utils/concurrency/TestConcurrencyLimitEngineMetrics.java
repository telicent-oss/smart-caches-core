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

import io.opentelemetry.api.common.Attributes;
import io.telicent.smart.cache.observability.metrics.MetricTestUtils;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.Collections;
import java.util.List;

public class TestConcurrencyLimitEngineMetrics extends AbstractConcurrencyLimitTests {

    private static final Attributes LIMIT_ATTRIBUTES =
            Attributes.of(ConcurrencyLimitingEngine.LIMIT_ATTRIBUTE, NAME);

    @BeforeMethod
    public void setupMetrics() {
        MetricTestUtils.enableMetricsCapture();
    }

    @AfterMethod
    public void teardownMetrics() {
        MetricTestUtils.disableMetricsCapture();
    }

    @Test
    public void givenEngine_whenNoLimitsApply_thenNotApplicableCounterIncrements() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            engine.acquire(Collections.emptyList());

            // Then
            Assert.assertEquals(
                    MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "not-applicable"),
                    1.0);
        }
    }

    @Test
    public void givenEngine_whenInvalidLimits_thenInvalidCounterIncrements() {
        // Given
        try (BadDiscoveryConcurrencyLimitingEngine engine = new BadDiscoveryConcurrencyLimitingEngine()) {
            // When
            engine.acquire(List.of(LIMIT));

            // Then
            Assert.assertEquals(MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "invalid"),
                                1.0);
        }
    }

    @Test
    public void givenEngine_whenRequestsPermittedAndExceeded_thenCountersAndGaugesReflectState() {
        // Given
        try (FixedConcurrencyLimitingEngine engine = new FixedConcurrencyLimitingEngine()) {
            // When
            ConcurrencyLimitResult a = engine.acquire(List.of(LIMIT));
            ConcurrencyLimitResult b = engine.acquire(List.of(LIMIT));
            engine.acquire(List.of(LIMIT));

            // Then
            Assert.assertEquals(MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "permitted",
                                                                  LIMIT_ATTRIBUTES), 2.0);
            Assert.assertEquals(MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "exceeded",
                                                                  LIMIT_ATTRIBUTES), 1.0);
            Assert.assertEquals(MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "in-flight",
                                                                  LIMIT_ATTRIBUTES), 2.0);
            Assert.assertEquals(
                    MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "max", LIMIT_ATTRIBUTES),
                    2.0);

            // And when permits are released the in-flight gauge drops back to zero
            a.getPermit().release();
            b.getPermit().release();
            Assert.assertEquals(MetricTestUtils.getReportedMetric(ConcurrencyLimitingEngine.METRIC_PREFIX + "in-flight",
                                                                  LIMIT_ATTRIBUTES), 0.0);
        }
    }
}
