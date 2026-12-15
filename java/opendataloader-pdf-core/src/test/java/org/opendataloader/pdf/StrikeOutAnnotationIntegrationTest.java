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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * strikethrough.pdf marks "strikethrough." with a /StrikeOut markup annotation and draws
 * no line in the page content, so only annotation support can find it.
 */
class StrikeOutAnnotationIntegrationTest {

    private static final String SAMPLE_PDF = "../../samples/pdf/strikethrough.pdf";

    @TempDir
    Path tempDir;

    @Test
    void strikeOutAnnotationIsRenderedAsStrikethroughInMarkdown() throws IOException {
        assertEquals("This text has a ~~strikethrough.~~", convert(true));
    }

    @Test
    void strikeOutAnnotationIsIgnoredWithoutDetectStrikethrough() throws IOException {
        assertEquals("This text has a strikethrough.", convert(false));
    }

    private String convert(boolean detectStrikethrough) throws IOException {
        File samplePdf = new File(SAMPLE_PDF);
        assertTrue(samplePdf.exists(), "Sample PDF not found at " + samplePdf.getAbsolutePath());

        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateJSON(false);
        config.setGenerateMarkdown(true);
        config.setDetectStrikethrough(detectStrikethrough);
        DocumentProcessor.processFile(samplePdf.getAbsolutePath(), config);

        return Files.readString(tempDir.resolve("strikethrough.md"), StandardCharsets.UTF_8).trim();
    }
}
