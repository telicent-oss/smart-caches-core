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
package io.telicent.smart.cache.security.data.labels.edh;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * POJO representing an Enterprise Data Header (EDH) security label as encoded in JSON
 * <p>
 * List valued fields are never {@code null}, a missing/{@code null} list in the JSON is represented as an empty list.
 * Instances are immutable.  Instances are <strong>not</strong> guaranteed to be valid, use
 * {@link EdhLabelsValidator#violations(EdhLabel)} to check that.
 * </p>
 *
 * @param apiVersion         Version of the EDH API the label conforms to e.g. {@code v1alpha}
 * @param specification      EDH specification the label was produced against e.g. {@code UKIC v3.0}
 * @param identifier         Unique identifier of the label
 * @param createDateTime     When the label was created
 * @param originator         Originating organisation
 * @param custodian          Custodian organisation
 * @param policyRef          Reference to the policy that applies to the data
 * @param dataSet            References to the data sets the data belongs to
 * @param authRef            References to the authorities under which the data is held
 * @param dispositionDate    When the data should be dispositioned
 * @param dispositionProcess Process to apply at the disposition date e.g. {@code REVIEW}
 * @param classification     Protective marking of the data
 * @param permittedOrgs      Organisations permitted to access the data
 * @param permittedNats      Nationalities permitted to access the data
 * @param orGroups           Groups of which a user must be a member of at least one
 * @param andGroups          Groups of which a user must be a member of all
 * @param dissemination      Dissemination controls
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({
        "apiVersion", "specification", "identifier", "createDateTime", "originator", "custodian", "policyRef",
        "dataSet", "authRef", "dispositionDate", "dispositionProcess", "classification", "permittedOrgs",
        "permittedNats", "orGroups", "andGroups", "dissemination"
})
public record EdhLabel(
        @JsonProperty("apiVersion") String apiVersion,
        @JsonProperty("specification") String specification,
        @JsonProperty("identifier") String identifier,
        @JsonProperty("createDateTime") OffsetDateTime createDateTime,
        @JsonProperty("originator") String originator,
        @JsonProperty("custodian") String custodian,
        @JsonProperty("policyRef") String policyRef,
        @JsonProperty("dataSet") List<String> dataSet,
        @JsonProperty("authRef") List<String> authRef,
        @JsonProperty("dispositionDate") OffsetDateTime dispositionDate,
        @JsonProperty("dispositionProcess") String dispositionProcess,
        @JsonProperty("classification") String classification,
        @JsonProperty("permittedOrgs") List<String> permittedOrgs,
        @JsonProperty("permittedNats") List<String> permittedNats,
        @JsonProperty("orGroups") List<String> orGroups,
        @JsonProperty("andGroups") List<String> andGroups,
        @JsonProperty("dissemination") List<String> dissemination) {

    /**
     * Intentionally does not include any label content, which is protected.
     *
     * @return Redacted representation
     */
    @Override
    public String toString() {
        return "EdhLabel{content redacted}";
    }

    /**
     * Normalises list fields to unmodifiable, non-null lists
     */
    public EdhLabel {
        dataSet = immutable(dataSet);
        authRef = immutable(authRef);
        permittedOrgs = immutable(permittedOrgs);
        permittedNats = immutable(permittedNats);
        orGroups = immutable(orGroups);
        andGroups = immutable(andGroups);
        dissemination = immutable(dissemination);
    }

    // Deliberately not List.copyOf() as that throws NPE on null elements, we want those retained so validation can
    // reject them with a useful message
    private static List<String> immutable(List<String> values) {
        return values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
    }

}
