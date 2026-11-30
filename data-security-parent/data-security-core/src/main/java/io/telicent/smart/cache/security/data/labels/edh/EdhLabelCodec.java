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

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonToken;
import io.telicent.smart.cache.security.data.labels.MalformedLabelsException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Set;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Reads and writes {@link EdhLabel} instances as EDH JSON
 * <p>
 * Reading is deliberately strict, i.e. it fails closed.  Unknown properties, duplicate properties, scalar coercion
 * (e.g. a number where a string is expected), non-string or unparseable dates, and trailing content are all rejected.
 * Error messages never include any content from the input, only the JSON path of the offending field.
 * </p>
 */
public final class EdhLabelCodec {

    /**
     * Maximum size in bytes of an encoded EDH label that we are willing to parse
     */
    public static final int MAX_ENCODED_SIZE = 64 * 1024;

    private static final Set<String> KNOWN_FIELDS = Arrays.stream(EdhLabel.class.getRecordComponents())
                                                           .map(RecordComponent::getName)
                                                           .collect(Collectors.toUnmodifiableSet());

    private static final ObjectMapper MAPPER = createMapper();

    private EdhLabelCodec() {
    }

    private static ObjectMapper createMapper() {
        SimpleModule module = new SimpleModule("edh-dates");
        module.addDeserializer(OffsetDateTime.class, new StrictDateTimeDeserializer());
        module.addSerializer(OffsetDateTime.class, new DateTimeSerializer());
        ObjectMapper mapper = JsonMapper.builder()
                         .addModule(module)
                         .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                         .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
                         .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                         .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                         .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                         .disable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
                         .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                         .disable(MapperFeature.DEFAULT_VIEW_INCLUSION)
                         .disable(SerializationFeature.INDENT_OUTPUT)
                         .build();
        // Never coerce numbers/booleans into strings, e.g. a classification of 1 is malformed not "1"
        for (CoercionInputShape shape : new CoercionInputShape[] { CoercionInputShape.Integer,
                                                                   CoercionInputShape.Float,
                                                                   CoercionInputShape.Boolean }) {
            mapper.coercionConfigFor(LogicalType.Textual).setCoercion(shape, CoercionAction.Fail);
        }
        return mapper;
    }

    /**
     * Reads an EDH label from JSON, without validating its content, see
     * {@link EdhLabelsValidator#violations(EdhLabel)}
     *
     * @param json Raw JSON bytes
     * @return Label
     * @throws MalformedLabelsException Thrown if the bytes are not a well-formed EDH JSON label
     */
    public static EdhLabel read(byte[] json) {
        if (json == null || json.length == 0) {
            throw new MalformedLabelsException("EDH label is empty");
        }
        if (json.length > MAX_ENCODED_SIZE) {
            throw new MalformedLabelsException("EDH label exceeds maximum permitted size");
        }
        // Jackson would auto-detect UTF-16/32 and skip a BOM, but we retain the original bytes as the encoded form and
        // consumers treat those as UTF-8, so only accept strict, BOM-less UTF-8 to avoid parser differentials
        String text = decodeUtf8(json);
        try {
            EdhLabel label = MAPPER.readValue(text, EdhLabel.class);
            if (label == null) {
                throw new MalformedLabelsException("EDH label is not a JSON object");
            }
            return label;
        } catch (JsonMappingException e) {
            // The cause is intentionally not chained as Jackson messages can echo input content
            throw new MalformedLabelsException("EDH label is invalid at " + describePath(e));
        } catch (IOException e) {
            // Includes JsonParseException for syntactically invalid JSON
            throw new MalformedLabelsException("EDH label is not well-formed JSON");
        }
    }

    private static String decodeUtf8(byte[] json) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                                                .onMalformedInput(CodingErrorAction.REPORT)
                                                .onUnmappableCharacter(CodingErrorAction.REPORT)
                                                .decode(ByteBuffer.wrap(json))
                                                .toString();
            if (text.charAt(0) == '\uFEFF') {
                throw new MalformedLabelsException("EDH label must not start with a byte order mark");
            }
            return text;
        } catch (CharacterCodingException e) {
            throw new MalformedLabelsException("EDH label is not valid UTF-8");
        }
    }

    /**
     * Writes an EDH label as JSON
     *
     * @param label Label
     * @return JSON bytes
     * @throws IllegalArgumentException Thrown if the label cannot be serialised
     */
    public static byte[] write(EdhLabel label) {
        Objects.requireNonNull(label, "label cannot be null");
        try {
            return MAPPER.writeValueAsBytes(label);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Failed to serialise EDH label", e);
        }
    }

    private static String describePath(JsonMappingException e) {
        String path = e.getPath()
                       .stream()
                       .map(r -> r.getFieldName() != null ? sanitise(r.getFieldName()) : "[" + r.getIndex() + "]")
                       .collect(Collectors.joining("."));
        return path.isEmpty() ? "root" : "'" + path + "'";
    }

    // Only names of known EDH fields are ever echoed, anything else (e.g. unknown properties) is attacker controlled
    private static String sanitise(String name) {
        return KNOWN_FIELDS.contains(name) ? name : "?";
    }

    private static final class StrictDateTimeDeserializer extends JsonDeserializer<OffsetDateTime> {
        @Override
        public OffsetDateTime deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            if (p.currentToken() != JsonToken.VALUE_STRING) {
                return (OffsetDateTime) ctxt.handleUnexpectedToken(OffsetDateTime.class, p);
            }
            try {
                return OffsetDateTime.parse(p.getText(), DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            } catch (DateTimeParseException e) {
                throw JsonMappingException.from(p, "Invalid date time");
            }
        }
    }

    private static final class DateTimeSerializer extends JsonSerializer<OffsetDateTime> {
        @Override
        public void serialize(OffsetDateTime value, JsonGenerator gen, SerializerProvider serializers) throws
                IOException {
            gen.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value));
        }
    }
}
