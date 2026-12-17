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
package io.telicent.smart.cache.server.jaxrs.init;

import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.configuration.sources.PropertiesSource;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitConfig;
import io.telicent.smart.cache.server.jaxrs.filters.JaxRsConcurrencyLimitingEngine;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import org.mockito.ArgumentCaptor;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.Properties;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class TestConcurrencyLimitInit {

    private ServletContext servletContext;
    private ServletContextEvent event;

    @BeforeMethod
    public void setup() {
        Configurator.reset();
        this.servletContext = mock(ServletContext.class);
        this.event = mock(ServletContextEvent.class);
        when(this.event.getServletContext()).thenReturn(this.servletContext);
    }

    @AfterMethod
    public void teardown() {
        Configurator.reset();
    }

    @Test
    public void givenInit_whenInspecting_thenNameAndPriority() {
        // Given
        ConcurrencyLimitInit init = new ConcurrencyLimitInit();

        // When and Then
        Assert.assertEquals(init.getName(), "Concurrency Limiting");
        Assert.assertEquals(init.priority(), 0);
    }

    @Test
    public void givenDefaultConfig_whenInitialised_thenEngineConfigured() {
        // Given
        ConcurrencyLimitInit init = new ConcurrencyLimitInit();

        // When
        init.contextInitialized(this.event);

        // Then
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(this.servletContext).setAttribute(eq(ConcurrencyLimitInit.ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE),
                                                 captor.capture());
        Assert.assertTrue(captor.getValue() instanceof JaxRsConcurrencyLimitingEngine);
    }

    @Test
    public void givenDisabled_whenInitialised_thenNoEngine() {
        // Given
        Properties properties = new Properties();
        properties.put(ConcurrencyLimitConfig.DISABLE_CONCURRENCY_LIMITS, "true");
        Configurator.setSingleSource(new PropertiesSource(properties));
        ConcurrencyLimitInit init = new ConcurrencyLimitInit();

        // When
        init.contextInitialized(this.event);

        // Then
        verify(this.servletContext, never()).setAttribute(any(), any());
    }

    @Test
    public void givenEngine_whenDestroyed_thenEngineClosed() {
        // Given
        JaxRsConcurrencyLimitingEngine engine = mock(JaxRsConcurrencyLimitingEngine.class);
        when(this.servletContext.getAttribute(ConcurrencyLimitInit.ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE)).thenReturn(
                engine);

        // When
        new ConcurrencyLimitInit().contextDestroyed(this.event);

        // Then
        verify(engine).close();
    }

    @Test
    public void givenNoEngine_whenDestroyed_thenNothingHappens() {
        // Given, When and Then
        new ConcurrencyLimitInit().contextDestroyed(this.event);
    }
}
