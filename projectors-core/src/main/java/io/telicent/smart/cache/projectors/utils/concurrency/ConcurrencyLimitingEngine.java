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

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongGauge;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import io.telicent.smart.cache.observability.TelicentMetrics;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Abstract concurrency limiting engine which allows concurrency limits to be applied in various contexts, e.g. see the
 * {@code ConcurrencyLimitFilter} in our {@code jaxrs-base-server} module.
 * <p>
 * In particular see {@link #acquire(Object)} for discussion of behaviour.
 * </p>
 *
 * @param <TRequest> Request type
 */
// S119 - Properly named generic parameters are far more informative than single character ones
@SuppressWarnings("java:S119")
public abstract class ConcurrencyLimitingEngine<TRequest> implements Closeable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConcurrencyLimitingEngine.class);

    protected static final String METRIC_PREFIX = "concurrency.limit.";
    protected static final AttributeKey<String> LIMIT_ATTRIBUTE = AttributeKey.stringKey("limit");

    private final LongCounter exceededCounter;
    private final LongCounter notApplicableCounter;
    private final LongCounter invalidCounter;
    private final LongCounter permittedCounter;
    private final ObservableLongGauge inFlightGauge;
    private final ObservableLongGauge maxGauge;
    private final Map<String, Limiter> limiters = new ConcurrentHashMap<>();

    /**
     * Creates a new concurrency limiting engine
     */
    protected ConcurrencyLimitingEngine() {
        Meter meter = TelicentMetrics.getMeter("projectors-core");
        this.exceededCounter = counter(meter, "exceeded",
                                       "Counts how many requests were rejected by the concurrency limiter for exceeding the concurrency limit");
        this.notApplicableCounter = counter(meter, "not-applicable",
                                            "Counts how many requests were permitted by the concurrency limiter as no concurrency limits applied to them");
        this.invalidCounter = counter(meter, "invalid",
                                      "Counts how many requests were rejected due to invalid concurrency limit configuration");
        this.permittedCounter = counter(meter, "permitted",
                                        "Counts how many requests were permitted by the concurrency limiter as they were within the applicable concurrency limit");
        this.inFlightGauge = meter.gaugeBuilder(METRIC_PREFIX + "in-flight")
                                  .setDescription("Gauge tracking how many requests currently hold a permit for each concurrency limit")
                                  .ofLongs()
                                  .buildWithCallback(perLimitCallback(Limiter::inFlight));
        this.maxGauge = meter.gaugeBuilder(METRIC_PREFIX + "max")
                             .setDescription("Gauge tracking the effective maximum concurrency for each concurrency limit")
                             .ofLongs()
                             .buildWithCallback(perLimitCallback(l -> l.maxConcurrency));
    }

    /**
     * Creates a new concurrency limit counter metric
     *
     * @param meter       Meter
     * @param suffix      Metric name suffix
     * @param description Metric description
     * @return Concurrency limit counter
     */
    private static LongCounter counter(Meter meter, String suffix, String description) {
        return meter.counterBuilder(METRIC_PREFIX + suffix).setDescription(description).build();
    }

    /**
     * Creates a gauge callback that records a value for each known limit
     *
     * @param valueFunction Function that extracts the value from a limiter
     * @return Callback
     */
    private Consumer<ObservableLongMeasurement> perLimitCallback(ToLongFunction<Limiter> valueFunction) {
        return m -> this.limiters.forEach(
                (name, limiter) -> m.record(valueFunction.applyAsLong(limiter), Attributes.of(LIMIT_ATTRIBUTE, name)));
    }

    /**
     * Discovers and applies the concurrency limit, returning the result
     * <p>
     * Callers <strong>MUST</strong> inspect the result and act accordingly, this engine guarantees not to throw an
     * {@link Exception} transforming any error into an {@link ConcurrencyLimitStatus#Invalid} result.  If permitted,
     * callers <strong>MUST</strong> release the result's permit when the request completes, on every completion path,
     * otherwise the permit is leaked.
     * </p>
     * <p>
     * The concurrency limit application process is as follows:
     * </p>
     * <ol>
     *     <li>Discovers the applicable limits (calls {@link #discoverConcurrencyLimits(Object)}).</li>
     *     <li>If no limits apply returns a {@link ConcurrencyLimitResult#notApplicable()} result.</li>
     *     <li>Validates the discovered limit (see below), if invalid returns an invalid result.</li>
     *     <li>Tries to acquire a permit from the limit's pool, waiting up to its wait time.  If acquired returns a
     *     {@link ConcurrencyLimitResult#permitted(ConcurrencyLimitSpec, ConcurrencyPermit)} result, otherwise a
     *     {@link ConcurrencyLimitResult#exceeded(ConcurrencyLimitSpec)} result.</li>
     * </ol>
     * <h3>Concurrency Limit Validity</h3>
     * <p>
     * At most one limit may apply to a request.  Limits sharing a name share a pool, so <strong>MUST</strong> have the
     * same max concurrency and wait time.
     * </p>
     *
     * @param request Request
     * @return Result
     */
    public final ConcurrencyLimitResult acquire(TRequest request) {
        ConcurrencyLimitSpec limit;
        Limiter limiter;
        try {
            List<ConcurrencyLimitSpec> limits = discoverConcurrencyLimits(request);
            if (limits == null || limits.isEmpty()) {
                this.notApplicableCounter.add(1);
                return ConcurrencyLimitResult.notApplicable();
            }
            if (limits.size() > 1) {
                this.invalidCounter.add(1);
                return invalid("Multiple Concurrency Limits", String.format(
                        "%,d concurrency limits (%s) apply to this request but at most one concurrency limit is permitted per request",
                        limits.size(), StringUtils.join(limits.stream().map(ConcurrencyLimitSpec::getName).toList(),
                                                        ", ")));
            }

            limit = limits.get(0);
            final ConcurrencyLimitSpec spec = limit;
            limiter = this.limiters.computeIfAbsent(limit.getName(), name -> Limiter.create(spec));
            if (!limiter.isCompatibleWith(limit)) {
                this.invalidCounter.add(1);
                return invalid("Conflicting Concurrency Limits", String.format(
                        "Concurrency limit '%s' is declared with maxConcurrency %,d and waitTime %,d but a limit with the same name was previously declared with maxConcurrency %,d and waitTime %,d.  All limits sharing a name MUST share the same configuration.",
                        limit.getName(), limit.getMaxConcurrency(), limit.getWaitTime(), limiter.declaredMax,
                        limiter.declaredWaitTime));
            }
        } catch (Exception e) {
            // Any exception in discovering/configuring limits is treated as invalid configuration
            this.invalidCounter.add(1);
            return invalid("Invalid Concurrency Limit Configuration", e.getMessage());
        }

        // NB - Between acquiring a permit and wrapping it in a ConcurrencyPermit nothing may throw, otherwise the
        //      permit would be leaked
        if (limiter.tryAcquire()) {
            ConcurrencyPermit permit = new ConcurrencyPermit(limiter.name, limiter.semaphore);
            this.permittedCounter.add(1, Attributes.of(LIMIT_ATTRIBUTE, limiter.name));
            return ConcurrencyLimitResult.permitted(limit, permit);
        } else {
            this.exceededCounter.add(1, Attributes.of(LIMIT_ATTRIBUTE, limiter.name));
            return ConcurrencyLimitResult.exceeded(limit);
        }
    }

    /**
     * Generates an invalid configuration result
     *
     * @param title  Error title
     * @param detail Error detail
     * @return Invalid result
     */
    private static ConcurrencyLimitResult invalid(String title, String detail) {
        return ConcurrencyLimitResult.builder()
                                     .status(ConcurrencyLimitStatus.Invalid)
                                     .errorTitle(title)
                                     .errorDetail(detail)
                                     .build();
    }

    /**
     * Discovers the concurrency limits that apply, how these are discovered is left to the concrete implementation
     *
     * @param request Request
     * @return Discovered concurrency limits, may be an empty list if no limits apply
     */
    protected abstract List<ConcurrencyLimitSpec> discoverConcurrencyLimits(TRequest request);

    /**
     * Gets the number of in-flight requests for the given limit
     *
     * @param limitName Limit name
     * @return In-flight requests, {@code 0} if the limit has not been used
     */
    public final int getInFlight(String limitName) {
        Limiter limiter = this.limiters.get(limitName);
        return limiter != null ? limiter.inFlight() : 0;
    }

    /**
     * Gets the max concurrency for the given limit, including any runtime override
     *
     * @param limitName Limit name
     * @return Max concurrency, {@code -1} if the limit has not been used
     */
    public final int getMaxConcurrency(String limitName) {
        Limiter limiter = this.limiters.get(limitName);
        return limiter != null ? limiter.maxConcurrency : -1;
    }

    @Override
    public void close() {
        this.inFlightGauge.close();
        this.maxGauge.close();
    }

    /**
     * Runtime state for a single named limit
     */
    private static final class Limiter {
        private final String name;
        private final int declaredMax;
        private final long declaredWaitTime;
        private final int maxConcurrency;
        private final Duration waitTime;
        private final Semaphore semaphore;

        private Limiter(ConcurrencyLimitSpec spec, int maxConcurrency, Duration waitTime) {
            this.name = spec.getName();
            this.declaredMax = spec.getMaxConcurrency();
            this.declaredWaitTime = spec.getWaitTime();
            this.maxConcurrency = maxConcurrency;
            this.waitTime = waitTime;
            // Fair so that requests which wait for a permit are served in arrival order
            this.semaphore = new Semaphore(maxConcurrency, true);
        }

        static Limiter create(ConcurrencyLimitSpec spec) {
            Limiter limiter = new Limiter(spec, ConcurrencyLimitConfig.maxConcurrency(spec),
                                          ConcurrencyLimitConfig.waitTime(spec));
            // Fine to log at info level as this is only called once per limit name, useful as overrides may mean the
            // effective configuration differs from the application defined limit
            LOGGER.info("Concurrency limit {} ({}) has resolved configuration of maxConcurrency={}, waitTime={}",
                        spec.getName(), spec, limiter.maxConcurrency, limiter.waitTime);
            return limiter;
        }

        boolean isCompatibleWith(ConcurrencyLimitSpec spec) {
            return spec.getMaxConcurrency() == this.declaredMax && spec.getWaitTime() == this.declaredWaitTime;
        }

        boolean tryAcquire() {
            if (this.waitTime.isZero()) {
                return this.semaphore.tryAcquire();
            }
            try {
                return this.semaphore.tryAcquire(this.waitTime.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                // Interrupted while waiting, no permit was acquired so treat as exceeded and preserve the interrupt
                Thread.currentThread().interrupt();
                return false;
            }
        }

        int inFlight() {
            return this.maxConcurrency - this.semaphore.availablePermits();
        }
    }
}
