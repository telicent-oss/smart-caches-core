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
import org.apache.jena.graph.NodeFactory;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TestDistributionLifecycleStoreView {
    @Test
    public void followsLiveStateAndFailsClosedWhenStoreIsUnavailable() {
        var current = new AtomicReference<DistributionLifecycleStateStore>();
        var view = new DistributionLifecycleStoreView(current::get);
        Assert.assertFalse(view.available());
        Assert.assertTrue(view.activeGraphNodes().isEmpty());
        var store = mock(DistributionLifecycleStateStore.class);
        current.set(store);
        when(store.getLifecycleStates()).thenReturn(Map.of("urn:active", DistributionLifecycleState.Active,
                                                         "urn:deleted", DistributionLifecycleState.Deleted));
        Assert.assertTrue(view.available());
        Assert.assertEquals(view.activeGraphNodes(), java.util.Set.of(NodeFactory.createURI("urn:active")));
        when(store.getLifecycleStates()).thenReturn(Map.of("urn:active", DistributionLifecycleState.Withdrawn));
        Assert.assertTrue(view.activeGraphNodes().isEmpty());
        when(store.getLifecycleStates()).thenThrow(new IllegalStateException("closed"));
        Assert.assertFalse(view.available());
        Assert.assertTrue(view.activeGraphNodes().isEmpty());
    }
}
