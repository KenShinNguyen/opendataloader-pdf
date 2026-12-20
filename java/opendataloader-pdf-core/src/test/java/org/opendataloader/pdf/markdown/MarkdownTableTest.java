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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for Markdown table generation, specifically verifying correct handling
 * of merged cells (colspan/rowspan).
 *
 * <p>Merged cells occur in practice via:
 * <ul>
 *   <li>SpecialTableProcessor: Korean document tables (수신/경유/제목) always create colspan</li>
 *   <li>DoclingSchemaTransformer: Hybrid mode with Docling backend</li>
 *   <li>HancomSchemaTransformer: Hybrid mode with Hancom backend</li>
 *   <li>TaggedDocumentProcessor: Tagged PDFs with explicit merge attributes</li>
 * </ul>
 */
public class MarkdownTableTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initStaticContainers() {
        StaticContainers.updateContainers(null);
    }

    /**
     * Simulates the exact table structure created by SpecialTableProcessor
     * for Korean documents. When a row has no ':' separator (e.g., "수신"),
     * the processor creates a single cell with the same object assigned to
     * both column positions — producing a colspan-like merged cell.
     *
     * <p>Before fix: content was written twice (e.g., "|수신|수신|").
     * After fix: content written once, spanned column gets empty space (e.g., "|수신| |").
     *
     * @see org.opendataloader.pdf.processors.SpecialTableProcessor
     */
    @Test
    void testKoreanSpecialTableMergedRow() throws IOException {
        // Reproduce SpecialTableProcessor: 3 rows, 2 columns
        // "수신" (no colon → one cell spanning 2 columns)
        // "경유" (no colon → one cell spanning 2 columns)
        // "제목: 테스트" (has colon → two separate cells)
        TableBorderRow row0 = new TableBorderRow(0, 2, null);
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 2, null);
        addTextContent(cell00, "수신");
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell00; // same object, like SpecialTableProcessor

        TableBorderRow row1 = new TableBorderRow(1, 2, null);
        TableBorderCell cell10 = new TableBorderCell(1, 0, 1, 2, null);
        addTextContent(cell10, "경유");
        row1.getCells()[0] = cell10;
        row1.getCells()[1] = cell10;

        TableBorderRow row2 = new TableBorderRow(2, 2, null);
        TableBorderCell cell20 = new TableBorderCell(2, 0, 1, 1, null);
        addTextContent(cell20, "제목");
        TableBorderCell cell21 = new TableBorderCell(2, 1, 1, 1, null);
        addTextContent(cell21, "테스트");
        row2.getCells()[0] = cell20;
        row2.getCells()[1] = cell21;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0, row1, row2}, 3, 2);
        String markdown = generateMarkdownTable(table);
        String[] lines = markdown.split("\n");

        // Row 0 (header): "수신" must appear exactly once
        assertEquals(1, countOccurrences(lines[0], "수신"),
            "Merged cell '수신' should appear once. Got: " + lines[0]);

        // Row 1 (after header + separator): "경유" must appear exactly once
        assertEquals(1, countOccurrences(lines[2], "경유"),
            "Merged cell '경유' should appear once. Got: " + lines[2]);

        // Row 2: "제목" and "테스트" in separate cells
        String row2Line = lines[3];
        assertTrue(row2Line.contains("제목") && row2Line.contains("테스트"),
            "Split row should contain both cells. Got: " + row2Line);
    }

    /**
     * A 3-column table where cell (0,0) has colspan=2 should produce
     * 3 column separators per row in the header separator line,
     * and the content row should not duplicate the merged cell's content.
     *
     * Before fix: the merged cell content was written twice because
     * getCells() returns duplicated references for spanned columns.
     */
    @Test
    void testColspanCellsAreNotDuplicated() throws IOException {
        // Row 0: [A (colspan=2)] [B]   — 3 columns
        // Row 1: [C] [D] [E]
        TableBorderCell cell00 = new TableBorderCell(0, 0, 2, 1, null);
        addTextContent(cell00, "A");
        TableBorderCell cell02 = new TableBorderCell(0, 2, 1, 1, null);
        addTextContent(cell02, "B");

        TableBorderRow row0 = new TableBorderRow(0, 3, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell00; // colspan duplicate
        row0.getCells()[2] = cell02;

        TableBorderCell cell10 = new TableBorderCell(1, 0, 1, 1, null);
        addTextContent(cell10, "C");
        TableBorderCell cell11 = new TableBorderCell(1, 1, 1, 1, null);
        addTextContent(cell11, "D");
        TableBorderCell cell12 = new TableBorderCell(1, 2, 1, 1, null);
        addTextContent(cell12, "E");

        TableBorderRow row1 = new TableBorderRow(1, 3, null);
        row1.getCells()[0] = cell10;
        row1.getCells()[1] = cell11;
        row1.getCells()[2] = cell12;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0, row1}, 2, 3);
        String markdown = generateMarkdownTable(table);
        String[] lines = markdown.split("\n");

        assertTrue(lines.length >= 3, "Expected at least 3 lines, got: " + lines.length);

        // Header row: content "A" should appear once
        String headerRow = lines[0];
        assertEquals(1, countOccurrences(headerRow, "A"),
            "Merged cell content 'A' should appear exactly once in header row. Got: " + headerRow);

        // Header separator: |---|---|---|
        assertEquals(3, countOccurrences(lines[1], "---"),
            "Header separator should have 3 columns. Got: " + lines[1]);

        // Data row: |C|D|E|
        assertTrue(lines[2].contains("C") && lines[2].contains("D") && lines[2].contains("E"),
            "Data row should contain C, D, E. Got: " + lines[2]);
    }

    /**
     * A simple 2x2 table without any merged cells should work correctly.
     */
    @Test
    void testSimpleTableWithoutMergedCells() throws IOException {
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 1, null);
        addTextContent(cell00, "H1");
        TableBorderCell cell01 = new TableBorderCell(0, 1, 1, 1, null);
        addTextContent(cell01, "H2");
        TableBorderRow row0 = new TableBorderRow(0, 2, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell01;

        TableBorderCell cell10 = new TableBorderCell(1, 0, 1, 1, null);
        addTextContent(cell10, "V1");
        TableBorderCell cell11 = new TableBorderCell(1, 1, 1, 1, null);
        addTextContent(cell11, "V2");
        TableBorderRow row1 = new TableBorderRow(1, 2, null);
        row1.getCells()[0] = cell10;
        row1.getCells()[1] = cell11;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0, row1}, 2, 2);
        String markdown = generateMarkdownTable(table);
        String[] lines = markdown.split("\n");

        assertEquals(3, lines.length, "Simple 2x2 table should produce 3 lines");
        assertTrue(lines[0].contains("H1") && lines[0].contains("H2"), "Header row: " + lines[0]);
        assertEquals(2, countOccurrences(lines[1], "---"), "Separator columns: " + lines[1]);
        assertTrue(lines[2].contains("V1") && lines[2].contains("V2"), "Data row: " + lines[2]);
    }

    /**
     * A table with rowspan should not duplicate the cell content in subsequent rows.
     */
    @Test
    void testRowspanCellsAreNotDuplicated() throws IOException {
        // Row 0: [A (rowspan=2)] [B]
        // Row 1: [A (span)]      [C]
        // Row 2: [D]             [E]
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 2, null);
        addTextContent(cell00, "A");
        TableBorderCell cell01 = new TableBorderCell(0, 1, 1, 1, null);
        addTextContent(cell01, "B");
        TableBorderRow row0 = new TableBorderRow(0, 2, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell01;

        TableBorderCell cell11 = new TableBorderCell(1, 1, 1, 1, null);
        addTextContent(cell11, "C");
        TableBorderRow row1 = new TableBorderRow(1, 2, null);
        row1.getCells()[0] = cell00; // rowspan duplicate
        row1.getCells()[1] = cell11;

        TableBorderCell cell20 = new TableBorderCell(2, 0, 1, 1, null);
        addTextContent(cell20, "D");
        TableBorderCell cell21 = new TableBorderCell(2, 1, 1, 1, null);
        addTextContent(cell21, "E");
        TableBorderRow row2 = new TableBorderRow(2, 2, null);
        row2.getCells()[0] = cell20;
        row2.getCells()[1] = cell21;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0, row1, row2}, 3, 2);
        String markdown = generateMarkdownTable(table);
        String[] lines = markdown.split("\n");

        assertTrue(lines.length >= 4, "Should have 4+ lines for 3-row table");
        // Row 1 (index 2 after header+separator) should NOT contain 'A'
        String row1Line = lines[2];
        assertEquals(0, countOccurrences(row1Line, "A"),
            "Rowspan cell 'A' should not appear in row 1. Got: " + row1Line);
        assertTrue(row1Line.contains("C"), "Row 1 should contain 'C'. Got: " + row1Line);
    }

    /**
     * A {@link TableBorder} with exactly one cell holding content is a boxed passage with
     * a border around it - a highlighted excerpt or a callout, not tabular data -
     * {@code isTextBlock()} says so, and {@code TableSerializer} already reads it that
     * way for JSON ({@code "text block"} with the cell's own contents, not a one-cell
     * {@code "table"}). Before this fix, Markdown ignored that flag and wrapped every
     * {@link TableBorder} in table syntax regardless, so a callout like this one rendered
     * as a spurious `\|...\|` / `\|---\|` row instead of running prose. This goes through
     * {@code write(IObject)}, the same dispatch a real document uses, not {@code
     * writeTable} directly, so it exercises the routing decision itself.
     *
     * @see org.opendataloader.pdf.json.serializers.TableSerializer
     */
    @Test
    void testSingleCellTextBlockRendersAsPlainContentNotATable() throws IOException {
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 1, null);
        addTextContent(cell00, "This is a boxed callout, not a table.");
        TableBorderRow row0 = new TableBorderRow(0, 1, null);
        row0.getCells()[0] = cell00;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0}, 1, 1);
        assertTrue(table.isTextBlock(), "Precondition: a single non-empty cell is a text block");

        String markdown = generateMarkdownForObject(table);

        assertFalse(markdown.contains("|"),
            "A text-block TableBorder must not render as a Markdown table. Got: " + markdown);
        assertTrue(markdown.contains("This is a boxed callout, not a table."), "Got: " + markdown);
    }

    /**
     * The multi-cell case going through the same {@code write(IObject)} dispatch as
     * above must still render as a real table - the fix routes only the single-cell
     * {@code isTextBlock()} case away from {@code writeTable}, nothing else.
     */
    @Test
    void testMultiCellTableStillRendersAsATableThroughTheSameDispatch() throws IOException {
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 1, null);
        addTextContent(cell00, "H1");
        TableBorderCell cell01 = new TableBorderCell(0, 1, 1, 1, null);
        addTextContent(cell01, "H2");
        TableBorderRow row0 = new TableBorderRow(0, 2, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell01;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0}, 1, 2);
        assertFalse(table.isTextBlock(), "Precondition: two cells is not a text block");

        String markdown = generateMarkdownForObject(table);

        assertTrue(markdown.contains("|"), "A real table must still render as one. Got: " + markdown);
        assertTrue(markdown.contains("H1") && markdown.contains("H2"), "Got: " + markdown);
    }

    private String generateMarkdownForObject(org.verapdf.wcag.algorithms.entities.IObject object) throws IOException {
        File dummyPdf = tempDir.resolve("text-block-dispatch.pdf").toFile();
        Files.createFile(dummyPdf.toPath());
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateMarkdown(true);

        try (MarkdownGenerator generator = new MarkdownGenerator(dummyPdf, config)) {
            generator.write(object);
        }

        File mdFile = tempDir.resolve("text-block-dispatch.md").toFile();
        return Files.readString(mdFile.toPath()).trim();
    }

    /**
     * A "|" in the text of a cell, as in "json | markdown" in a table of option values, ended the cell: the row had
     * more cells than the header, and a viewer dropped or shifted the last ones.
     */
    @Test
    void testPipeInCellTextIsEscaped() throws IOException {
        TableBorderCell cell00 = new TableBorderCell(0, 0, 1, 1, null);
        addTextContent(cell00, "Values");
        TableBorderCell cell01 = new TableBorderCell(0, 1, 1, 1, null);
        addTextContent(cell01, "Default");
        TableBorderRow row0 = new TableBorderRow(0, 2, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell01;
        TableBorderCell cell10 = new TableBorderCell(1, 0, 1, 1, null);
        addTextContent(cell10, "json | markdown");
        TableBorderCell cell11 = new TableBorderCell(1, 1, 1, 1, null);
        addTextContent(cell11, "json");
        TableBorderRow row1 = new TableBorderRow(1, 2, null);
        row1.getCells()[0] = cell10;
        row1.getCells()[1] = cell11;
        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0, row1}, 2, 2);

        String[] lines = generateMarkdownTable(table).split("\n");

        assertEquals("|json \\| markdown|json|", lines[2]);
    }

    /** Outside a table a "|" is text and stays as it is. */
    @Test
    void testPipeOutsideTableIsNotEscaped() throws IOException {
        File dummyPdf = tempDir.resolve("test.pdf").toFile();
        Files.createFile(dummyPdf.toPath());
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateMarkdown(true);
        try (MarkdownGenerator generator = new MarkdownGenerator(dummyPdf, config)) {
            assertEquals("json | markdown", generator.getCorrectMarkdownString("json | markdown"));
        }
    }

    private void addTextContent(TableBorderCell cell, String text) {
        TextChunk chunk = new TextChunk(text);
        TextLine line = new TextLine(chunk);
        TextColumn column = new TextColumn(line);
        BoundingBox bbox = new BoundingBox(null, 0, 0, 100, 10);
        SemanticParagraph paragraph = new SemanticParagraph(bbox, List.of(column));
        cell.addContentObject(paragraph);
    }

    /**
     * --markdown-with-html emits real HTML tables. The opening cell tag used to
     * be pushed through getCorrectMarkdownString(), which HTML-escaped it while
     * the matching </td> was written raw, so every cell opened with a literal
     * "&lt;td&gt;" and the table did not render.
     */
    @Test
    void testHtmlTableCellTagsAreNotEscaped() throws IOException {
        TableBorderCell cell00 = new TableBorderCell(0, 0, 2, 1, null);
        addTextContent(cell00, "A");
        TableBorderCell cell02 = new TableBorderCell(0, 2, 1, 1, null);
        addTextContent(cell02, "B");

        TableBorderRow row0 = new TableBorderRow(0, 3, null);
        row0.getCells()[0] = cell00;
        row0.getCells()[1] = cell00;
        row0.getCells()[2] = cell02;

        TableBorder table = new TableBorder(null, new TableBorderRow[]{row0}, 1, 3);
        String markdown = generateHtmlMarkdownTable(table);

        assertFalse(markdown.contains("&lt;"),
            "No cell tag should be HTML-escaped. Got: " + markdown);
        assertTrue(markdown.contains("<td") || markdown.contains("<th"),
            "Opening cell tags should be written raw. Got: " + markdown);
        // TableBorderCell takes (row, column, rowSpan, colSpan), so the cell
        // built above spans rows, not columns. Either way the point is that the
        // span attribute reaches the output on a raw tag instead of an escaped
        // one; CI confirmed the generator emits rowspan="2" here.
        assertTrue(markdown.contains("rowspan=\"2\""),
            "The span attribute should survive on the raw tag. Got: " + markdown);
    }

    private TableBorder grid(double angle) {
        TableBorderRow[] rows = new TableBorderRow[2];
        for (int r = 0; r < rows.length; r++) {
            rows[r] = new TableBorderRow(r, 3, null);
            for (int c = 0; c < 3; c++) {
                TableBorderCell cell = new TableBorderCell(r, c, 1, 1, null);
                cell.setBoundingBox(new BoundingBox(0, c * 50, 0, c * 50 + 50, 10));
                addTextContent(cell, r + "-" + c);
                ((SemanticParagraph) cell.getContents().get(0)).getFirstLine().getFirstTextChunk().setSlantDegree(angle);
                rows[r].getCells()[c] = cell;
            }
        }
        return new TableBorder(null, rows, 2, 3);
    }

    @Test
    void continuationWithExtraFormulaIsNotARepeatedHeader() {
        TableBorder first = grid(0);
        TableBorder next = grid(0);
        assertTrue(MarkdownTableLayout.repeatsHeader(first, next));
        next.getCell(0, 1).addContentObject(new SemanticFormula(new BoundingBox(0, 0, 0, 100, 10), "x"));
        assertFalse(MarkdownTableLayout.repeatsHeader(first, next));
        assertFalse(MarkdownTableLayout.repeatsHeader(next, first));
    }

    @Test
    void formulaAndMissingPictureDoNotSplitRowsOrColumns() throws IOException {
        TableBorder table = grid(0);
        BoundingBox box = new BoundingBox(0, 0, 0, 100, 10);
        table.getCell(1, 0).addContentObject(new SemanticFormula(box, "|x|\r\n+ y"));
        table.getCell(1, 1).addContentObject(new SemanticPicture(box, 7, "Vốn | Lãi"));
        String[] lines = generateMarkdownTable(table).split("\n");
        assertEquals(3, lines.length);
        assertEquals("|1-0<br><br>$\\|x\\| + y$|1-1<br><br>Vốn \\| Lãi|1-2|", lines[2]);
    }

    @Test
    void readsBottomUpGridInLogicalOrder() throws IOException {
        assertEquals("|1-0|0-0|\n|---|---|\n|1-1|0-1|\n|1-2|0-2|", generateMarkdownTable(grid(90)));
    }

    @Test
    void mixedDirectionsDoNotTransposeTheGrid() {
        TableBorder table = grid(90);
        ((SemanticParagraph) table.getCell(1, 2).getContents().get(0)).getFirstLine().getFirstTextChunk().setSlantDegree(0);
        assertEquals(0, MarkdownTableLayout.rotation(table));
    }

    private SemanticParagraph label(String value) {
        SemanticParagraph result = new SemanticParagraph();
        result.add(new TextLine(new TextChunk(value)));
        return result;
    }

    @Test
    void continuationRequiresMatchingLabelsAndWidthsAndRespectsPageSeparators() {
        TableBorder a = grid(0);
        TableBorder b = grid(0);
        SemanticParagraph end = label("( Continued )");
        SemanticParagraph start = label("TABLE 3.1 (Continued)");
        List<List<org.verapdf.wcag.algorithms.entities.IObject>> pages = List.of(
                List.of(label("TABLE 3.1 Costs"), a, end, label("1. A footnote.")), List.of(start, b));
        MarkdownTableLayout merged = new MarkdownTableLayout();
        merged.findContinuations(pages, false);
        assertSame(b, merged.next(a));
        assertTrue(merged.skip(b) && merged.skip(start) && merged.skip(end));
        assertFalse(merged.skip(pages.get(0).get(3)));
        MarkdownTableLayout separate = new MarkdownTableLayout();
        separate.findContinuations(pages, true);
        assertSame(a, separate.header(b));
        assertFalse(separate.skip(b));
        MarkdownTableLayout unrelated = new MarkdownTableLayout();
        unrelated.findContinuations(List.of(pages.get(0), List.of(label("Table 3.2 (Continued)"), b)), false);
        assertNull(unrelated.next(a));
        b.getCell(0, 0).setBoundingBox(new BoundingBox(1, 0, 0, 33, 10));
        assertFalse(MarkdownTableLayout.compatible(a, b));
    }

    @Test
    void rendersGroupLabelAboveTheRealColumnNames() throws IOException {
        TableBorderRow[] rows = new TableBorderRow[3];
        for (int r = 0; r < rows.length; r++) {
            rows[r] = new TableBorderRow(r, 3, null);
            for (int c = 0; c < 3; c++) {
                TableBorderCell cell = new TableBorderCell(r, c, 1, 1, null);
                addTextContent(cell, r + "-" + c);
                rows[r].getCells()[c] = cell;
            }
        }
        TableBorderCell group = new TableBorderCell(0, 0, 1, 3, null);
        addTextContent(group, "Group");
        java.util.Arrays.fill(rows[0].getCells(), group);
        TableBorder table = new TableBorder(null, rows, 3, 3);
        assertEquals("Group\n\n|1-0|1-1|1-2|\n|---|---|---|\n|2-0|2-1|2-2|", generateMarkdownTable(table));
    }

    private String generateHtmlMarkdownTable(TableBorder table) throws IOException {
        File dummyPdf = tempDir.resolve("html-table.pdf").toFile();
        Files.createFile(dummyPdf.toPath());
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateMarkdown(true);

        try (MarkdownHTMLGenerator generator = new MarkdownHTMLGenerator(dummyPdf, config)) {
            generator.writeTable(table);
        }

        return Files.readString(tempDir.resolve("html-table.md")).trim();
    }

    private String generateMarkdownTable(TableBorder table) throws IOException {
        File dummyPdf = tempDir.resolve("test.pdf").toFile();
        Files.createFile(dummyPdf.toPath());
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateMarkdown(true);

        try (MarkdownGenerator generator = new MarkdownGenerator(dummyPdf, config)) {
            generator.writeTable(table);
        }

        File mdFile = tempDir.resolve("test.md").toFile();
        return Files.readString(mdFile.toPath()).trim();
    }

    private long countOccurrences(String str, String sub) {
        int count = 0;
        int idx = 0;
        while ((idx = str.indexOf(sub, idx)) != -1) {
            count++;
            idx += sub.length();
        }
        return count;
    }
}
