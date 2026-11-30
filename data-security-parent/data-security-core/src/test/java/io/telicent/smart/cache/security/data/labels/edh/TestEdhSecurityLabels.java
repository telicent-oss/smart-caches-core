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

public class TestEdhSecurityLabels {

    private static EdhSecurityLabels labels(String json) {
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        return new EdhSecurityLabels(raw, EdhLabelCodec.read(raw));
    }

    @Test
    public void accessors() {
        EdhSecurityLabels labels = labels(TestEdhLabelsParser.VALID);
        Assert.assertEquals(labels.decodedLabels().classification(), "TS");
        Assert.assertEquals(labels.toDebugString(), TestEdhLabelsParser.VALID);
    }

    @Test
    public void equality_is_based_on_label() {
        EdhSecurityLabels a = labels(TestEdhLabelsParser.VALID);
        EdhSecurityLabels b = labels(TestEdhLabelsParser.VALID.replace("    ", "  "));
        Assert.assertEquals(a, a);
        Assert.assertEquals(a, b);
        Assert.assertEquals(a.hashCode(), b.hashCode());
        Assert.assertNotEquals(a, labels(TestEdhLabelsParser.MINIMAL));
        Assert.assertNotEquals(a, "x");
    }

    @Test
    public void to_string_does_not_include_content() {
        String s = labels(TestEdhLabelsParser.VALID).toString();
        Assert.assertFalse(s.contains("Telicent"));
        Assert.assertTrue(s.startsWith("EdhSecurityLabels"));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void null_encoded() {
        new EdhSecurityLabels(null, EdhLabelCodec.read(TestEdhLabelsParser.MINIMAL.getBytes(StandardCharsets.UTF_8)));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void null_label() {
        new EdhSecurityLabels(new byte[0], null);
    }
}
