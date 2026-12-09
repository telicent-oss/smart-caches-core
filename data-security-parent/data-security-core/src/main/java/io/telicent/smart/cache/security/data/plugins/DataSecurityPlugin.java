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
package io.telicent.smart.cache.security.data.plugins;

import org.apache.jena.fuseki.main.sys.FusekiModule;
import org.apache.jena.fuseki.server.Operation;
import java.util.Set;

import io.telicent.smart.cache.security.data.DataAccessAuthorizer;
import io.telicent.smart.cache.security.data.distribution.DistributionLifecycleFilters;
import io.telicent.smart.cache.security.data.labels.*;
import io.telicent.smart.cache.security.data.plugins.failsafe.FailSafeAuthorizer;
import io.telicent.smart.cache.security.data.requests.RequestContext;
import org.apache.jena.graph.Node;
import org.apache.jena.riot.lang.LabelToNode;
import org.apache.jena.riot.system.SyntaxLabels;
import org.apache.jena.sparql.core.DatasetGraph;

import java.util.Optional;

/**
 * Interface for data security plugins, primarily this provides access to the various interfaces since a plugin may wish
 * to compose itself from multiple components and/or reuse some standard components
 */
public interface DataSecurityPlugin {

    /**
     * Indicates whether security labels may safely be encoded to and from {@code String} for storage purposes
     * <p>
     * Implementations <strong>MUST</strong> only return {@code true} if they can guarantee that taking a security label
     * byte sequence and converting it to and from a {@link String} using
     * {@link java.nio.charset.StandardCharsets#UTF_8} will result in the same label byte sequence.  If they cannot
     * guarantee this, e.g. their label byte sequences represent some binary type that cannot be safely encoded as a
     * string, then they <strong>MUST</strong> return {@code false} instead.
     * </p>
     *
     * @return True if labels are UTF-8 string safe, false otherwise
     */
    default boolean areLabelsStringSafe() {
        return false;
    }

    /**
     * Gets the labels parser
     *
     * @return Labels parser
     */
    SecurityLabelsParser labelsParser();

    /**
     * Gets the labels validator
     *
     * @return Labels validator
     */
    SecurityLabelsValidator labelsValidator();

    /**
     * Prepares a labels applicator
     *
     * @param defaultLabel The default label to apply if no more specific label applies
     * @param datasetGraph The fine-grained security-labelled dataset graph
     * @return Labels applicator
     * @throws MalformedLabelsException Thrown if the provided default label is invalid or not supported by this plugin
     */
    SecurityLabelsApplicator prepareLabelsApplicator(byte[] defaultLabel, DatasetGraph datasetGraph);

    /**
     * Prepares an authorizer based on the given request context
     * <p>
     * The returned instance is scoped to the lifetime of a single user request so implementors should take that into
     * account when implementing their authorizer, see {@link DataAccessAuthorizer#canRead(SecurityLabels)} Javadoc for
     * more details.
     * </p>
     * <p>
     * In the event that a {@code null} context is provided, or there's insufficient user information to make
     * authorization decisions then a plugin <strong>MUST</strong> return an authorizer that rejects all authorization
     * requests e.g. {@link FailSafeAuthorizer#INSTANCE}.
     * </p>
     *
     * @param context Request context
     * @return Authorizer
     */
    DataAccessAuthorizer prepareAuthorizer(RequestContext context);

    /**
     * @return legacy Fuseki labels module
     * @deprecated Only used by Fuseki integrations; retained until the next major release.
     */
    @Deprecated(since = "1.12.2", forRemoval = true)
    default Optional<FusekiModule> prepareLabelsModule() {
        return Optional.empty();
    }

    /**
     * @return legacy Fuseki read operations
     * @deprecated Only used by Fuseki integrations; retained until the next major release.
     */
    @Deprecated(since = "1.12.2", forRemoval = true)
    default Set<Operation> getReadOperations() {
        return Set.of();
    }

    /**
     * @return legacy Fuseki read-write operations
     * @deprecated Only used by Fuseki integrations; retained until the next major release.
     */
    @Deprecated(since = "1.12.2", forRemoval = true)
    default Set<Operation> getReadWriteOperations() {
        return Set.of();
    }

    /**
     * Creates a graph authorizer whose dataset selection uses request identity and dataset-specific attributes.
     * Implementations may override this when graph and document attribute sources differ.
     *
     * @param context verified request context
     * @return request-scoped authorizer
     */
    default DataAccessAuthorizer prepareGraphAuthorizer(RequestContext context) {
        return prepareAuthorizer(context);
    }

    /**
     * Prepares a {@link DatasetGraphLabelled} view of the given dataset that allows security labels to be applied to
     * data without any dependency on this plugin's underlying security implementation
     *
     * @param datasetGraph the dataset graph to adapt
     * @return an {@link Optional} containing the labelled dataset if this plugin can label the given dataset, or empty
     * if not applicable
     */
    default Optional<DatasetGraphLabelled> prepareLabelledDataset(DatasetGraph datasetGraph) {
        return Optional.empty();
    }

    /**
     * Gets the name of the graph that this plugin uses in data payloads, or in a dataset, to carry fine-grained security
     * labels as metadata rather than as data
     *
     * @return Labels graph name, or empty if this plugin does not use a labels graph
     */
    default Optional<Node> labelsGraphName() {
        return Optional.empty();
    }

    /**
     * Prepares the label-to-node mapping strategy used during RDF parsing to associate blank node labels with graph
     * nodes
     *
     * @return Label-to-node mapping
     */
    default LabelToNode prepareLabelToNode() {
        return SyntaxLabels.createLabelToNode();
    }

    /**
     * Prepares distribution lifecycle filters for managing dataset lifecycle events during data distribution
     *
     * @return Distribution lifecycle filters
     */
    default Optional<DistributionLifecycleFilters> prepareDistributionLifecycleFilters() {
        return Optional.empty();
    }

    /**
     * Closes the plugin releasing any resources it may be holding
     */
    void close();
}
