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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;

/**
 * Command-line arguments handed over by the Python and Node.js wrappers in a
 * UTF-8 file instead of on the command line.
 *
 * <p>On Windows the {@code java} launcher decodes its command line with the
 * ANSI code page (for example windows-1252), so every character outside it
 * reaches {@code main} as {@code '?'}: on a Western European code page,
 * "Kế hoạch đào tạo.pdf" arrives as "K? ho?ch ?ào t?o.pdf" and is then
 * reported as not found.
 * Environment variables, by contrast, are read through the wide-character
 * Windows API and keep every character. So when an argument is not plain
 * ASCII, the wrappers write the arguments as a JSON array of strings to a
 * UTF-8 file, start the JAR with no arguments, and name the file in
 * {@value #ENV_VAR}.
 *
 * <p>The variable is honoured only when there are no command-line arguments,
 * so a stray value in the environment can never replace arguments given
 * explicitly.
 */
final class WrapperArguments {

    static final String ENV_VAR = "OPENDATALOADER_PDF_ARGS_FILE";

    private WrapperArguments() {
    }

    /**
     * Returns the arguments to run with: {@code args} unchanged, or, when it
     * is empty and {@value #ENV_VAR} names a file, the arguments read from it.
     *
     * @throws IOException if the file cannot be read or is not a JSON array of strings
     */
    static String[] resolve(String[] args, Map<String, String> env) throws IOException {
        if (args.length > 0) {
            return args;
        }
        String argsFile = env.get(ENV_VAR);
        if (argsFile == null || argsFile.isEmpty()) {
            return args;
        }
        String json = new String(Files.readAllBytes(Paths.get(argsFile)), StandardCharsets.UTF_8);
        JsonNode node = new ObjectMapper().readTree(json);
        if (node == null || !node.isArray()) {
            throw new IOException(ENV_VAR + " must name a file holding a JSON array of strings");
        }
        String[] result = new String[node.size()];
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (!item.isTextual()) {
                throw new IOException(ENV_VAR + " must name a file holding a JSON array of strings");
            }
            result[i] = item.textValue();
        }
        return result;
    }
}
