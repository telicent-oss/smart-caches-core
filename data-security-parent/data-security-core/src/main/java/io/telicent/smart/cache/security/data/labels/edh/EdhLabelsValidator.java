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

import io.telicent.smart.cache.security.data.labels.MalformedLabelsException;
import io.telicent.smart.cache.security.data.labels.SecurityLabelsValidator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Validates Enterprise Data Header (EDH) labels
 * <p>
 * Validation fails closed, anything that cannot be parsed or does not satisfy the rules is invalid.  Mandatory fields
 * are those used in access control decisions i.e. {@code apiVersion}, {@code classification}, {@code permittedOrgs}
 * and {@code permittedNats}.  All other fields are optional but must be well-formed if present.
 * </p>
 */
public final class EdhLabelsValidator implements SecurityLabelsValidator {

    @Override
    public boolean validate(byte[] rawLabels) {
        try {
            return violations(EdhLabelCodec.read(rawLabels)).isEmpty();
        } catch (MalformedLabelsException e) {
            return false;
        }
    }

    /**
     * Finds the rule violations in a label
     * <p>
     * Violation messages only ever refer to field names, never to field values.
     * </p>
     *
     * @param label Label
     * @return List of violations, empty if the label is valid
     */
    public List<String> violations(EdhLabel label) {
        Objects.requireNonNull(label, "label cannot be null");
        List<String> violations = new ArrayList<>();

        requireText("apiVersion", label.apiVersion(), violations);
        requireText("classification", label.classification(), violations);
        requireNonEmpty("permittedOrgs", label.permittedOrgs(), violations);
        requireNonEmpty("permittedNats", label.permittedNats(), violations);

        optionalText("specification", label.specification(), violations);
        optionalText("identifier", label.identifier(), violations);
        optionalText("originator", label.originator(), violations);
        optionalText("custodian", label.custodian(), violations);
        optionalText("policyRef", label.policyRef(), violations);
        optionalText("dispositionProcess", label.dispositionProcess(), violations);

        checkElements("dataSet", label.dataSet(), violations);
        checkElements("authRef", label.authRef(), violations);
        checkElements("permittedOrgs", label.permittedOrgs(), violations);
        checkElements("permittedNats", label.permittedNats(), violations);
        checkElements("orGroups", label.orGroups(), violations);
        checkElements("andGroups", label.andGroups(), violations);
        checkElements("dissemination", label.dissemination(), violations);

        if (label.createDateTime() != null && label.dispositionDate() != null && label.dispositionDate()
                                                                                       .isBefore(
                                                                                               label.createDateTime())) {
            violations.add("dispositionDate is before createDateTime");
        }
        return violations;
    }

    private static void requireText(String field, String value, List<String> violations) {
        if (value == null || isBlank(value)) {
            violations.add(field + " is required");
        } else if (hasIllegalContent(value)) {
            violations.add(field + " contains illegal characters");
        }
    }

    private static void optionalText(String field, String value, List<String> violations) {
        if (value == null) {
            return;
        }
        if (isBlank(value)) {
            violations.add(field + " is blank");
        } else if (hasIllegalContent(value)) {
            violations.add(field + " contains illegal characters");
        }
    }

    private static void requireNonEmpty(String field, List<String> values, List<String> violations) {
        if (values.isEmpty()) {
            violations.add(field + " is required");
        }
    }

    private static void checkElements(String field, List<String> values, List<String> violations) {
        if (values.stream().anyMatch(v -> v == null || isBlank(v) || hasIllegalContent(v))) {
            violations.add(field + " contains a null, blank or illegal value");
        }
    }

    private static boolean isInvisibleOrSpace(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.getType(cp) == Character.FORMAT;
    }

    // Blank also covers values consisting solely of space separators (e.g. NBSP) and invisible format characters
    // (e.g. zero width space) which String.isBlank() does not
    private static boolean isBlank(String value) {
        return value.codePoints().allMatch(EdhLabelsValidator::isInvisibleOrSpace);
    }

    /**
     * Fails closed on values that could be visually or semantically confused with another value, or confuse
     * consumers' comparisons: control characters, format characters (e.g. zero width), unpaired surrogates, and
     * leading/trailing whitespace of any kind
     */
    private static boolean hasIllegalContent(String value) {
        int[] cps = value.codePoints().toArray();
        if (isInvisibleOrSpace(cps[0]) || isInvisibleOrSpace(cps[cps.length - 1])) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < value.length() && Character.isLowSurrogate(
                    value.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                return true;
            }
        }
        return Arrays.stream(cps).anyMatch(cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT);
    }
}
