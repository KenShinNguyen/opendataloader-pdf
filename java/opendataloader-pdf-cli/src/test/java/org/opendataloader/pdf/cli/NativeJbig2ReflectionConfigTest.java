/*
 * Copyright 2025-2026 Hancom Inc.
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
package org.opendataloader.pdf.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JBIG2 decoder builds each segment with {@code getDeclaredConstructor().newInstance()}.
 * In a native executable that only works for classes listed in reflect-config.json; a class
 * missing there makes every JBIG2 image that uses it fail to decode ("Can't instantiate
 * segment class TextRegion"). This keeps the list in step with the library's own table.
 */
class NativeJbig2ReflectionConfigTest {

    private static final String REFLECT_CONFIG =
        "/META-INF/native-image/org.opendataloader/opendataloader-pdf-cli/reflect-config.json";

    @Test
    void everySegmentClassTheDecoderCanCreateIsRegistered() throws Exception {
        Class<?> header = Class.forName("org.apache.pdfbox.jbig2.SegmentHeader");
        Field field = header.getDeclaredField("SEGMENT_TYPE_MAP");
        field.setAccessible(true);
        Map<?, ?> table = (Map<?, ?>) field.get(null);
        assertTrue(table.size() > 0, "the library's segment table is empty");

        Set<String> needed = new TreeSet<>();
        for (Object type : table.values()) {
            needed.add(((Class<?>) type).getName());
        }

        Set<String> registered = new TreeSet<>();
        try (InputStream in = getClass().getResourceAsStream(REFLECT_CONFIG)) {
            assertNotNull(in, "missing " + REFLECT_CONFIG);
            for (JsonNode entry : new ObjectMapper().readTree(in)) {
                JsonNode methods = entry.get("methods");
                if (methods == null) {
                    continue;
                }
                for (JsonNode method : methods) {
                    if ("<init>".equals(method.path("name").asText())
                        && method.path("parameterTypes").size() == 0) {
                        registered.add(entry.get("name").asText());
                    }
                }
            }
        }

        needed.removeAll(registered);
        assertEquals(new TreeSet<String>(), needed,
            "JBIG2 segment classes without a no-arg constructor in reflect-config.json");
    }
}
