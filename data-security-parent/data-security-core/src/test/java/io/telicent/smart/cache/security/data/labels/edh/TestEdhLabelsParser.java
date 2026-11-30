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
import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public class TestEdhLabelsParser {

    static final String VALID = """
            {
                "apiVersion": "v1alpha",
                "specification": "UKIC v3.0",
                "identifier": "guide://0/00000000-0000-0000-0000-000000000000",
                "createDateTime": "2026-02-02T18:37:34.063235+00:00",
                "originator": "Telicent",
                "custodian": "Telicent",
                "policyRef": "urn:example:policyref",
                "dataSet": ["urn:example:dataset"],
                "authRef": ["urn:example:authref"],
                "dispositionDate": "2026-03-02T18:37:34.063235+00:00",
                "dispositionProcess": "REVIEW",
                "classification": "TS",
                "permittedOrgs": ["org1"],
                "permittedNats": ["GBR"],
                "orGroups": ["urn:telicent:groups:starwars"],
                "andGroups": [],
                "dissemination": ["ORIG"]
            }
            """;

    static final String MINIMAL = """
            {"apiVersion":"v1alpha","classification":"O","permittedOrgs":["o"],"permittedNats":["GBR"]}
            """;

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void valid_label_is_parsed_correctly() {
        EdhSecurityLabels labels = new EdhLabelsParser().parseSecurityLabels(bytes(VALID));

        EdhLabel label = labels.decodedLabels();
        Assert.assertEquals(label.apiVersion(), "v1alpha");
        Assert.assertEquals(label.specification(), "UKIC v3.0");
        Assert.assertEquals(label.identifier(), "guide://0/00000000-0000-0000-0000-000000000000");
        Assert.assertEquals(label.createDateTime(), OffsetDateTime.parse("2026-02-02T18:37:34.063235+00:00"));
        Assert.assertEquals(label.originator(), "Telicent");
        Assert.assertEquals(label.custodian(), "Telicent");
        Assert.assertEquals(label.policyRef(), "urn:example:policyref");
        Assert.assertEquals(label.dataSet(), List.of("urn:example:dataset"));
        Assert.assertEquals(label.authRef(), List.of("urn:example:authref"));
        Assert.assertEquals(label.dispositionDate(), OffsetDateTime.parse("2026-03-02T18:37:34.063235+00:00"));
        Assert.assertEquals(label.dispositionProcess(), "REVIEW");
        Assert.assertEquals(label.classification(), "TS");
        Assert.assertEquals(label.permittedOrgs(), List.of("org1"));
        Assert.assertEquals(label.permittedNats(), List.of("GBR"));
        Assert.assertEquals(label.orGroups(), List.of("urn:telicent:groups:starwars"));
        Assert.assertEquals(label.andGroups(), List.of());
        Assert.assertEquals(label.dissemination(), List.of("ORIG"));
    }

    @Test
    public void encoded_bytes_are_preserved_and_copied() {
        byte[] raw = bytes(VALID);
        EdhSecurityLabels labels = new EdhLabelsParser().parseSecurityLabels(raw);
        Assert.assertEquals(labels.encoded(), raw);
        Assert.assertNotSame(labels.encoded(), raw);
    }

    @Test
    public void minimal_label_has_empty_optional_lists() {
        EdhLabel label = new EdhLabelsParser().parseSecurityLabels(bytes(MINIMAL)).decodedLabels();
        Assert.assertNull(label.createDateTime());
        Assert.assertTrue(label.dataSet().isEmpty());
        Assert.assertTrue(label.orGroups().isEmpty());
        Assert.assertTrue(label.dissemination().isEmpty());
    }

    @Test
    public void null_lists_become_empty() {
        EdhLabel label = new EdhLabelsParser().parseSecurityLabels(bytes(
                "{\"apiVersion\":\"v1\",\"classification\":\"O\",\"permittedOrgs\":[\"o\"],"
                + "\"permittedNats\":[\"GBR\"],\"orGroups\":null}")).decodedLabels();
        Assert.assertTrue(label.orGroups().isEmpty());
    }

    @Test
    public void offset_is_preserved() {
        EdhLabel label = new EdhLabelsParser().parseSecurityLabels(bytes(
                VALID.replace("2026-02-02T18:37:34.063235+00:00", "2026-02-02T18:37:34+05:30"))).decodedLabels();
        Assert.assertEquals(label.createDateTime().getOffset().getTotalSeconds(), 5 * 3600 + 1800);
    }

    @Test
    public void round_trips_through_codec() {
        EdhLabel label = EdhLabelCodec.read(bytes(VALID));
        byte[] written = EdhLabelCodec.write(label);
        Assert.assertEquals(EdhLabelCodec.read(written), label);
        String json = new String(written, StandardCharsets.UTF_8);
        Assert.assertTrue(json.startsWith("{\"apiVersion\":\"v1alpha\",\"specification\":\"UKIC v3.0\""));
        Assert.assertTrue(json.contains("\"createDateTime\":\"2026-02-02T18:37:34.063235Z\"")
                          || json.contains("\"createDateTime\":\"2026-02-02T18:37:34.063235+00:00\""), json);
    }

    @Test
    public void write_omits_null_scalars() {
        EdhLabel label = EdhLabelCodec.read(bytes(MINIMAL));
        String json = new String(EdhLabelCodec.write(label), StandardCharsets.UTF_8);
        Assert.assertFalse(json.contains("specification"));
        Assert.assertFalse(json.contains("createDateTime"));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void write_null_label() {
        EdhLabelCodec.write(null);
    }

    @Test
    public void label_lists_are_immutable() {
        EdhLabel label = EdhLabelCodec.read(bytes(VALID));
        Assert.assertThrows(UnsupportedOperationException.class, () -> label.permittedOrgs().add("x"));
    }

    @DataProvider(name = "malformed")
    public Object[][] malformed() {
        String oversized = "{\"apiVersion\":\"" + "a".repeat(EdhLabelCodec.MAX_ENCODED_SIZE) + "\"}";
        return new Object[][] {
                { "empty", "" },
                { "not json", "this is not json" },
                { "truncated", VALID.substring(0, 80) },
                { "json null", "null" },
                { "array root", "[]" },
                { "scalar root", "42" },
                { "string root", "\"TS\"" },
                { "trailing content", MINIMAL + " {}" },
                { "trailing junk", MINIMAL + " junk" },
                { "unknown property", MINIMAL.replace("}", ",\"extra\":\"x\"}") },
                { "duplicate property", MINIMAL.replace("}", ",\"classification\":\"TS\"}") },
                { "number for string", MINIMAL.replace("\"O\"", "1") },
                { "string for list", MINIMAL.replace("[\"o\"]", "\"o\"") },
                { "object for list", MINIMAL.replace("[\"o\"]", "{}") },
                { "bad date", VALID.replace("2026-02-02T18:37:34.063235+00:00", "yesterday") },
                { "date without offset", VALID.replace("2026-02-02T18:37:34.063235+00:00", "2026-02-02T18:37:34") },
                { "numeric date", VALID.replace("\"2026-02-02T18:37:34.063235+00:00\"", "1770057454") },
                { "object date", VALID.replace("\"2026-02-02T18:37:34.063235+00:00\"", "{}") },
                { "missing apiVersion", MINIMAL.replace("\"apiVersion\":\"v1alpha\",", "") },
                { "blank apiVersion", MINIMAL.replace("v1alpha", " ") },
                { "missing classification", MINIMAL.replace("\"classification\":\"O\",", "") },
                { "blank classification", MINIMAL.replace("\"O\"", "\"\"") },
                { "missing permittedOrgs", MINIMAL.replace("\"permittedOrgs\":[\"o\"],", "") },
                { "empty permittedOrgs", MINIMAL.replace("[\"o\"]", "[]") },
                { "missing permittedNats", MINIMAL.replace(",\"permittedNats\":[\"GBR\"]", "") },
                { "empty permittedNats", MINIMAL.replace("[\"GBR\"]", "[]") },
                { "null list element", MINIMAL.replace("[\"o\"]", "[null]") },
                { "blank list element", MINIMAL.replace("[\"o\"]", "[\" \"]") },
                { "blank optional string", MINIMAL.replace("}", ",\"originator\":\" \"}") },
                { "disposition before creation", VALID.replace("2026-03-02", "2025-03-02") },
                { "oversized", oversized },
                { "zero width space classification", MINIMAL.replace("\"O\"", "\"\\u200b\"") },
                { "nbsp classification", MINIMAL.replace("\"O\"", "\"\\u00a0\"") },
                { "trailing space classification", MINIMAL.replace("\"O\"", "\"S \"") },
                { "leading space classification", MINIMAL.replace("\"O\"", "\" S\"") },
                { "trailing nbsp", MINIMAL.replace("\"O\"", "\"S\\u00a0\"") },
                { "embedded zero width", MINIMAL.replace("\"O\"", "\"S\\u200bS\"") },
                { "nul character", MINIMAL.replace("\"O\"", "\"S\\u0000\"") },
                { "control character", MINIMAL.replace("\"O\"", "\"S\\u0007S\"") },
                { "lone high surrogate", MINIMAL.replace("\"O\"", "\"S\\ud800S\"") },
                { "lone low surrogate", MINIMAL.replace("\"O\"", "\"S\\udc00\"") },
                { "high surrogate at end", MINIMAL.replace("\"O\"", "\"S\\ud800\"") },
                { "reversed surrogates", MINIMAL.replace("\"O\"", "\"S\\udc00\\ud800S\"") },
                { "illegal in list", MINIMAL.replace("[\"o\"]", "[\"o\\u200b\"]") },
                { "illegal in optional string", MINIMAL.replace("}", ",\"originator\":\"a\\u2060b\"}") },
                };
    }

    @Test(dataProvider = "malformed")
    public void malformed_label_is_rejected(String name, String json) {
        Assert.assertThrows(name, MalformedLabelsException.class,
                            () -> new EdhLabelsParser().parseSecurityLabels(bytes(json)));
        Assert.assertFalse(new EdhLabelsValidator().validate(bytes(json)), name);
    }

    @DataProvider(name = "badEncodings")
    public Object[][] badEncodings() {
        byte[] bom = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        byte[] json = MINIMAL.trim().getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + json.length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(json, 0, withBom, bom.length, json.length);
        byte[] invalid = json.clone();
        invalid[20] = (byte) 0xFF;
        return new Object[][] {
                { "UTF-8 BOM", withBom },
                { "UTF-16BE", MINIMAL.trim().getBytes(StandardCharsets.UTF_16BE) },
                { "UTF-16LE", MINIMAL.trim().getBytes(StandardCharsets.UTF_16LE) },
                { "UTF-16 with BOM", MINIMAL.trim().getBytes(StandardCharsets.UTF_16) },
                { "UTF-32BE", MINIMAL.trim().getBytes(java.nio.charset.Charset.forName("UTF-32BE")) },
                { "invalid UTF-8", invalid },
                };
    }

    @Test(dataProvider = "badEncodings")
    public void non_utf8_encodings_are_rejected(String name, byte[] raw) {
        Assert.assertThrows(name, MalformedLabelsException.class, () -> new EdhLabelsParser().parseSecurityLabels(raw));
        Assert.assertFalse(new EdhLabelsValidator().validate(raw), name);
    }

    @Test
    public void non_ascii_utf8_is_accepted() {
        EdhLabel label = new EdhLabelsParser().parseSecurityLabels(
                bytes(MINIMAL.replace("\"o\"", "\"Zoë 日本 😀\""))).decodedLabels();
        Assert.assertEquals(label.permittedOrgs(), List.of("Zoë 日本 😀"));
    }

    @Test
    public void encoded_is_defensively_copied() {
        byte[] raw = bytes(MINIMAL);
        EdhSecurityLabels labels = new EdhLabelsParser().parseSecurityLabels(raw);
        labels.encoded()[0] = 'X';
        raw[0] = 'Y';
        Assert.assertEquals(labels.encoded(), bytes(MINIMAL));
        Assert.assertEquals(labels.toDebugString(), MINIMAL);
    }

    @Test
    public void edh_label_to_string_is_redacted() {
        EdhLabel label = EdhLabelCodec.read(bytes(VALID));
        Assert.assertFalse(label.toString().contains("TS"));
        Assert.assertFalse(label.toString().contains("org1"));
        Assert.assertFalse(label.toString().contains("Telicent"));
    }

    @Test(expectedExceptions = MalformedLabelsException.class)
    public void null_bytes_are_rejected() {
        new EdhLabelsParser().parseSecurityLabels(null);
    }

    @Test
    public void null_bytes_are_invalid() {
        Assert.assertFalse(new EdhLabelsValidator().validate(null));
    }

    @Test
    public void error_messages_do_not_leak_content() {
        String secret = "SUPERSECRETVALUE";
        for (String json : new String[] {
                MINIMAL.replace("\"O\"", "{\"" + secret + "\":1}"),
                MINIMAL.replace("}", ",\"originator\":\"" + secret + "\",\"" + secret + "\":1}"),
                MINIMAL.replace("}", ",\"createDateTime\":\"" + secret + "\"}"),
                MINIMAL + secret,
                "{\"apiVersion\":\"" + secret,
                }) {
            MalformedLabelsException e =
                    Assert.expectThrows(MalformedLabelsException.class,
                                        () -> new EdhLabelsParser().parseSecurityLabels(bytes(json)));
            Assert.assertNull(e.getCause());
            Assert.assertFalse(e.getMessage().contains(secret), e.getMessage());
        }
    }

    @Test
    public void unknown_property_name_is_not_echoed() {
        String name = "bad<script>" + "x".repeat(200);
        MalformedLabelsException e = Assert.expectThrows(MalformedLabelsException.class,
                                                         () -> new EdhLabelsParser().parseSecurityLabels(
                                                                 bytes(MINIMAL.replace("}", ",\"" + name + "\":1}"))));
        Assert.assertFalse(e.getMessage().contains("script"), e.getMessage());
        Assert.assertTrue(e.getMessage().contains("'?'"), e.getMessage());
    }

    @Test
    public void nested_path_is_reported() {
        MalformedLabelsException e = Assert.expectThrows(MalformedLabelsException.class,
                                                         () -> new EdhLabelsParser().parseSecurityLabels(
                                                                 bytes(MINIMAL.replace("[\"o\"]", "[{}]"))));
        Assert.assertTrue(e.getMessage().contains("permittedOrgs.[0]"), e.getMessage());
    }

    @Test
    public void validation_failure_message_names_fields_only() {
        MalformedLabelsException e = Assert.expectThrows(MalformedLabelsException.class,
                                                         () -> new EdhLabelsParser().parseSecurityLabels(
                                                                 bytes(MINIMAL.replace("\"O\"", "\"\""))));
        Assert.assertTrue(e.getMessage().contains("classification is required"));
    }

    @Test
    public void maximum_size_label_is_accepted() {
        // Pads with whitespace up to exactly the limit
        String padded = MINIMAL.trim() + " ".repeat(EdhLabelCodec.MAX_ENCODED_SIZE - MINIMAL.trim().length());
        Assert.assertEquals(padded.length(), EdhLabelCodec.MAX_ENCODED_SIZE);
        Assert.assertNotNull(new EdhLabelsParser().parseSecurityLabels(bytes(padded)));
        Assert.assertTrue(new EdhLabelsValidator().validate(bytes(padded)));
    }
}
