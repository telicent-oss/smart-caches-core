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

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitConfig;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitSpec;
import io.telicent.smart.cache.server.jaxrs.filters.JaxRsConcurrencyLimitingEngine;
import jakarta.servlet.ServletContextEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Initialises the concurrency limiting engine used by the {@code ConcurrencyLimitFilter}
 */
public class ConcurrencyLimitInit implements ServerConfigInit {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConcurrencyLimitInit.class);

    /**
     * Servlet context attribute used to store the concurrency limiting engine
     */
    public static final String ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE = "concurrency-limit-engine";
    /**
     * Configuration key for the size of the resource to concurrency limit discovery cache
     */
    public static final String CONCURRENCY_LIMIT_DISCOVERY_CACHE_SIZE = "CONCURRENCY_LIMIT_DISCOVERY_CACHE_SIZE";
    /**
     * Default discovery cache size
     */
    public static final long DEFAULT_DISCOVERY_CACHE_SIZE = 100;

    @Override
    public String getName() {
        return "Concurrency Limiting";
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        JaxRsConcurrencyLimitingEngine engine = (JaxRsConcurrencyLimitingEngine) sce.getServletContext()
                                                                                    .getAttribute(
                                                                                            ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE);
        if (engine != null) {
            engine.close();
        }
    }

    @Override
    public void contextInitialized(ServletContextEvent sce) {
        boolean disabled =
                Configurator.get(ConcurrencyLimitConfig.DISABLE_CONCURRENCY_LIMITS, Boolean::parseBoolean, false);
        if (disabled) {
            LOGGER.warn("Concurrency Limiting explicitly disabled via configuration");
            return;
        }

        Long discoveryCacheSize = Configurator.get(CONCURRENCY_LIMIT_DISCOVERY_CACHE_SIZE, Long::parseLong,
                                                   DEFAULT_DISCOVERY_CACHE_SIZE);
        Cache<String, List<ConcurrencyLimitSpec>> discoveryCache =
                Caffeine.newBuilder().maximumSize(discoveryCacheSize).build();
        sce.getServletContext()
           .setAttribute(ATTRIBUTE_CONCURRENCY_LIMIT_ENGINE, new JaxRsConcurrencyLimitingEngine(discoveryCache));
        LOGGER.info("Concurrency Limiting enabled with discovery cache size {}", discoveryCacheSize);
    }
}
