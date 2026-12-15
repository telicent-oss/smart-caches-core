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

import java.util.Objects;

/**
 * Represents the result of a {@link ConcurrencyLimitingEngine} decision
 * <p>
 * A {@link ConcurrencyLimitStatus#Permitted} result holds a permit that <strong>MUST</strong> be released when the
 * request completes.  Other results hold {@link ConcurrencyPermit#NONE}, so callers may always release.
 * </p>
 */
@Getter
@ToString
@EqualsAndHashCode
public class ConcurrencyLimitResult {

    private final ConcurrencyLimitStatus status;
    private final String limitName;
    private final String errorTitle;
    private final String errorDetail;
    private final int retryAfterSeconds;
    @EqualsAndHashCode.Exclude
    private final ConcurrencyPermit permit;

    /**
     * Creates a result indicating the given concurrency limit was exceeded and that the request is not permitted
     *
     * @param spec Concurrency limit specification
     * @return Exceeded result
     */
    public static ConcurrencyLimitResult exceeded(ConcurrencyLimitSpec spec) {
        return ConcurrencyLimitResult.builder()
                                     .status(ConcurrencyLimitStatus.Exceeded)
                                     .limitName(spec.getName())
                                     .errorTitle(spec.getErrorTitle())
                                     .errorDetail(spec.getErrorDetail())
                                     .retryAfterSeconds(spec.getRetryAfterSeconds())
                                     .build();
    }

    /**
     * Creates a result indicating that no concurrency limits were applicable and that the request is permitted
     *
     * @return Not Applicable result
     */
    public static ConcurrencyLimitResult notApplicable() {
        return ConcurrencyLimitResult.builder().status(ConcurrencyLimitStatus.NotApplicable).build();
    }

    /**
     * Creates a result indicating that the request acquired a permit and was permitted
     *
     * @param spec   Concurrency limit specification
     * @param permit Acquired permit
     * @return Permitted result
     */
    public static ConcurrencyLimitResult permitted(ConcurrencyLimitSpec spec, ConcurrencyPermit permit) {
        return ConcurrencyLimitResult.builder()
                                     .status(ConcurrencyLimitStatus.Permitted)
                                     .limitName(spec.getName())
                                     .permit(Objects.requireNonNull(permit, "Permit cannot be null"))
                                     .build();
    }

    @Builder
    private ConcurrencyLimitResult(ConcurrencyLimitStatus status, String limitName, String errorTitle,
                                   String errorDetail, int retryAfterSeconds, ConcurrencyPermit permit) {
        this.status = Objects.requireNonNull(status, "Status cannot be null");
        this.limitName = limitName;
        this.errorTitle = StringUtils.firstNonBlank(errorTitle, ConcurrencyLimitSpec.DEFAULT_ERROR_TITLE);
        this.errorDetail = StringUtils.firstNonBlank(errorDetail, ConcurrencyLimitSpec.DEFAULT_ERROR_DETAIL);
        this.retryAfterSeconds =
                retryAfterSeconds > 0 ? retryAfterSeconds : ConcurrencyLimitSpec.DEFAULT_RETRY_AFTER_SECONDS;
        if (status != ConcurrencyLimitStatus.Permitted && permit != null && permit != ConcurrencyPermit.NONE) {
            throw new IllegalArgumentException("Only a Permitted result may hold a permit");
        }
        this.permit = permit != null ? permit : ConcurrencyPermit.NONE;
    }

    /**
     * Does this result indicate the request is permitted?
     *
     * @return True if permitted, false otherwise
     */
    public boolean isPermitted() {
        return this.status == ConcurrencyLimitStatus.NotApplicable || this.status == ConcurrencyLimitStatus.Permitted;
    }

    /**
     * Does this result indicate the request is rejected?
     *
     * @return True if rejected, false otherwise
     */
    public boolean isRejected() {
        return this.status == ConcurrencyLimitStatus.Invalid || this.status == ConcurrencyLimitStatus.Exceeded;
    }
}
