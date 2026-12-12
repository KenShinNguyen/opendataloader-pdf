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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Book-layout regressions found converting "Learning to Think Strategically" (the P2 part
 * of which is a repository sample) to Markdown: dropped ligatures, symbol-font bullets,
 * chapter headings, page furniture, paragraphs cut at page breaks, footnotes, and tables
 * printed sideways or continued over a page break.
 */
class BookLayoutIntegrationTest {

    private static final String BOOK_PDF = "../../samples/pdf/Learning to Think Strategically, Fifth Edition 2024 P2 EN.pdf";

    @TempDir
    static Path tempDir;

    private static String book;

    @BeforeAll
    static void convertBook() throws Exception {
        File source = new File(BOOK_PDF);
        assertTrue(source.exists(), "Sample PDF not found at " + source.getAbsolutePath());
        book = convert(source.getAbsolutePath(), "book");
    }

    private static String convert(String pdf, String folder) throws Exception {
        return convert(pdf, folder, "");
    }

    private static String convert(String pdf, String folder, String pageSeparator) throws Exception {
        Path outputDir = tempDir.resolve(folder);
        Config config = new Config();
        config.setOutputFolder(outputDir.toString());
        config.setGenerateMarkdown(true);
        config.setMarkdownPageSeparator(pageSeparator);
        config.setGenerateJSON(false);
        DocumentProcessor.processFile(pdf, config);
        try (var files = Files.list(outputDir)) {
            Path markdown = files.filter(p -> p.toString().endsWith(".md")).findFirst().orElseThrow();
            return Files.readString(markdown, StandardCharsets.UTF_8);
        }
    }

    @Test
    void droppedDoubleFLigaturesAreRecoveredInNames() {
        assertFalse(book.contains("Lako?"), "Lakoff lost its ligature");
        assertFalse(book.contains("Sutcli?e"), "Sutcliffe lost its ligature");
        assertTrue(book.contains("Lakoff"));
        assertTrue(book.contains("Sutcliffe"));
    }

    @Test
    void presentationFormLigaturesAreExpanded() {
        assertFalse(book.contains("ﬁ"), "U+FB01 left in the text");
        assertFalse(book.contains("ﬂ"), "U+FB02 left in the text");
    }

    @Test
    void symbolFontBulletsBecomeListItems() {
        assertFalse(Pattern.compile("(?m)(^| )j [A-Z][a-z]+ .* j [A-Z]").matcher(book).find(),
            "bullets still printed as 'j'");
        assertTrue(book.contains("\n- Having a vivid imagination\n"));
    }

    @Test
    void chapterNumbersJoinTheirTitlesAndPartsAreSpelledOut() {
        assertTrue(book.contains("\n## 13 Intuition as a must-have for learning to think strategically\n"));
        assertTrue(book.startsWith("# Part 5\n"));
        assertFalse(book.contains("Par t "));
        assertFalse(Pattern.compile("(?m)^#{5,6} ").matcher(book).find(), "section headings still at H5/H6");
    }

    @Test
    void pageFurnitureStaysOutOfTheBody() {
        assertFalse(book.contains("DOI: 10.4324"), "chapter-opening DOI line left in the text");
        assertFalse(Pattern.compile("(?m)^\\d{1,3}$").matcher(book).find(), "lone page number left in the text");
        assertFalse(book.contains("Summary and questions 299"));
    }

    @Test
    void paragraphsCutByAPageBreakAreJoined() {
        assertTrue(book.contains("does not stem from a prior intellectual operation."));
        assertTrue(book.contains("can fall into a routine that blinds them"));
    }

    @Test
    void everyFootnoteReferenceHasADefinition() {
        Set<String> references = new HashSet<>();
        Matcher reference = Pattern.compile("\\[\\^([0-9-]+)](?!:)").matcher(book);
        while (reference.find()) {
            references.add(reference.group(1));
        }
        Set<String> definitions = new HashSet<>();
        Matcher definition = Pattern.compile("(?m)^\\[\\^([0-9-]+)]:").matcher(book);
        while (definition.find()) {
            definitions.add(definition.group(1));
        }
        assertTrue(references.size() > 50, "note references were not recognised");
        assertEquals(definitions, references);
        assertTrue(book.contains("does not come from emotion.[^3] It is"));
    }

    @Test
    void sidewaysTableIsReadInItsOwnOrientation() throws Exception {
        String markdown = convert(new File("src/test/resources/rotated-table.pdf").getAbsolutePath(), "rotated");
        assertTrue(markdown.contains("|School|Design|Planning|Positioning|\n|---|---|---|---|\n"
            + "|Sources|Selznick|Ansoff|Porter|\n"), markdown);
        assertFalse(markdown.contains("ning\n"), "fragments of the rotated cells left outside the table");
    }

    @Test
    void explicitPageSeparatorsKeepEachTablePartAndItsHeaderOnce() throws Exception {
        String markdown = convert(new File("src/test/resources/continued-table.pdf").getAbsolutePath(),
            "separate", "PAGE_BREAK");
        int boundary = markdown.lastIndexOf("PAGE_BREAK");
        assertTrue(markdown.indexOf("|Surf 3|") >= 0 && markdown.indexOf("|Surf 3|") < boundary, markdown);
        assertTrue(markdown.indexOf("|Surf 4|") > boundary, markdown);
        assertEquals(1, markdown.substring(0, boundary).split("\\|Domain\\|", -1).length - 1, markdown);
        assertEquals(1, markdown.substring(boundary).split("\\|Domain\\|", -1).length - 1, markdown);
    }

    @Test
    void tableContinuedOverleafIsOneTable() throws Exception {
        String markdown = convert(new File("src/test/resources/continued-table.pdf").getAbsolutePath(), "continued");
        assertTrue(markdown.contains("|Surf 3|Content 3|What 3|Result 3|\n|Surf 4|Content 4|What 4|Result 4|\n"),
            markdown);
        assertFalse(markdown.contains("(Continued)"));
        assertEquals(1, markdown.split("\\|Domain\\|", -1).length - 1, "header row repeated");
    }
}
