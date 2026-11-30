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

import io.telicent.smart.cache.security.data.AbstractSecurityPrimitive;
import io.telicent.smart.cache.security.data.labels.SecurityLabels;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Security labels in the Enterprise Data Header (EDH) JSON format
 */
public final class EdhSecurityLabels extends AbstractSecurityPrimitive implements SecurityLabels<EdhLabel> {

    private final EdhLabel label;

    /**
     * Creates new EDH security labels
     * <p>
     * Deliberately not public, the encoded bytes <strong>MUST</strong> be the ones the label was parsed from so only
     * {@link EdhLabelsParser} creates instances.  The bytes are copied.
     * </p>
     *
     * @param encoded Raw JSON bytes the label was parsed from
     * @param label   Parsed label
     */
    EdhSecurityLabels(byte[] encoded, EdhLabel label) {
        super(Objects.requireNonNull(encoded, "encoded cannot be null").clone());
        this.label = Objects.requireNonNull(label, "label cannot be null");
    }

    @Override
    public byte[] encoded() {
        return super.encoded().clone();
    }

    @Override
    public EdhLabel decodedLabels() {
        return this.label;
    }

    @Override
    public String toDebugString() {
        // Intentionally the encoded JSON, which is the most faithful rendition for debugging.  Callers must take care
        // not to log this in contexts where label content is protected, see SECURITY.md
        return new String(super.encoded(), StandardCharsets.UTF_8);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        return obj instanceof EdhSecurityLabels other && this.label.equals(other.label);
    }

    @Override
    public int hashCode() {
        return this.label.hashCode();
    }
}
