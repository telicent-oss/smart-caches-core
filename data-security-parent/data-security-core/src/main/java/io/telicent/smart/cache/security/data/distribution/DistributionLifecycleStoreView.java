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

import io.telicent.smart.cache.distribution.lifecycle.DistributionLifecycleState;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;

import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Query view of an application's live store; unavailable or closed stores hide all graphs. */
public final class DistributionLifecycleStoreView implements DistributionLifecycleStateView {
    private final Supplier<DistributionLifecycleStateStore> stores;

    /**
     * Creates a live view which follows store replacement during tracker startup or recovery.
     * @param stores Supplier of the current store, or null before it is available
     */
    public DistributionLifecycleStoreView(Supplier<DistributionLifecycleStateStore> stores) {
        this.stores = Objects.requireNonNull(stores);
    }

    @Override
    public Set<Node> activeGraphNodes() {
        try {
            DistributionLifecycleStateStore store = this.stores.get();
            if (store == null) { return Set.of(); }
            return store.getLifecycleStates().entrySet().stream()
                        .filter(entry -> entry.getValue() == DistributionLifecycleState.Active)
                        .map(entry -> NodeFactory.createURI(entry.getKey())).collect(Collectors.toUnmodifiableSet());
        } catch (IllegalStateException e) {
            return Set.of();
        }
    }

    @Override
    public boolean available() {
        try {
            DistributionLifecycleStateStore store = this.stores.get();
            if (store == null) { return false; }
            store.getLifecycleStates();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }
}
