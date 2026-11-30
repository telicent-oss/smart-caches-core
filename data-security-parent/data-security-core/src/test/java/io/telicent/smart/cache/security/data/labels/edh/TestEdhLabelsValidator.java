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

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

public class TestEdhLabelsValidator {

    private final EdhLabelsValidator validator = new EdhLabelsValidator();

    private static EdhLabel valid() {
        return EdhLabelCodec.read(TestEdhLabelsParser.VALID.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void valid_label() {
        Assert.assertTrue(validator.validate(TestEdhLabelsParser.VALID.getBytes(StandardCharsets.UTF_8)));
        Assert.assertTrue(validator.violations(valid()).isEmpty());
    }

    @Test
    public void all_missing_required_fields_reported() {
        EdhLabel label = new EdhLabel(null, null, null, null, null, null, null, null, null, null, null, null, null,
                                      null, null, null, null);
        List<String> violations = validator.violations(label);
        Assert.assertEquals(violations, List.of("apiVersion is required", "classification is required",
                                                "permittedOrgs is required", "permittedNats is required"));
    }

    @Test
    public void blank_optional_strings_reported() {
        EdhLabel v = valid();
        EdhLabel label = new EdhLabel(v.apiVersion(), " ", " ", null, " ", " ", " ", v.dataSet(), v.authRef(), null,
                                      " ", v.classification(), v.permittedOrgs(), v.permittedNats(), v.orGroups(),
                                      v.andGroups(), v.dissemination());
        Assert.assertEquals(validator.violations(label).size(), 6);
    }

    @Test
    public void bad_list_elements_reported_per_field() {
        EdhLabel v = valid();
        List<String> bad = java.util.Arrays.asList("x", null);
        EdhLabel label = new EdhLabel(v.apiVersion(), null, null, null, null, null, null, bad, bad, null, null,
                                      v.classification(), bad, bad, bad, bad, bad);
        Assert.assertEquals(validator.violations(label).size(), 7);
    }

    @Test
    public void disposition_before_creation_reported() {
        EdhLabel v = valid();
        EdhLabel label = new EdhLabel(v.apiVersion(), null, null, v.dispositionDate(), null, null, null, null, null,
                                      v.createDateTime(), null, v.classification(), v.permittedOrgs(),
                                      v.permittedNats(), null, null, null);
        Assert.assertEquals(validator.violations(label), List.of("dispositionDate is before createDateTime"));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void null_label() {
        validator.violations(null);
    }
}
