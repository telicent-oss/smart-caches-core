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
package io.telicent.smart.cache.server.jaxrs.annotations;

import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitSpec;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Limits how many requests to the annotated resource method/class may be in-flight at once
 * <p>
 * If both a method and its class are annotated the method annotation applies.
 * </p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.METHOD, ElementType.TYPE })
public @interface ConcurrencyLimit {

    /**
     * Specifies a name for this concurrency limit, all resources using the same name share a single limit
     *
     * @return Name of the concurrency limit
     */
    String name();

    /**
     * Specifies the error title to produce when this concurrency limit is exceeded
     *
     * @return Error title
     */
    String errorTitle() default ConcurrencyLimitSpec.DEFAULT_ERROR_TITLE;

    /**
     * Specifies the error detail to produce when this concurrency limit is exceeded
     *
     * @return Error detail
     */
    String errorDetail() default ConcurrencyLimitSpec.DEFAULT_ERROR_DETAIL;

    /**
     * Specifies the maximum number of requests that may be in-flight at once
     * <p>
     * <strong>MUST</strong> be a non-negative, non-zero value.  There is intentionally no default.
     * </p>
     *
     * @return Max concurrency
     */
    int maxConcurrency();

    /**
     * Specifies the maximum wait time in milliseconds for a permit if the limit is currently exceeded
     * <p>
     * Defaults to {@code 0} meaning requests are immediately rejected.  Waiting requests hold a server thread so this
     * <strong>SHOULD</strong> be kept short.
     * </p>
     *
     * @return Wait time milliseconds
     */
    long waitTime() default 0;

    /**
     * Specifies the seconds a rejected client is advised to wait before retrying, sent as the {@code Retry-After}
     * header
     *
     * @return Retry after seconds
     */
    int retryAfterSeconds() default ConcurrencyLimitSpec.DEFAULT_RETRY_AFTER_SECONDS;
}
