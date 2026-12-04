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
package io.telicent.smart.cache.security.data;

import org.apache.jena.fuseki.servlets.HttpAction;

import io.telicent.smart.cache.security.data.labels.SecurityLabelsParser;
import io.telicent.smart.cache.security.data.plugins.DataSecurityPlugin;
import io.telicent.smart.cache.security.data.labels.SecurityLabels;
import io.telicent.smart.cache.security.data.requests.RequestContext;
import org.apache.jena.sparql.core.DatasetGraph;

import java.util.Optional;

/**
 * Interface for authorizers, an authorizer is used to make data access decisions within the Platform
 * <p>
 * Data access authorizers are created via a
 * {@link DataSecurityPlugin#prepareAuthorizer(RequestContext)} call using the
 * request context which provides information about the user and the request.  An instance is scoped to the lifetime of
 * a single user request so implementors should consider that lifetime in making their implementation decisions, see
 * {@link #canRead(SecurityLabels)} documentation for more discussion on this.
 * </p>
 */
public interface DataAccessAuthorizer extends AutoCloseable {

    /**
     * Constant {@code false} value for use in implementations to make the code clearer to read
     */
    boolean FORBIDDEN = false;

    /**
     * Determines whether read access to data is permitted based on the given security labels
     * <p>
     * Implementations should use the user information that was used to prepare this instance when
     * {@link DataSecurityPlugin#prepareAuthorizer(RequestContext)} was called to
     * make the access decisions.  As the instance is scoped to the lifetime of a single user request implementations
     * may wish to cache the result of access decisions for its lifetime.  This can improve performance as often large
     * swathes of the data may be labelled with the same label.
     * </p>
     * <p>
     * With that in mind implementors should also consider whether their {@link SecurityLabelsParser} implementation
     * caches the parsing of byte sequences into {@link SecurityLabels} instances, at least for frequently seen labels.
     * </p>
     * <p>
     * Implementations should always fail-safe, by this we mean if they detect that the provided labels are somehow
     * malformed, or they cannot make a clear access decision, then that decision <strong>MUST</strong> always default
     * to {@code false} and deny access.
     * </p>
     *
     * @param labels Security Labels
     * @return True if access is permitted, false if read access is forbidden
     */
    boolean canRead(SecurityLabels<?> labels);

    /**
     * Checks whether the dataset graph is secured and therefore managed by this plugin
     *
     * @param dataset the dataset graph to check
     * @return true if the dataset is secured otherwise false
     */
    boolean isSecureDataset(DatasetGraph dataset);

    /**
     * Legacy Fuseki dataset selection hook.
     * @param action Fuseki request
     * @param datasetGraph underlying dataset
     * @return authorised view, or empty to deny access
     * @deprecated Use {@link #decideDatasetForRequest(RequestContext, DatasetGraph)} for new integrations.
     * Retained for compatibility until the next major release.
     */
    @Deprecated(since = "1.12.2", forRemoval = true)
    default Optional<DatasetGraph> decideDataset(HttpAction action,
                                                DatasetGraph datasetGraph) {
        return Optional.empty();
    }

    /**
     * Selects a request-scoped view without coupling the caller to an HTTP server.
     * Implementations that do not support this transport deny access by default.
     * The caller keeps this authorizer open until result serialization completes.
     *
     * @param request verified identity and request metadata
     * @param datasetGraph underlying dataset
     * @return authorised view, or empty when access cannot be established
     * @throws SecurityException when a known identity is denied access by the dataset's security policy
     */
    default Optional<DatasetGraph> decideDatasetForRequest(RequestContext request, DatasetGraph datasetGraph) {
        return Optional.empty();
    }


    /**
     * Closes this authorizer and releases any resources it holds
     * <p>
     * Since authorizer instances are scoped to the lifetime of a single user request, this method is called once
     * the request has been fully processed.
     * </p>
     */
    @Override
    void close();
}
