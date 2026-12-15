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

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

/**
 * Represents a defined concurrency limit
 * <p>
 * Limits are global, all requests subject to a limit share one pool of permits.  Specs sharing a name share a pool, so
 * <strong>MUST</strong> have the same max concurrency and wait time.
 * </p>
 */
@Getter
@ToString
@EqualsAndHashCode
public class ConcurrencyLimitSpec {

    /**
     * Default concurrency limit error title
     */
    public static final String DEFAULT_ERROR_TITLE = "Service Unavailable";
    /**
     * Default concurrency limit error detail message
     */
    public static final String DEFAULT_ERROR_DETAIL = "Too many concurrent requests, please try again later";
    /**
     * Default seconds a client is advised to wait before retrying
     */
    public static final int DEFAULT_RETRY_AFTER_SECONDS = 1;

    private final String name;
    private final String errorTitle;
    private final String errorDetail;
    private final int maxConcurrency;
    private final long waitTime;
    private final int retryAfterSeconds;

    /**
     * Creates a new concurrency limit spec
     *
     * @param name              Name
     * @param errorTitle        Error title
     * @param errorDetail       Error detail
     * @param maxConcurrency    Maximum in-flight requests, no default so <strong>MUST</strong> be set
     * @param waitTime          Wait time (in milliseconds) to block for when obtaining a permit, defaults to none
     * @param retryAfterSeconds Seconds a rejected client is advised to wait before retrying
     */
    @Builder
    private ConcurrencyLimitSpec(String name, String errorTitle, String errorDetail, int maxConcurrency, long waitTime,
                                 int retryAfterSeconds) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("Limit name cannot be blank/empty");
        }
        this.name = name;
        this.errorTitle = StringUtils.firstNonBlank(errorTitle, DEFAULT_ERROR_TITLE);
        this.errorDetail = StringUtils.firstNonBlank(errorDetail, DEFAULT_ERROR_DETAIL);
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("Max concurrency must be a positive number");
        }
        this.maxConcurrency = maxConcurrency;
        // Normalise a negative wait time to a zero wait time
        this.waitTime = Math.max(waitTime, 0);
        this.retryAfterSeconds = retryAfterSeconds > 0 ? retryAfterSeconds : DEFAULT_RETRY_AFTER_SECONDS;
    }
}
