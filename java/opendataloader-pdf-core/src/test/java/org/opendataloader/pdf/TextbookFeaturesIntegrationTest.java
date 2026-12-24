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

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Textbook features on a generated page: emphasis, subscripts, a drawn diagram and lists without bullets. */
class TextbookFeaturesIntegrationTest {

    private static final PDFont REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDFont BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final PDFont ITALIC = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);

    @TempDir
    Path tempDir;

    private static double text(PDPageContentStream page, PDFont font, double size, double x, double y, String value)
            throws IOException {
        page.beginText();
        page.setFont(font, (float) size);
        page.newLineAtOffset((float) x, (float) y);
        page.showText(value);
        page.endText();
        return x + font.getStringWidth(value) / 1000 * size;
    }

    private Path textbookPage() throws IOException {
        Path pdf = tempDir.resolve("textbook.pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage sheet = new PDPage(PDRectangle.LETTER);
            document.addPage(sheet);
            try (PDPageContentStream page = new PDPageContentStream(document, sheet)) {
                double x = text(page, REGULAR, 11, 72, 700, "The claims that give support to another are the ");
                x = text(page, BOLD, 11, x, 700, "premises");
                text(page, REGULAR, 11, x, 700, " of an argument.");
                x = text(page, REGULAR, 11, 72, 686, "They show ");
                x = text(page, ITALIC, 11, x, 686, "why");
                x = text(page, REGULAR, 11, x, 686, " it holds, much as water is always H");
                x = text(page, REGULAR, 7, x, 684, "2");
                text(page, REGULAR, 11, x, 686, "O and nothing else at all.");

                page.setNonStrokingColor(1f, 0.93f, 0.8f);
                page.addRect(72, 500, 260, 150);
                page.fill();
                page.setNonStrokingColor(0f, 0f, 0f);
                page.addRect(90, 590, 90, 34);
                page.stroke();
                page.addRect(90, 516, 90, 34);
                page.stroke();
                page.moveTo(125, 590);
                page.lineTo(135, 550);
                page.stroke();
                text(page, REGULAR, 9, 105, 604, "Premises");
                text(page, REGULAR, 9, 105, 530, "Conclusion");
                text(page, REGULAR, 9, 210, 604, "Claimed evidence");

                text(page, REGULAR, 11, 72, 460, "Many passages have indicator words that help to find the premises. The most");
                text(page, REGULAR, 11, 72, 446, "typical of these premise indicators are");
                String[][] terms = {{"since", "given that"}, {"because", "seeing that"}, {"for", "inasmuch as"}, {"in that", "owing to"}};
                for (int i = 0; i < terms.length; i++) {
                    text(page, REGULAR, 11, 90, 424 - 14 * i, terms[i][0]);
                    text(page, REGULAR, 11, 230, 424 - 14 * i, terms[i][1]);
                }
                text(page, REGULAR, 11, 72, 350, "Any statement that follows one of these words can be read as a premise.");
            }
            document.save(pdf.toFile());
        }
        return pdf;
    }

    private String convert(boolean emphasis, String imageOutput, String folder) throws IOException {
        Config config = new Config();
        config.setOutputFolder(tempDir.resolve(folder).toString());
        config.setGenerateMarkdown(true);
        config.setGenerateJSON(false);
        config.setMarkdownEmphasis(emphasis);
        config.setImageOutput(imageOutput);
        DocumentProcessor.processFile(textbookPage().toString(), config);
        return Files.readString(tempDir.resolve(folder).resolve("textbook.md"));
    }

    @Test
    void fontsAreMarkedOnlyWhenAsked() throws IOException {
        String marked = convert(true, Config.IMAGE_OUTPUT_OFF, "marked");
        assertTrue(marked.contains("are the **premises** of an argument. They show *why* it holds, much as water is "
            + "always H<sub>2</sub>O and nothing else at all."), marked);

        String plain = convert(false, Config.IMAGE_OUTPUT_OFF, "plain");
        assertFalse(plain.contains("*") || plain.contains("<sub>"), plain);
        assertEquals(plain, marked.replace("*", "").replaceAll("</?sub>", ""));
    }

    @Test
    void drawnDiagramBecomesOneImageDescribedByItsLabels() throws IOException {
        String markdown = convert(false, Config.IMAGE_OUTPUT_EXTERNAL, "images");
        assertTrue(markdown.contains("![Premises; Claimed evidence; Conclusion](<textbook_images/imageFile1.png>)"), markdown);
        assertEquals(1, markdown.split("Claimed evidence", -1).length - 1);
        assertTrue(Files.exists(tempDir.resolve("images/textbook_images/imageFile1.png")));

        String textOnly = convert(false, Config.IMAGE_OUTPUT_OFF, "text");
        assertTrue(textOnly.contains("Claimed evidence"), "the labels stay in the text when no image is written");
        assertFalse(textOnly.contains("!["));
    }

    @Test
    void termsInShortColumnsBecomeOneItemEach() throws IOException {
        String markdown = convert(false, Config.IMAGE_OUTPUT_OFF, "terms");
        assertTrue(markdown.contains("premise indicators are\n\n- since\n- because\n- for\n- in that\n"
            + "- given that\n- seeing that\n- inasmuch as\n- owing to\n"), markdown);
    }
}
