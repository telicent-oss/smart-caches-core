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
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitSpec;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitingEngine;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyPermit;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.monitoring.ApplicationEvent;
import org.glassfish.jersey.server.monitoring.RequestEvent;
import org.glassfish.jersey.server.monitoring.RequestEventListener;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TestConcurrencyLimitReleaseListener {

    private static final ConcurrencyLimitSpec LIMIT =
            ConcurrencyLimitSpec.builder().name("test").maxConcurrency(1).build();

    private static class Engine extends ConcurrencyLimitingEngine<Object> {
        @Override
        protected List<ConcurrencyLimitSpec> discoverConcurrencyLimits(Object request) {
            return List.of(LIMIT);
        }
    }

    private static RequestEvent event(RequestEvent.Type type, Object permit) {
        RequestEvent event = mock(RequestEvent.class);
        ContainerRequest request = mock(ContainerRequest.class);
        when(event.getType()).thenReturn(type);
        when(event.getContainerRequest()).thenReturn(request);
        when(request.getProperty(ConcurrencyLimitFilter.PERMIT_PROPERTY)).thenReturn(permit);
        return event;
    }

    @Test
    public void givenListener_whenApplicationEvent_thenNoOp() {
        // Given, When and Then
        new ConcurrencyLimitReleaseListener().onEvent(mock(ApplicationEvent.class));
    }

    @Test
    public void givenRequestWithPermit_whenFinished_thenReleased() {
        // Given
        try (Engine engine = new Engine()) {
            ConcurrencyLimitResult result = engine.acquire(new Object());
            RequestEventListener listener = new ConcurrencyLimitReleaseListener().onRequest(mock(RequestEvent.class));

            // When
            listener.onEvent(event(RequestEvent.Type.REQUEST_FILTERED, result.getPermit()));
            Assert.assertTrue(result.getPermit().isHeld(), "Should not release before the request finishes");
            listener.onEvent(event(RequestEvent.Type.FINISHED, result.getPermit()));

            // Then
            Assert.assertFalse(result.getPermit().isHeld());
            Assert.assertEquals(engine.getInFlight("test"), 0);
        }
    }

    @Test
    public void givenPermitNoLongerVisibleWhenFinished_whenFinished_thenCapturedPermitReleased() {
        // Given - simulates async completion where request properties are no longer readable
        try (Engine engine = new Engine()) {
            ConcurrencyLimitResult result = engine.acquire(new Object());
            RequestEventListener listener = new ConcurrencyLimitReleaseListener().onRequest(mock(RequestEvent.class));
            listener.onEvent(event(RequestEvent.Type.RESOURCE_METHOD_FINISHED, result.getPermit()));

            // When
            listener.onEvent(event(RequestEvent.Type.FINISHED, null));

            // Then
            Assert.assertEquals(engine.getInFlight("test"), 0);
        }
    }

    @Test
    public void givenRequestWithoutPermit_whenFinished_thenNothingHappens() {
        // Given
        RequestEventListener listener = new ConcurrencyLimitReleaseListener().onRequest(mock(RequestEvent.class));

        // When and Then
        listener.onEvent(event(RequestEvent.Type.MATCHING_START, null));
        listener.onEvent(event(RequestEvent.Type.FINISHED, "not a permit"));
        listener.onEvent(event(RequestEvent.Type.FINISHED, ConcurrencyPermit.NONE));
    }

    @Test
    public void givenEventWithoutRequest_whenProcessing_thenIgnored() {
        // Given
        RequestEventListener listener = new ConcurrencyLimitReleaseListener().onRequest(mock(RequestEvent.class));
        RequestEvent event = mock(RequestEvent.class);
        when(event.getType()).thenReturn(RequestEvent.Type.FINISHED);

        // When and Then
        listener.onEvent(event);
    }

    @Test
    public void givenEachRequest_whenListening_thenSeparateListeners() {
        // Given
        ConcurrencyLimitReleaseListener listener = new ConcurrencyLimitReleaseListener();

        // When and Then
        Assert.assertNotSame(listener.onRequest(mock(RequestEvent.class)),
                             listener.onRequest(mock(RequestEvent.class)));
    }
}
