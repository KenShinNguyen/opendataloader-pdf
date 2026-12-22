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
package org.opendataloader.pdf.processors;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClippedTextFilterTest {
    @TempDir
    Path folder;

    private static void text(PDPageContentStream out, float y, String value) throws IOException {
        out.beginText();
        out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        out.newLineAtOffset(72, y);
        out.showText(value);
        out.endText();
    }

    /** A sheet with two drawings, of which the clipping rectangle shows one. */
    private static void sheet(PDPageContentStream out, float bottom) throws IOException {
        out.saveGraphicsState();
        out.addRect(60, bottom, 400, 100);
        out.clip();
        text(out, 540, "Upper chart label");
        text(out, 340, "Lower chart label");
        out.restoreGraphicsState();
    }

    private String convert(boolean filter) throws IOException {
        Path pdf = folder.resolve("clip.pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                text(out, 700, "Text before the drawings stays.");
                sheet(out, 500);
                sheet(out, 1); // Shows neither drawing.
                text(out, 200, "Text after the drawings stays.");
            }
            document.save(pdf.toFile());
        }
        Config config = new Config();
        config.setOutputFolder(folder.toString());
        config.setGenerateJSON(false);
        config.setGenerateMarkdown(true);
        config.getFilterConfig().setFilterOutOfPage(filter);
        DocumentProcessor.processFile(pdf.toString(), config);
        return Files.readString(folder.resolve("clip.md"));
    }

    private static int count(String text, String part) {
        return text.split(part, -1).length - 1;
    }

    @Test
    void dropsOnlyTextOutsideTheClippingPath() throws IOException {
        String markdown = convert(true);
        assertEquals(1, count(markdown, "Upper chart label"), markdown);
        assertFalse(markdown.contains("Lower chart label"), markdown);
        assertTrue(markdown.contains("Text before the drawings stays."), markdown);
        assertTrue(markdown.contains("Text after the drawings stays."), markdown);
    }

    @Test
    void keepsEverythingWhenTheOffPageFilterIsOff() throws IOException {
        assertTrue(convert(false).contains("Lower chart label"));
    }
}
