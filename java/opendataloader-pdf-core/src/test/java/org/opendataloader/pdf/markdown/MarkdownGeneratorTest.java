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
package org.opendataloader.pdf.markdown;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.verapdf.wcag.algorithms.entities.IObject;
import java.util.List;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opendataloader.pdf.api.Config;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;
import org.verapdf.wcag.algorithms.entities.content.TextLine;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for MarkdownGenerator, particularly heading level handling.
 * <p>
 * Per Markdown specification, heading levels should be 1-6.
 * Levels outside this range should be normalized:
 * - Levels > 6 are capped to 6
 * - Levels < 1 are normalized to 1
 */
public class MarkdownGeneratorTest {
    @BeforeAll
    static void initStaticContainers() {
        StaticContainers.updateContainers(null);
    }

    @Test
    void taggedPageFurniturePreservesRawLinesOnlyWhenRequested() throws IOException {
        SemanticHeaderOrFooter header = new SemanticHeaderOrFooter(SemanticType.HEADER);
        header.addContents(List.of(line("Báo cáo 2025", "Body", 110)));
        SemanticHeaderOrFooter footer = new SemanticHeaderOrFooter(SemanticType.FOOTER);
        footer.addContents(List.of(line("Trang 2", "Body", 10)));
        Config config = new Config();
        StringWriter out = new StringWriter();
        new MarkdownGenerator(out, config).writeContents(List.of(header, footer), false);
        assertEquals("", out.toString());

        config.setIncludeHeaderFooter(true);
        new MarkdownGenerator(out, config).writeContents(List.of(header, footer), false);
        assertEquals("Báo cáo 2025\n\n\n\nTrang 2\n\n\n\n", out.toString());
    }

    @Test
    void linesToWriteOnAreShortenedAndNotRepeated() throws IOException {
        StringWriter out = new StringWriter();
        List<IObject> contents = new ArrayList<>();
        for (String text : new String[]{"Why? " + "\u2026".repeat(60), "\u2026".repeat(80), "\u2026".repeat(80), "Wait\u2026 what?"}) {
            SemanticParagraph paragraph = new SemanticParagraph();
            paragraph.add(line(text, "Body", 100));
            contents.add(paragraph);
        }
        MarkdownGenerator generator = new MarkdownGenerator(out, new Config());
        contents.removeIf(generator::isRepeatedFillIn);
        generator.writeContents(contents, false);
        String dots = "\u2026".repeat(4);
        assertEquals("Why? " + dots + "\n\n" + dots + "\n\nWait\u2026 what?\n\n", out.toString());
    }

    @Test
    void textOnlyOutputKeepsTaggedAltAndHybridDescriptions() throws IOException {
        StringWriter out = new StringWriter();
        MarkdownGenerator generator = new MarkdownGenerator(out, new Config());
        BoundingBox box = new BoundingBox(0, 0, 0, 100, 100);
        ImageChunk source = new ImageChunk(box);
        source.setIndex(1);
        generator.writeContents(List.of(new EnrichedImageChunk(source, "R&D [2025]"),
                new SemanticPicture(box, 2, "Chi phí < 10%\nDoanh thu > 20%")), false);
        assertEquals("R&D \\[2025\\]\n\nChi phí < 10% Doanh thu > 20%\n\n", out.toString());
    }

    @Test
    void descriptionSurvivesMissingImageAndAppearsOnlyOnceWhenAvailable(@TempDir Path dir) throws IOException {
        String previous = StaticLayoutContainers.getImagesDirectory();
        Path images = Files.createDirectory(dir.resolve("assets"));
        StaticLayoutContainers.setImagesDirectory(images.toString());
        try {
            Files.write(images.resolve("imageFile1.png"), new byte[]{1});
            Config config = new Config();
            config.setOutputFolder(dir.toString());
            config.setGenerateMarkdown(true);
            BoundingBox box = new BoundingBox(0, 0, 0, 100, 100);
            try (MarkdownGenerator generator = new MarkdownGenerator(dir.resolve("report.pdf").toFile(), config)) {
                generator.writeContents(List.of(new SemanticPicture(box, 1, "A&B [kg]"),
                        new SemanticPicture(box, 2, "Missing chart: x < y")), false);
            }
            assertEquals("![A&B \\[kg\\]](<assets/imageFile1.png>)\n\nMissing chart: x < y\n\n",
                    Files.readString(dir.resolve("report.md")));
        } finally {
            StaticLayoutContainers.setImagesDirectory(previous);
        }
    }


    /**
     * Tests that heading levels 1-6 produce the correct number of # symbols.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void testValidHeadingLevels(int level) {
        String expected = "#".repeat(level) + " ";
        String actual = generateHeadingPrefix(level);
        assertEquals(expected, actual, "Heading level " + level + " should produce " + level + " # symbols");
    }

    /**
     * Tests that heading levels > 6 are capped to 6 (Markdown specification compliance).
     * Regression test for issue #222 (derived from #221).
     */
    @ParameterizedTest
    @ValueSource(ints = {7, 8, 10, 15, 100})
    void testHeadingLevelsCappedAt6(int level) {
        String expected = "###### "; // 6 # symbols (max allowed in Markdown)
        String actual = generateHeadingPrefix(level);
        assertEquals(expected, actual,
            "Heading level " + level + " should be capped to 6 # symbols per Markdown spec");
    }

    /**
     * Tests that heading level 0 or negative is normalized to 1.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, -1, -5})
    void testHeadingLevelsMinimumIs1(int level) {
        String expected = "# "; // 1 # symbol (minimum)
        String actual = generateHeadingPrefix(level);
        assertEquals(expected, actual,
            "Heading level " + level + " should be normalized to 1 # symbol");
    }

    /**
     * Verifies that level 6 is the maximum.
     */
    @Test
    void testMaxHeadingLevelIs6() {
        assertEquals("###### ", generateHeadingPrefix(6));
        assertEquals("###### ", generateHeadingPrefix(7));
        assertEquals("###### ", generateHeadingPrefix(999));
    }

    /**
     * Verifies that level 1 is the minimum.
     */
    @Test
    void testMinHeadingLevelIs1() {
        assertEquals("# ", generateHeadingPrefix(1));
        assertEquals("# ", generateHeadingPrefix(0));
        assertEquals("# ", generateHeadingPrefix(-1));
    }

    /**
     * Helper method that mirrors the heading prefix generation logic in
     * MarkdownGenerator.writeHeading().
     * <p>
     * This must be kept in sync with the actual implementation.
     * The logic is: Math.min(6, Math.max(1, headingLevel))
     */
    private String generateHeadingPrefix(int headingLevel) {
        // This mirrors MarkdownGenerator.writeHeading() logic
        int level = Math.min(6, Math.max(1, headingLevel));

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < level; i++) {
            sb.append(MarkdownSyntax.HEADING_LEVEL);
        }
        sb.append(MarkdownSyntax.SPACE);
        return sb.toString();
    }

    // ----- formatMarkdownLinkDestination (#405) -----

    @Test
    void testFormatLinkDestination_wrapsSafePathsInAngleBrackets() {
        // Even paths with no reserved chars get wrapped — uniform output is easier
        // to reason about than "sometimes bare, sometimes angle-bracketed".
        assertEquals("<imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("imageFile1.png"));
        assertEquals("<output/sub.dir/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("output/sub.dir/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_keepsSpacesVerbatim() {
        // The whole point: inside `<...>`, spaces are legal per CommonMark §6.4.
        assertEquals("<my paper_images/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("my paper_images/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_keepsParensAndBracketsVerbatim() {
        assertEquals("<draft (v2) [rc]/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("draft (v2) [rc]/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_keepsApostropheAndDoubleQuoteVerbatim() {
        // Common real-world filename — `John's "draft".pdf`.
        assertEquals("<John's \"draft\"_images/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("John's \"draft\"_images/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_keepsPercentAndHashVerbatim() {
        // No percent-decoding happens inside `<...>`, so a literal `%` or `#`
        // in a directory name renders correctly without double-encoding.
        assertEquals("<100% (final)#1/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("100% (final)#1/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_escapesAngleBracketsInPath() {
        // `<` and `>` inside the destination must be backslash-escaped — they
        // would otherwise terminate the angle-bracket form prematurely.
        assertEquals("<a\\<b\\>c/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("a<b>c/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_escapesBackslashInPath() {
        // Backslash itself must be escaped to round-trip cleanly.
        assertEquals("<a\\\\b/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("a\\b/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_replacesNewlinesWithSpaces() {
        // Newlines have no representable form in a link destination per spec.
        assertEquals("<a b/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("a\nb/imageFile1.png"));
        assertEquals("<a b/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("a\rb/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_passesThroughNonAscii() {
        assertEquals("<문서/imageFile1.png>",
                MarkdownGenerator.formatMarkdownLinkDestination("문서/imageFile1.png"));
    }

    @Test
    void testFormatLinkDestination_handlesNull() {
        assertNull(MarkdownGenerator.formatMarkdownLinkDestination(null));
    }

    // ----- getCorrectMarkdownString (`#637`) -----

    private MarkdownGenerator newGeneratorForEscaping() {
        Config config = new Config();
        return new MarkdownGenerator(new java.io.StringWriter(), config);
    }

    @Test
    void testGetCorrectMarkdownString_handlesNull() {
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("", generator.getCorrectMarkdownString(null));
    }

    @Test
    void testLiteralAsterisksAreEscaped() {
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("the sign \\*. Searching garden\\* finds", generator.getCorrectMarkdownString("the sign *. Searching garden* finds"));
        for (String text : List.of("0.05* and 0.01**", "*p < 0.05, **p < 0.01", "2 * 3 * 4", "* Source: a report")) {
            assertEquals(text, generator.getCorrectMarkdownString(text));
        }
    }

    @Test
    void testGetCorrectMarkdownString_removesNullCharacter() {
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("ab", generator.getCorrectMarkdownString("a\u0000b"));
    }

    @Test
    void testGetCorrectMarkdownString_leavesAmpersandAlone() {
        // '&' carries no meaning in Markdown, so escaping it only corrupted the
        // text for readers that consume this output as text rather than HTML.
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("R&D spending", generator.getCorrectMarkdownString("R&D spending"));
        assertEquals("A & B", generator.getCorrectMarkdownString("A & B"));
    }

    @Test
    void testGetCorrectMarkdownString_leavesComparisonOperatorsAlone() {
        // A '<' followed by a space cannot open a tag, so it needs no escaping.
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("a < b", generator.getCorrectMarkdownString("a < b"));
        assertEquals("5 < 10 and x > 3", generator.getCorrectMarkdownString("5 < 10 and x > 3"));
        assertEquals("x <= y", generator.getCorrectMarkdownString("x <= y"));
    }

    @Test
    void testGetCorrectMarkdownString_escapesATagThatCouldOpenHtml() {
        // Raw HTML in Markdown reaches a renderer intact, so a '<' that could
        // start a tag is neutralised with a backslash, which CommonMark renders
        // as a literal '<'.
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("\\<script>alert(1)\\</script>",
            generator.getCorrectMarkdownString("<script>alert(1)</script>"));
        assertEquals("report \\<draft> & notes",
            generator.getCorrectMarkdownString("report <draft> & notes"));
    }

    @Test
    void testGetCorrectMarkdownString_leavesPlainTextUnchanged() {
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("Plain text 123", generator.getCorrectMarkdownString("Plain text 123"));
    }

    @Test
    void testGetCorrectMarkdownString_doesNotDoubleEscapeExistingEntities() {
        // Previously '&' was escaped first, so an entity already present in the
        // PDF came out doubled: "&amp;" became "&amp;amp;".
        MarkdownGenerator generator = newGeneratorForEscaping();
        assertEquals("&amp;", generator.getCorrectMarkdownString("&amp;"));
    }

    // ----- getTextFromLineForMarkdown: space between chunks on the same line -----

    /**
     * A line split into two chunks - e.g. by a font or color change mid-line - used to
     * be glued together with no separator: "0.24%" and "of all crypto transactions"
     * became "0.24%of all crypto transactions". The semantic layer's own text join
     * (SemanticTextNode.getValue(), what JSON's "content" field carries) inserts a space
     * between every chunk on a line; Markdown now matches it.
     */
    @Test
    void testGetTextFromLineForMarkdown_insertsSpaceBetweenChunks() {
        TextLine line = new TextLine();
        line.add(new TextChunk("0.24%"));
        line.add(new TextChunk("of all crypto transactions"));
        StringBuilder sb = new StringBuilder();

        MarkdownGenerator.getTextFromLineForMarkdown(line, sb);

        assertEquals("0.24% of all crypto transactions", sb.toString());
    }

    /**
     * A chunk boundary that already carries its own space - a numbering prefix split from
     * its body text, "2) " + "Variazione..." - must not get a second one inserted next to
     * it ("2)  Variazione..."). Regression test for Issue #336's financial-statement row,
     * which this doubling broke in the plain Markdown table's exact-text match while
     * staying invisible everywhere whitespace gets collapsed before comparing.
     */
    @Test
    void testGetTextFromLineForMarkdown_doesNotDoubleASpaceAlreadyAtTheBoundary() {
        TextLine line = new TextLine();
        line.add(new TextChunk("2) "));
        line.add(new TextChunk("Variazione rimanenze"));
        StringBuilder sb = new StringBuilder();

        MarkdownGenerator.getTextFromLineForMarkdown(line, sb);

        assertEquals("2) Variazione rimanenze", sb.toString());
    }

    @Test
    void testGetTextFromLineForMarkdown_singleChunkUnchanged() {
        TextLine line = new TextLine(new TextChunk("Plain text"));
        StringBuilder sb = new StringBuilder();

        MarkdownGenerator.getTextFromLineForMarkdown(line, sb);

        assertEquals("Plain text", sb.toString());
    }

    /**
     * The inserted space sits outside the "~~" strikethrough markers, so a strikethrough
     * chunk following a plain one reads "plain ~~struck~~", not "plain~~ struck~~".
     */
    @Test
    void testGetTextFromLineForMarkdown_spaceSitsOutsideStrikethroughMarkers() {
        TextChunk struck = new TextChunk("world");
        struck.setIsStrikethroughText();
        TextLine line = new TextLine();
        line.add(new TextChunk("Hello"));
        line.add(struck);
        StringBuilder sb = new StringBuilder();

        MarkdownGenerator.getTextFromLineForMarkdown(line, sb);

        assertEquals("Hello ~~world~~", sb.toString());
    }

    private TextLine line(String value, String face, double y) {
        return new TextLine(new TextChunk(new BoundingBox(0, 10, y, 120, y + 10),
                value, face, 10, 400, 0, y, new double[]{0}, null, 0));
    }

    @Test
    void distinguishesProseFromAlphabeticMarkers() {
        assertTrue(MarkdownGenerator.isProseLabel(NumberingStyleNames.ENGLISH_LETTERS, "as it turns out", 3));
        assertFalse(MarkdownGenerator.isProseLabel(NumberingStyleNames.ENGLISH_LETTERS, "a. Item", 2));
        assertFalse(MarkdownGenerator.isProseLabel(NumberingStyleNames.UNORDERED, "as it turns out", 3));
    }

    @Test
    void expandsLatinLigaturesWithoutChangingOtherSymbols() {
        StringBuilder out = new StringBuilder();
        MarkdownGenerator.getTextFromLineForMarkdown(line("ﬁeld ﬂow oﬃce™", "Body", 50), out);
        assertEquals("field flow office™", out.toString());
    }

    @Test
    void keepsPageNumberWithDoiOnlyWhenRequested() throws java.io.IOException {
        SemanticParagraph footer = new SemanticParagraph();
        footer.add(line("DOI: 10.1234/abc-1 9", "Body", 10));
        for (boolean include : new boolean[]{true, false}) {
            Config config = new Config();
            config.setIncludeHeaderFooter(include);
            java.io.StringWriter out = new java.io.StringWriter();
            new MarkdownGenerator(out, config).writeParagraph(footer);
            assertEquals("DOI: 10.1234/abc-1" + (include ? " 9" : ""), out.toString());
        }
    }

    @Test
    void keepsStackedHeadingsAndAdjacentNumberedNotesSeparate() throws java.io.IOException {
        SemanticHeading heading = new SemanticHeading();
        heading.setHeadingLevel(3);
        heading.add(line("First", "Display", 110));
        heading.add(line("Second", "Italic", 80));
        java.io.StringWriter out = new java.io.StringWriter();
        MarkdownGenerator generator = new MarkdownGenerator(out, new Config());
        generator.writeHeading(heading);
        assertEquals("### First\n\n#### Second", out.toString());
        SemanticParagraph notes = new SemanticParagraph();
        notes.add(line("9 Author.", "Body", 20));
        notes.add(line("10 Editor.", "Body", 10));
        out.getBuffer().setLength(0);
        generator.writeParagraph(notes);
        assertEquals("9 Author.\n\n10 Editor.", out.toString());
    }

    @Test
    void preservesGroupedReferencesAtEndOfContinuation() {
        TextLine line = line("continued.", "Body", 120);
        line.add(new TextChunk(new BoundingBox(0, 120, 124, 130, 130), "1,2,3", 6, 124));
        MarkdownGenerator generator = new MarkdownGenerator(new java.io.StringWriter(), new Config());
        assertEquals("continued.[^1][^2][^3]", generator.getCorrectMarkdownString(
                MarkdownGenerator.continuationLines(java.util.List.of(line))));
    }

    @Test
    void ordinaryCommaSeparatedNumbersRemainText() {
        TextLine line = line("values", "Body", 120);
        line.add(new TextChunk(new BoundingBox(0, 120, 120, 130, 130), "1,2", 10, 120));
        assertEquals("values 1,2", MarkdownGenerator.continuationLines(java.util.List.of(line)));
    }

    // ----- table cell separators -----

    /**
     * A cell whose contents end with a divider line (not written to Markdown) must not
     * end with the line break that separates two written contents.
     */
    @Test
    void testTableCellEndingWithUnsupportedContentHasNoTrailingBreak() throws java.io.IOException {
        java.io.StringWriter writer = new java.io.StringWriter();
        MarkdownGenerator generator = new MarkdownGenerator(writer, new Config());
        org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers.setKeepLineBreaks(false);
        org.verapdf.wcag.algorithms.entities.SemanticParagraph paragraph =
            new org.verapdf.wcag.algorithms.entities.SemanticParagraph();
        paragraph.add(new org.verapdf.wcag.algorithms.entities.content.TextLine(
            new org.verapdf.wcag.algorithms.entities.content.TextChunk(
                new org.verapdf.wcag.algorithms.entities.geometry.BoundingBox(0, 200, 566, 226, 577),
                "2454", 11, 566)));
        java.util.List<org.verapdf.wcag.algorithms.entities.IObject> contents = new java.util.ArrayList<>();
        contents.add(paragraph);
        contents.add(new org.verapdf.wcag.algorithms.entities.content.LineChunk(0, 173, 564, 173, 579, 0.5));

        generator.enterTable();
        generator.writeContents(contents, true);
        generator.leaveTable();
        writer.flush();

        assertEquals("2454", writer.toString());
    }
    private SemanticHeading heading(String text, String face, int level) {
        SemanticHeading heading = new SemanticHeading();
        heading.add(line(text, face, 110));
        heading.setHeadingLevel(level);
        return heading;
    }

    @Test
    void subtitlePeersStopAtTheNextSection() throws java.io.IOException {
        java.io.StringWriter out = new java.io.StringWriter();
        MarkdownGenerator generator = new MarkdownGenerator(out, new Config());
        SemanticHeading pair = heading("Section", "Display", 3);
        pair.add(line("First", "Italic", 80));
        generator.writeHeading(pair);
        generator.writeContentsSeparator();
        generator.writeHeading(heading("Second", "Italic", 3));
        generator.writeContentsSeparator();
        generator.writeHeading(heading("New chapter", "Display", 2));
        generator.writeContentsSeparator();
        generator.writeHeading(heading("Other", "Italic", 3));
        assertEquals("### Section\n\n#### First\n\n#### Second\n\n## New chapter\n\n### Other", out.toString());
    }

    @Test
    void onlyRepeatedPartsBeforeRecapsAreFolded() {
        MarkdownGenerator generator = new MarkdownGenerator(new java.io.StringWriter(), new Config());
        SemanticHeading summary = heading("Summary and exercises", "Title", 2);
        SemanticHeading part = heading("Part IV", "Display", 1);
        assertFalse(generator.trackPartAndCheckRecap(part, summary));
        assertFalse(generator.trackPartAndCheckRecap(part, heading("New chapter", "Title", 2)));
        assertTrue(generator.trackPartAndCheckRecap(part, summary));
        assertFalse(generator.trackPartAndCheckRecap(heading("Part V", "Display", 1), summary));
    }

    private PDFList bullets(int page) {
        PDFList list = new PDFList();
        list.setNumberingStyle(NumberingStyleNames.UNORDERED);
        ListItem item = new ListItem(new BoundingBox(page, 10, 10, 120, 20), 1L);
        item.add(line("• Item", "Body", 10));
        list.add(item);
        list.setPageNumber(page);
        return list;
    }

    @Test
    void onlyAdjacentPageBulletsContinue() {
        PDFList first = bullets(1);
        PDFList second = bullets(2);
        assertTrue(MarkdownGenerator.continuesBullets(first, List.of(first, second), 0));
        assertFalse(MarkdownGenerator.continuesBullets(first, List.of(first, bullets(3)), 0));
        assertFalse(MarkdownGenerator.continuesBullets(first, List.of(first, new SemanticParagraph(), second), 0));
        second.setNumberingStyle(NumberingStyleNames.ARABIC_NUMBERS);
        assertFalse(MarkdownGenerator.continuesBullets(first, List.of(first, second), 0));
    }

    @Test
    void listGroupLabelsRequireTheSameFaceAndColon() throws java.io.IOException {
        MarkdownGenerator generator = new MarkdownGenerator(new java.io.StringWriter(), new Config());
        generator.writeHeading(heading("Group A:", "Italic", 4));
        SemanticParagraph label = new SemanticParagraph();
        label.add(line("Group B:", "Italic", 10));
        assertTrue(generator.matchesListLabel(label));
        SemanticParagraph body = new SemanticParagraph();
        body.add(line("Example:", "Body", 10));
        assertFalse(generator.matchesListLabel(body));
        SemanticParagraph prose = new SemanticParagraph();
        prose.add(line("Comment.", "Italic", 10));
        assertFalse(generator.matchesListLabel(prose));
    }
}
