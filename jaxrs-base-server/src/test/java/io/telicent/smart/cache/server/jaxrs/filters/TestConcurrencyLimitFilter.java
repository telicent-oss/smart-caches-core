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

import com.github.benmanes.caffeine.cache.Caffeine;
import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.configuration.sources.PropertiesSource;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitConfig;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyPermit;
import io.telicent.smart.cache.server.jaxrs.init.ConcurrencyLimitInit;
import io.telicent.smart.cache.server.jaxrs.model.Problem;
import io.telicent.smart.cache.server.jaxrs.resources.ConcurrencyResource;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.mockito.ArgumentCaptor;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.util.Properties;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class TestConcurrencyLimitFilter extends AbstractRequestFilterTests {

    private JaxRsConcurrencyLimitingEngine engine;

    @Override
    protected ContainerRequestFilter createFilter() {
        return new ConcurrencyLimitFilter(this.resourceInfo, this.uriInfo, this.httpHeaders, this.servletContext);
    }

    @AfterMethod
    public void closeEngine() {
        if (this.engine != null) {
            this.engine.close();
            this.engine = null;
        }
        Configurator.reset();
    }

    private void configureEngine() {
        this.engine = new JaxRsConcurrencyLimitingEngine(Caffeine.newBuilder().build());
        this.attributes.put(ConcurrencyLimitInit.ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE, this.engine);
    }

    private void configureResource(Class<?> resourceClass, String method) throws NoSuchMethodException {
        when(this.resourceInfo.getResourceClass()).thenAnswer(invocation -> resourceClass);
        when(this.resourceInfo.getResourceMethod()).thenReturn(resourceClass.getMethod(method));
        when(this.uriInfo.getPath()).thenReturn("test");
    }

    private ConcurrencyPermit verifyPermitStored() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(this.requestContext).setProperty(eq(ConcurrencyLimitFilter.PERMIT_PROPERTY), captor.capture());
        Assert.assertTrue(captor.getValue() instanceof ConcurrencyPermit);
        return (ConcurrencyPermit) captor.getValue();
    }

    private void verifyPassedThrough() {
        verify(this.requestContext, never()).abortWith(any());
        verify(this.requestContext, never()).setProperty(any(), any());
    }

    @Test
    public void givenNoResourceInfo_whenFiltering_thenNothingHappens() throws IOException {
        // Given
        ContainerRequestFilter filter = new ConcurrencyLimitFilter(null, this.uriInfo, this.httpHeaders,
                                                                   this.servletContext);

        // When
        filter.filter(this.requestContext);

        // Then
        verifyPassedThrough();
    }

    @Test
    public void givenNoEngineAndUnlimitedResource_whenFiltering_thenPassesThrough() throws Exception {
        // Given
        configureResource(Object.class, "toString");

        // When
        applyFilter();

        // Then
        verifyPassedThrough();
    }

    @Test
    public void givenNoEngineAndLimitedResource_whenFiltering_thenInternalServerError() throws Exception {
        // Given
        configureResource(ConcurrencyResource.class, "block");

        // When
        applyFilter();

        // Then
        Problem problem = verifyProblemResponse(Response.Status.INTERNAL_SERVER_ERROR);
        Assert.assertEquals(problem.getTitle(), "Misconfigured Concurrency Limits");
    }

    @Test
    public void givenEngineAndUnlimitedResource_whenFiltering_thenPassesThrough() throws Exception {
        // Given
        configureEngine();
        configureResource(Object.class, "toString");

        // When
        applyFilter();

        // Then
        verifyPassedThrough();
    }

    @Test
    public void givenEngineAndLimitedResource_whenFiltering_thenPermitStored() throws Exception {
        // Given
        configureEngine();
        configureResource(ConcurrencyResource.class, "block");

        // When
        applyFilter();

        // Then
        verify(this.requestContext, never()).abortWith(any());
        ConcurrencyPermit permit = verifyPermitStored();
        Assert.assertTrue(permit.isHeld());
        Assert.assertEquals(this.engine.getInFlight(ConcurrencyResource.LIMIT_NAME), 1);
        permit.release();
    }

    @Test
    public void givenLimitExceeded_whenFiltering_thenServiceUnavailableWithRetryAfter() throws Exception {
        // Given
        configureEngine();
        configureResource(ConcurrencyResource.class, "block");
        applyFilter();
        ConcurrencyPermit held = verifyPermitStored();

        // When
        applyFilter();

        // Then
        ArgumentCaptor<Response> captor = ArgumentCaptor.forClass(Response.class);
        verify(this.requestContext).abortWith(captor.capture());
        Response response = captor.getValue();
        Assert.assertEquals(response.getStatus(), Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
        Assert.assertEquals(response.getHeaderString(HttpHeaders.RETRY_AFTER), "3");
        Problem problem = (Problem) response.getEntity();
        Assert.assertEquals(problem.getTitle(), "Busy");
        Assert.assertEquals(this.engine.getInFlight(ConcurrencyResource.LIMIT_NAME), 1);
        held.release();
    }

    @Test
    public void givenMethodLevelLimit_whenFiltering_thenMethodLimitApplies() throws Exception {
        // Given
        configureEngine();
        configureResource(ConcurrencyResource.class, "other");

        // When
        applyFilter();

        // Then
        ConcurrencyPermit permit = verifyPermitStored();
        Assert.assertEquals(permit.getLimitName(), ConcurrencyResource.OTHER_LIMIT_NAME);
        Assert.assertEquals(this.engine.getInFlight(ConcurrencyResource.LIMIT_NAME), 0);
        permit.release();
    }

    @Test
    public void givenInvalidOverride_whenFiltering_thenInternalServerError() throws Exception {
        // Given
        Properties properties = new Properties();
        properties.put(ConcurrencyLimitConfig.overrideKey(ConcurrencyResource.LIMIT_NAME,
                                                          ConcurrencyLimitConfig.CONCURRENCY_LIMIT_MAX_SUFFIX), "0");
        Configurator.setSingleSource(new PropertiesSource(properties));
        configureEngine();
        configureResource(ConcurrencyResource.class, "block");

        // When
        applyFilter();

        // Then
        verifyProblemResponse(Response.Status.INTERNAL_SERVER_ERROR);
        verify(this.requestContext, never()).setProperty(any(), any());
    }

    @Test
    public void givenPermitCannotBeStored_whenFiltering_thenPermitReleased() throws Exception {
        // Given
        configureEngine();
        configureResource(ConcurrencyResource.class, "block");
        doThrow(new IllegalStateException("Cannot set property")).when(this.requestContext)
                                                                    .setProperty(any(), any());

        // When
        Assert.assertThrows(IllegalStateException.class, this::applyFilter);

        // Then
        Assert.assertEquals(this.engine.getInFlight(ConcurrencyResource.LIMIT_NAME), 0);
    }
}
