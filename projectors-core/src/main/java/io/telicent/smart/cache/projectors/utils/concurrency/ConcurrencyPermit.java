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

import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A permit from a {@link ConcurrencyLimitingEngine} that <strong>MUST</strong> be released when the request completes
 * <p>
 * Only the first {@link #release()} returns the permit, later calls are no-ops.  This prevents a request with several
 * completion paths from inflating the limit, as a {@link Semaphore} does not track who holds its permits.
 * </p>
 */
public final class ConcurrencyPermit implements AutoCloseable {

    /**
     * A permit that holds nothing, used by results where no permit was acquired
     */
    public static final ConcurrencyPermit NONE = new ConcurrencyPermit();

    private final String limitName;
    private final Semaphore semaphore;
    private final AtomicBoolean released;

    private ConcurrencyPermit() {
        this.limitName = null;
        this.semaphore = null;
        this.released = new AtomicBoolean(true);
    }

    /**
     * Creates a new permit, the permit <strong>MUST</strong> already have been acquired from the semaphore
     *
     * @param limitName Limit name
     * @param semaphore Semaphore the permit was acquired from
     */
    ConcurrencyPermit(String limitName, Semaphore semaphore) {
        this.limitName = Objects.requireNonNull(limitName, "Limit name cannot be null");
        this.semaphore = Objects.requireNonNull(semaphore, "Semaphore cannot be null");
        this.released = new AtomicBoolean(false);
    }

    /**
     * Gets the limit name
     *
     * @return Limit name, {@code null} for {@link #NONE}
     */
    public String getLimitName() {
        return this.limitName;
    }

    /**
     * Is this permit currently held, i.e. not yet released?
     *
     * @return True if held, false otherwise
     */
    public boolean isHeld() {
        return !this.released.get();
    }

    /**
     * Releases the permit, if not already released
     *
     * @return True if this call released the permit, false otherwise
     */
    public boolean release() {
        if (this.released.compareAndSet(false, true)) {
            this.semaphore.release();
            return true;
        }
        return false;
    }

    /**
     * Releases the permit, see {@link #release()}
     */
    @Override
    public void close() {
        release();
    }

    @Override
    public String toString() {
        return "ConcurrencyPermit(limitName=" + this.limitName + ", held=" + isHeld() + ")";
    }
}
