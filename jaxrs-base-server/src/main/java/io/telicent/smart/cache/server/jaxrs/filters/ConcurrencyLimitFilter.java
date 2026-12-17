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
package io.telicent.smart.cache.server.jaxrs.filters;

import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitResult;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitStatus;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyPermit;
import io.telicent.smart.cache.server.jaxrs.init.ConcurrencyLimitInit;
import io.telicent.smart.cache.server.jaxrs.model.Problem;
import jakarta.annotation.Priority;
import jakarta.servlet.ServletContext;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A JAX-RS request filter that applies {@link io.telicent.smart.cache.server.jaxrs.annotations.ConcurrencyLimit}
 * annotations
 * <p>
 * Acquired permits are stored in the {@link #PERMIT_PROPERTY} request property and released by the
 * {@link ConcurrencyLimitReleaseListener} when the request finishes.  Both are registered via the
 * {@link ConcurrencyLimitFeature}, this filter <strong>MUST NOT</strong> be registered on its own otherwise permits are
 * leaked.
 * </p>
 * <p>
 * Runs after the {@link RateLimitFilter} so rate limited requests never take a permit.
 * </p>
 */
@Priority(Priorities.USER + 100)
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PACKAGE)
public class ConcurrencyLimitFilter implements ContainerRequestFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConcurrencyLimitFilter.class);

    /**
     * Request property used to store the acquired {@link ConcurrencyPermit}
     */
    public static final String PERMIT_PROPERTY = ConcurrencyPermit.class.getCanonicalName();

    @Context
    private ResourceInfo resourceInfo;
    @Context
    private UriInfo uriInfo;
    @Context
    private HttpHeaders httpHeaders;
    @Context
    private ServletContext servletContext;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        if (resourceInfo == null) {
            // If we've not got our resource info populated we cannot find any limits so nothing to do
            return;
        }

        JaxRsConcurrencyLimitingEngine engine = (JaxRsConcurrencyLimitingEngine) this.servletContext.getAttribute(
                ConcurrencyLimitInit.ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE);
        if (engine == null) {
            // Only fail if this resource is actually limited, otherwise applications that don't use concurrency
            // limits would be broken by not configuring the engine
            if (JaxRsConcurrencyLimitingEngine.findLimit(this.resourceInfo) != null) {
                invalidLimits(requestContext, ConcurrencyLimitResult.builder()
                                                                    .status(ConcurrencyLimitStatus.Invalid)
                                                                    .errorTitle(
                                                                            "No Concurrency Limiting Engine Configured")
                                                                    .errorDetail(
                                                                            "No Concurrency Limiting Engine was configured but this resource has a concurrency limit.  Refusing to service requests as unclear if concurrency limits should apply or not.")
                                                                    .build());
            }
            return;
        }

        ConcurrencyLimitResult result = engine.acquire(this.resourceInfo);
        if (result.getStatus() == ConcurrencyLimitStatus.Permitted) {
            storePermit(requestContext, result.getPermit());
        } else if (result.getStatus() == ConcurrencyLimitStatus.Exceeded) {
            abortRequest(requestContext, result);
        } else if (result.getStatus() == ConcurrencyLimitStatus.Invalid) {
            invalidLimits(requestContext, result);
        }
        // Otherwise no concurrency limit applies
    }

    /**
     * Stores the permit so it can be released when the request finishes
     *
     * @param requestContext Request context
     * @param permit         Permit
     */
    private static void storePermit(ContainerRequestContext requestContext, ConcurrencyPermit permit) {
        try {
            requestContext.setProperty(PERMIT_PROPERTY, permit);
        } catch (RuntimeException e) {
            // If we can't store the permit it can never be released, so release it now
            permit.release();
            throw e;
        }
    }

    /**
     * Aborts the request with a 500 Internal Server Error due to invalid concurrency limits
     *
     * @param requestContext Request context
     * @param result         Concurrency limit result
     */
    private void invalidLimits(ContainerRequestContext requestContext, ConcurrencyLimitResult result) {
        // Log the actual invalid reason server side
        LOGGER.warn("Invalid concurrency limits ({}): {}", result.getLimitName(), result.getErrorDetail());

        // Send the client a generic error message
        requestContext.abortWith(Problem.builder()
                                        .status(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode())
                                        .title("Misconfigured Concurrency Limits")
                                        .detail("This application configures invalid concurrency limits for requests to /" + this.uriInfo.getPath())
                                        .type("Invalid Configuration")
                                        .build()
                                        .toResponse(this.httpHeaders));
    }

    /**
     * Aborts the request with a 503 Service Unavailable and a {@code Retry-After} header
     *
     * @param requestContext Request context
     * @param result         Concurrency limit result
     */
    private void abortRequest(ContainerRequestContext requestContext, ConcurrencyLimitResult result) {
        Response response = Problem.builder()
                                   .status(Response.Status.SERVICE_UNAVAILABLE.getStatusCode())
                                   .title(result.getErrorTitle())
                                   .detail(result.getErrorDetail())
                                   .type("Service Unavailable")
                                   .build()
                                   .toResponse(this.httpHeaders);
        requestContext.abortWith(
                Response.fromResponse(response).header(HttpHeaders.RETRY_AFTER, result.getRetryAfterSeconds()).build());
    }
}
