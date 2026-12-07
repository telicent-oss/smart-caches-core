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
package io.telicent.smart.cache.security.data.distribution;

import org.apache.jena.graph.Node;

import java.util.Set;

/** Read-side lifecycle state used by query visibility filters and readiness checks. */
public interface DistributionLifecycleStateView {
    /** @return Active distribution graph names, empty when state is unavailable. */
    Set<Node> activeGraphNodes();

    /** @return Whether the lifecycle state can safely be used. */
    boolean available();
}
