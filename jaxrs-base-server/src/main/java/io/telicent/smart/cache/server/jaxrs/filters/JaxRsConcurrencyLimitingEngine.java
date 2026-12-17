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

import com.github.benmanes.caffeine.cache.Cache;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitSpec;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitingEngine;
import io.telicent.smart.cache.server.jaxrs.annotations.ConcurrencyLimit;
import jakarta.ws.rs.container.ResourceInfo;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A concurrency limiting engine for JAX-RS that discovers limits from {@link ConcurrencyLimit} annotations
 */
public class JaxRsConcurrencyLimitingEngine extends ConcurrencyLimitingEngine<ResourceInfo> {

    private final Cache<String, List<ConcurrencyLimitSpec>> discoveryCache;

    /**
     * Creates a new engine
     *
     * @param discoveryCache Cache of resource to concurrency limit mappings
     */
    public JaxRsConcurrencyLimitingEngine(Cache<String, List<ConcurrencyLimitSpec>> discoveryCache) {
        this.discoveryCache = Objects.requireNonNull(discoveryCache, "Discovery cache cannot be null");
    }

    /**
     * Converts an annotation into a concurrency limit specification
     *
     * @param limit Annotation
     * @return Concurrency limit specification
     */
    static ConcurrencyLimitSpec toSpec(ConcurrencyLimit limit) {
        return ConcurrencyLimitSpec.builder()
                                   .name(limit.name())
                                   .errorTitle(limit.errorTitle())
                                   .errorDetail(limit.errorDetail())
                                   .maxConcurrency(limit.maxConcurrency())
                                   .waitTime(limit.waitTime())
                                   .retryAfterSeconds(limit.retryAfterSeconds())
                                   .build();
    }

    /**
     * Finds the concurrency limit annotation that applies to a resource, if any
     * <p>
     * Annotations are found most specific first, i.e. method, then class, then superclasses, so the first applies.
     * </p>
     *
     * @param resourceInfo Resource information
     * @return Applicable annotation, or {@code null} if none
     */
    static ConcurrencyLimit findLimit(ResourceInfo resourceInfo) {
        List<ConcurrencyLimit> found =
                AnnotationsLocator.findAnnotations(resourceInfo.getResourceMethod(), resourceInfo.getResourceClass(),
                                                   ConcurrencyLimit.class);
        return found.isEmpty() ? null : found.get(0);
    }

    @Override
    protected List<ConcurrencyLimitSpec> discoverConcurrencyLimits(ResourceInfo resourceInfo) {
        return this.discoveryCache.get(AnnotationsLocator.resourceKey(resourceInfo), k -> {
            ConcurrencyLimit limit = findLimit(resourceInfo);
            return limit != null ? List.of(toSpec(limit)) : Collections.emptyList();
        });
    }

    /**
     * Gets the discovered limits for a resource, if cached
     *
     * @param resourceKey Resource key
     * @return Discovered limits, or {@code null} if not cached
     */
    List<ConcurrencyLimitSpec> discovered(String resourceKey) {
        return this.discoveryCache.getIfPresent(resourceKey);
    }

    @Override
    public void close() {
        super.close();
        this.discoveryCache.invalidateAll();
    }
}
