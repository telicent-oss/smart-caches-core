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

import io.telicent.smart.cache.server.jaxrs.resources.AbstractHealthResource;
import io.telicent.smart.cache.server.jaxrs.resources.ConcurrencyResource;
import io.telicent.smart.cache.server.jaxrs.resources.ConcurrencyStatusResource;
import io.telicent.smart.cache.server.jaxrs.resources.StatusHealthResource;
import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;

import java.util.Set;

/**
 * Test application with concurrency limiting enabled
 */
public class ConcurrencyLimitedApplication extends AbstractApplication {

    /**
     * Header that causes {@link AbortFilter} to abort the request after the concurrency limit filter has run
     */
    public static final String ABORT_HEADER = "X-Test-Abort";

    @Override
    public Set<Class<?>> getClasses() {
        Set<Class<?>> classes = super.getClasses();
        classes.add(ConcurrencyResource.class);
        classes.add(ConcurrencyStatusResource.class);
        classes.add(AbortFilter.class);
        return classes;
    }

    @Override
    protected Class<? extends AbstractHealthResource> getHealthResourceClass() {
        return StatusHealthResource.class;
    }

    @Override
    protected boolean isRateLimitingEnabled() {
        return false;
    }

    /**
     * Aborts requests carrying the {@link #ABORT_HEADER}, runs after the concurrency limit filter
     */
    @Priority(Priorities.USER + 200)
    public static class AbortFilter implements ContainerRequestFilter {
        @Override
        public void filter(ContainerRequestContext requestContext) {
            if (requestContext.getHeaderString(ABORT_HEADER) != null) {
                requestContext.abortWith(Response.status(418).build());
            }
        }
    }
}
