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
package io.telicent.smart.cache.server.jaxrs.applications;

import io.telicent.servlet.auth.jwt.jaxrs3.JwtAuthFilter;
import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitConfig;
import io.telicent.smart.cache.projectors.utils.ratelimits.RateLimitConfig;
import io.telicent.smart.cache.server.jaxrs.errors.*;
import io.telicent.smart.cache.server.jaxrs.filters.*;
import io.telicent.smart.cache.server.jaxrs.resources.AbstractHealthResource;
import io.telicent.smart.cache.server.jaxrs.resources.VersionInfoResource;
import io.telicent.smart.cache.server.jaxrs.writers.ProblemPlainTextWriter;
import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.core.Application;
import org.glassfish.jersey.server.ServerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Abstract definition of our JAX-RS Search Application
 * <p>
 * This installs a set of common exception mappers and request/response filters.  Derived application classes should
 * override {@link #getClasses()}, ensuring they call this implementation of it and appending their application specific
 * classes to the list before returning it.
 * </p>
 */
@ApplicationPath("/")
public abstract class AbstractApplication extends Application {
    private static final Logger LOGGER = LoggerFactory.getLogger(AbstractApplication.class);

    @Override
    public Set<Class<?>> getClasses() {
        Set<Class<?>> classes = new LinkedHashSet<>();
        // Exception Mappers
        // These translate the error responses into RFC 7807 compliant Problem JSON structures
        classes.add(ConstraintViolationMapper.class);
        classes.add(ParamExceptionMapper.class);
        classes.add(NotFoundExceptionMapper.class);
        classes.add(NotAllowedExceptionMapper.class);
        classes.add(MultiExceptionMapper.class);
        classes.add(FallbackExceptionMapper.class);

        // Request Filters
        if (this.isAuthEnabled()) {
            // We add authentication and authorization only if the application indicates auth is enabled.
            classes.add(JwtAuthFilter.class); // Enforces Authentication (valid, signed JWT presented)
            classes.add(UserInfoFilter.class); // Exchange JWTs for User Info (via OIDC /userinfo endpoint)
            classes.add(DataSecurityPluginContextFilter.class); // Injects Data Security Plugin API RequestContext
            classes.add(TelicentAuthorizationFilter.class); // Enforces Authorization Policy
        }
        classes.add(RequestIdFilter.class); // Add Request-ID to requests
        classes.add(RejectEmptyBodyFilter.class); // Reject POST/PUT/PATCH with empty body when resource requires a body
        classes.add(FailureLoggingFilter.class); // Log any responses with status codes >= 400
        classes.add(
                RequireContextFilter.class); // Allows RequireContextAttribute annotations to trigger 503 Service Unavailable responses when application is misconfigured

        // Enable rate limiting if not explicitly disabled
        if (isRateLimitingEnabled()) {
            classes.add(RateLimitFilter.class);
        }

        // Enable concurrency limiting if not explicitly disabled
        if (isConcurrencyLimitingEnabled()) {
            classes.add(ConcurrencyLimitFeature.class);
        }

        // Message Body Writers
        classes.add(ProblemPlainTextWriter.class);

        // Health Resource
        Class<? extends AbstractHealthResource> healthResourceClass = getHealthResourceClass();
        if (healthResourceClass != null) {
            classes.add(healthResourceClass);
        } else {
            LOGGER.warn("No standardised Health Resource available for application {}",
                        this.getClass().getCanonicalName());
        }

        // Version Info Resource
        classes.add(VersionInfoResource.class);

        return classes;
    }

    /**
     * Gets whether rate limiting is enabled for this application
     * <p>
     * Default implementation returns true <strong>UNLESS</strong> the {@link RateLimitConfig#DISABLE_RATE_LIMITS}
     * configuration is set explicitly to {@code true}.
     * </p>
     * <p>
     * If an application does not want to enforce rate limits, or simply does not use the
     * {@link io.telicent.smart.cache.server.jaxrs.annotations.RateLimit} annotation on any of its resources then it
     * would be better to override and explicitly return {@code false} for this method as checking what rate limits
     * apply does incur a small cost on each request.
     * </p>
     *
     * @return True if enabled, false otherwise
     */
    protected boolean isRateLimitingEnabled() {
        return !Configurator.get(RateLimitConfig.DISABLE_RATE_LIMITS, Boolean::parseBoolean, false);
    }

    /**
     * Gets whether concurrency limiting is enabled for this application
     * <p>
     * Default implementation returns true <strong>UNLESS</strong> the
     * {@link ConcurrencyLimitConfig#DISABLE_CONCURRENCY_LIMITS} configuration is set explicitly to {@code true}.
     * </p>
     *
     * @return True if enabled, false otherwise
     */
    protected boolean isConcurrencyLimitingEnabled() {
        return !Configurator.get(ConcurrencyLimitConfig.DISABLE_CONCURRENCY_LIMITS, Boolean::parseBoolean, false);
    }

    /**
     * Indicates whether authentication should be enabled
     *
     * @return True if enabled, false otherwise
     */
    protected boolean isAuthEnabled() {
        return false;
    }

    /**
     * Gets the health resource class that should be used for the application
     * <p>
     * The derived application <strong>MAY</strong> choose to return {@code null} here to indicate that they don't want
     * to provide a {@code /healthz} endpoint, or that they are implementing their own endpoint without using
     * {@link AbstractHealthResource}.  However, implementations <strong>SHOULD</strong> create their health endpoint by
     * deriving from {@link AbstractHealthResource} wherever possible as it handles common error conditions and DoS
     * mitigations for the endpoint.
     * </p>
     *
     * @return Health Resource class, or {@code null}
     */
    protected abstract Class<? extends AbstractHealthResource> getHealthResourceClass();

    /**
     * Disabling WADL to avoid distracting warnings in the logs.
     *
     * @return a map of properties to apply
     */
    @Override
    public Map<String, Object> getProperties() {
        return Map.of(ServerProperties.WADL_FEATURE_DISABLE, true);
    }

}
