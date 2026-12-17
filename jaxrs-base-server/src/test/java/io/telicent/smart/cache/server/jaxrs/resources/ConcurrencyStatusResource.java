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
package io.telicent.smart.cache.server.jaxrs.resources;

import io.telicent.smart.cache.server.jaxrs.filters.JaxRsConcurrencyLimitingEngine;
import io.telicent.smart.cache.server.jaxrs.init.ConcurrencyLimitInit;
import jakarta.servlet.ServletContext;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;

/**
 * Test resource exposing concurrency limit state, not itself limited
 */
@Path("/concurrency-status")
public class ConcurrencyStatusResource {

    @GET
    @Path("/{name}")
    @Produces(MediaType.TEXT_PLAIN)
    public String inFlight(@Context ServletContext servletContext, @PathParam("name") String name) {
        JaxRsConcurrencyLimitingEngine engine = (JaxRsConcurrencyLimitingEngine) servletContext.getAttribute(
                ConcurrencyLimitInit.ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE);
        return Integer.toString(engine != null ? engine.getInFlight(name) : -1);
    }
}
