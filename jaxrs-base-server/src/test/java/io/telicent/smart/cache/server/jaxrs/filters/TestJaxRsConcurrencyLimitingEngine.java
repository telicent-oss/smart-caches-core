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
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitSpec;
import io.telicent.smart.cache.server.jaxrs.annotations.ConcurrencyLimit;
import io.telicent.smart.cache.server.jaxrs.resources.ConcurrencyResource;
import jakarta.ws.rs.container.ResourceInfo;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TestJaxRsConcurrencyLimitingEngine {

    @ConcurrencyLimit(name = "parent", maxConcurrency = 2)
    public static class ParentResource {
        public void inherited() {
            // Test method
        }
    }

    public static class ChildResource extends ParentResource {
    }

    private static ResourceInfo resource(Class<?> resourceClass, String method) throws NoSuchMethodException {
        ResourceInfo info = mock(ResourceInfo.class);
        when(info.getResourceClass()).thenAnswer(invocation -> resourceClass);
        when(info.getResourceMethod()).thenReturn(resourceClass.getMethod(method));
        return info;
    }

    private static JaxRsConcurrencyLimitingEngine engine() {
        return new JaxRsConcurrencyLimitingEngine(Caffeine.newBuilder().build());
    }

    @Test
    public void givenClassLevelLimit_whenDiscovering_thenClassLimitFound() throws Exception {
        // Given
        try (JaxRsConcurrencyLimitingEngine engine = engine()) {
            // When
            List<ConcurrencyLimitSpec> limits =
                    engine.discoverConcurrencyLimits(resource(ConcurrencyResource.class, "block"));

            // Then
            Assert.assertEquals(limits.size(), 1);
            ConcurrencyLimitSpec spec = limits.get(0);
            Assert.assertEquals(spec.getName(), ConcurrencyResource.LIMIT_NAME);
            Assert.assertEquals(spec.getMaxConcurrency(), 1);
            Assert.assertEquals(spec.getRetryAfterSeconds(), 3);
            Assert.assertEquals(spec.getErrorTitle(), "Busy");
        }
    }

    @Test
    public void givenMethodAndClassLevelLimits_whenDiscovering_thenOnlyMethodLimitFound() throws Exception {
        // Given
        try (JaxRsConcurrencyLimitingEngine engine = engine()) {
            // When
            List<ConcurrencyLimitSpec> limits =
                    engine.discoverConcurrencyLimits(resource(ConcurrencyResource.class, "other"));

            // Then
            Assert.assertEquals(limits.size(), 1);
            Assert.assertEquals(limits.get(0).getName(), ConcurrencyResource.OTHER_LIMIT_NAME);
        }
    }

    @Test
    public void givenSuperclassLimit_whenDiscovering_thenInheritedLimitFound() throws Exception {
        // Given
        try (JaxRsConcurrencyLimitingEngine engine = engine()) {
            // When
            List<ConcurrencyLimitSpec> limits =
                    engine.discoverConcurrencyLimits(resource(ChildResource.class, "inherited"));

            // Then
            Assert.assertEquals(limits.size(), 1);
            Assert.assertEquals(limits.get(0).getName(), "parent");
        }
    }

    @Test
    public void givenNoLimit_whenDiscovering_thenEmpty() throws Exception {
        // Given
        try (JaxRsConcurrencyLimitingEngine engine = engine()) {
            // When and Then
            Assert.assertTrue(engine.discoverConcurrencyLimits(resource(Object.class, "toString")).isEmpty());
        }
    }

    @Test
    public void givenDiscoveredLimits_whenClosed_thenCacheCleared() throws Exception {
        // Given
        ResourceInfo info = resource(ConcurrencyResource.class, "block");
        String key = AnnotationsLocator.resourceKey(info);
        JaxRsConcurrencyLimitingEngine engine = engine();
        engine.discoverConcurrencyLimits(info);
        Assert.assertNotNull(engine.discovered(key));

        // When
        engine.close();

        // Then
        Assert.assertNull(engine.discovered(key));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullCache_whenCreatingEngine_thenError() {
        // Given, When and Then
        new JaxRsConcurrencyLimitingEngine(null);
    }
}
