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
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Set;

public class TestDistributionLifecycleFilters {

    @Test
    public void givenPluginWithoutLiveViewSupport_whenInstallingFromStateView_thenUnsupported() {
        // Given
        DistributionLifecycleFilters filters = (dataset, applicationId, stateFile) -> false;
        DatasetGraph dataset = DatasetGraphFactory.create();
        DistributionLifecycleStateView view = new DistributionLifecycleStateView() {
            @Override
            public Set<Node> activeGraphNodes() {
                return Set.of();
            }

            @Override
            public boolean available() {
                return true;
            }
        };

        // When / Then
        Assert.assertThrows(UnsupportedOperationException.class, () -> filters.installIfConfigured(dataset, view));
    }
}
