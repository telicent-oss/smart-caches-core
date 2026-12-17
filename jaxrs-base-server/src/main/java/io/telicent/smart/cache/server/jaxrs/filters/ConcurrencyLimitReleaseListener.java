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

import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyPermit;
import org.glassfish.jersey.server.monitoring.ApplicationEvent;
import org.glassfish.jersey.server.monitoring.ApplicationEventListener;
import org.glassfish.jersey.server.monitoring.RequestEvent;
import org.glassfish.jersey.server.monitoring.RequestEventListener;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Releases permits acquired by the {@link ConcurrencyLimitFilter} when a request finishes
 * <p>
 * Uses the Jersey {@link RequestEvent.Type#FINISHED} event since it fires exactly once on every completion path,
 * including after the response body is written, on exceptions, client aborts and async completion.  A response filter
 * is not used as it runs before the response body is written.
 * </p>
 */
public class ConcurrencyLimitReleaseListener implements ApplicationEventListener {

    @Override
    public void onEvent(ApplicationEvent event) {
        // No application events of interest
    }

    @Override
    public RequestEventListener onRequest(RequestEvent requestEvent) {
        return new PermitReleaser();
    }

    /**
     * Per-request listener that releases the request's permit when it finishes
     * <p>
     * The permit is captured as soon as it is visible because request properties may no longer be readable when an
     * async request finishes on another thread.
     * </p>
     */
    static final class PermitReleaser implements RequestEventListener {
        private final AtomicReference<ConcurrencyPermit> permit = new AtomicReference<>();

        @Override
        public void onEvent(RequestEvent event) {
            if (this.permit.get() == null && event.getContainerRequest() != null && event.getContainerRequest()
                                                                                          .getProperty(
                                                                                                  ConcurrencyLimitFilter.PERMIT_PROPERTY) instanceof ConcurrencyPermit found) {
                this.permit.compareAndSet(null, found);
            }
            ConcurrencyPermit held = this.permit.get();
            if (event.getType() == RequestEvent.Type.FINISHED && held != null) {
                held.release();
            }
        }
    }
}
