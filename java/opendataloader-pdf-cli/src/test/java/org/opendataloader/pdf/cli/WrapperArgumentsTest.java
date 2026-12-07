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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WrapperArgumentsTest {

    @TempDir
    Path tempDir;

    private Map<String, String> envFor(String json) throws IOException {
        Path file = tempDir.resolve("args.json");
        Files.write(file, json.getBytes(StandardCharsets.UTF_8));
        return Collections.singletonMap(WrapperArguments.ENV_VAR, file.toString());
    }

    @Test
    void readsVietnameseArgumentsFromUtf8File() throws IOException {
        Map<String, String> env = envFor(
            "[\"-o\", \"C:\\\\Kết quả\", \"-f\", \"json\", \"Báo cáo tài chính.pdf\"]");

        String[] args = WrapperArguments.resolve(new String[0], env);

        assertArrayEquals(
            new String[]{"-o", "C:\\Kết quả", "-f", "json", "Báo cáo tài chính.pdf"}, args);
    }

    @Test
    void commandLineArgumentsWinOverTheEnvironment() throws IOException {
        Map<String, String> env = envFor("[\"other.pdf\"]");
        String[] given = {"input.pdf"};

        assertSame(given, WrapperArguments.resolve(given, env));
    }

    @Test
    void noVariableMeansNoArguments() throws IOException {
        String[] none = new String[0];

        assertSame(none, WrapperArguments.resolve(none, Collections.emptyMap()));
    }

    @Test
    void rejectsAnythingButAnArrayOfStrings() throws IOException {
        assertThrows(IOException.class,
            () -> WrapperArguments.resolve(new String[0], envFor("{\"a\": 1}")));
        assertThrows(IOException.class,
            () -> WrapperArguments.resolve(new String[0], envFor("[\"a.pdf\", 3]")));
    }

    @Test
    void missingFileIsAnError() {
        Map<String, String> env = Collections.singletonMap(
            WrapperArguments.ENV_VAR, tempDir.resolve("gone.json").toString());

        assertThrows(IOException.class, () -> WrapperArguments.resolve(new String[0], env));
    }
}
