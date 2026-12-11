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
package org.opendataloader.pdf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.api.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

public class IntegrationTest {

    static Stream<Arguments> integrationTestParams() {
        return Stream.of(
                Arguments.of("lorem.pdf"));
    }

    @TempDir
    Path tempDir;

    @ParameterizedTest(name = "{index}: ({0}) => {0}")
    @MethodSource("integrationTestParams")
    public void test(String fileName) throws IOException {
        String jsonName = fileName.replace(".pdf", ".json");
        File pdfFile = Paths.get("../../samples/pdf", fileName).toFile();
        File expectedJson = Paths.get("../../samples/json", jsonName).toFile();

        // Write into a temp folder: writing into samples/json would overwrite the
        // reference file and then compare it with itself.
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        DocumentProcessor.processFile(pdfFile.getAbsolutePath(), config);

        File resultJson = tempDir.resolve(jsonName).toFile();
        Assertions.assertTrue(resultJson.isFile(), "No JSON output at " + resultJson);

        ObjectMapper mapper = new ObjectMapper();
        JsonNode expected;
        JsonNode actual;
        try (FileInputStream in = new FileInputStream(expectedJson)) {
            expected = mapper.readTree(in);
        }
        try (FileInputStream in = new FileInputStream(resultJson)) {
            actual = mapper.readTree(in);
        }
        checkJsonNodes(expected, actual);
    }

    private static void checkJsonNodes(JsonNode node1, JsonNode node2) {
        Assertions.assertEquals(node1.get("type"), node2.get("type"));
        checkArrayFields(node1, node2, "kids");
        checkArrayFields(node1, node2, "rows");
        checkArrayFields(node1, node2, "cells");
        checkArrayFields(node1, node2, "list items");
    }

    private static void checkArrayFields(JsonNode node1, JsonNode node2, String fieldName) {
        JsonNode child1 = node1.get(fieldName);
        JsonNode child2 = node2.get(fieldName);
        Assertions.assertEquals(child1 != null, child2 != null);
        if (child1 != null && child2 != null) {
            ArrayNode array1 = (ArrayNode) child1;
            ArrayNode array2 = (ArrayNode) child2;
            Assertions.assertEquals(array1.size(), array2.size());
            for (int i = 0; i < array2.size(); i++) {
                checkJsonNodes(array1.get(i), array2.get(i));
            }
        }
    }
}
