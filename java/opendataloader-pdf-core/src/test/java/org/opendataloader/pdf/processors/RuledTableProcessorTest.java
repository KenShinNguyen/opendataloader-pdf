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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Booktabs-style tables: rules above, under the header and below, no vertical
 * lines. Coordinates are PDF points (y grows upwards); text is 10pt high.
 */
class RuledTableProcessorTest {

    private static final double LEFT = 100;
    private static final double RIGHT = 400;
    private static final double[] COLUMNS = {110, 220, 320};

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
    }

    private static TextChunk text(String value, double left, double baseline) {
        double right = left + value.length() * 5;
        TextChunk chunk = new TextChunk(new BoundingBox(0, left, baseline - 2, right, baseline + 8),
            value, 10, baseline);
        chunk.adjustSymbolEndsToBoundingBox(null);
        return chunk;
    }

    private static LineChunk rule(double y) {
        return new LineChunk(0, LEFT, y, RIGHT, y, 0.5);
    }

    private static void row(List<IObject> contents, double baseline, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] != null) {
                contents.add(text(cells[i], COLUMNS[i], baseline));
            }
        }
    }

    /** Header row and two body rows between three rules. */
    private static List<IObject> booktabs() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(700));
        row(contents, 685, "Model", "Score", "Size");
        contents.add(rule(678));
        row(contents, 660, "Alpha", "52K", "7B");
        row(contents, 645, "Beta", "100K", "13B");
        contents.add(rule(635));
        return contents;
    }

    @Test
    void detectsBooktabsTable() {
        List<TableBorder> tables = RuledTableProcessor.detectTables(booktabs());

        assertEquals(1, tables.size());
        TableBorder table = tables.get(0);
        assertEquals(3, table.getNumberOfRows());
        assertEquals(3, table.getNumberOfColumns());
        assertEquals(700, table.getTopY(), 0.01);
        assertEquals(635, table.getBottomY(), 0.01);
    }

    @Test
    void spanningHeaderBecomesOneCell() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(720));
        // a group header over columns 1 and 2 that covers the gap between them
        contents.add(text("Training Datasets for models", 200, 705));
        contents.add(rule(698));
        row(contents, 685, "Model", "Score", "Size");
        row(contents, 660, "Alpha", "52K", "7B");
        row(contents, 645, "Beta", "100K", "13B");
        contents.add(rule(635));

        TableBorder table = RuledTableProcessor.detectTables(contents).get(0);

        assertEquals(3, table.getNumberOfColumns());
        TableBorderCell header = table.getCell(0, 1);
        assertEquals(2, header.getColSpan());
        assertTrue(table.getCell(0, 2) == header, "the spanned position holds the same cell");
    }

    @Test
    void proseBetweenRulesIsNotATable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(700));
        contents.add(text("This abstract sits in a box drawn with two rules", LEFT, 685));
        contents.add(text("and its lines have no column gaps at all here.", LEFT, 670));
        contents.add(rule(660));

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    @Test
    void chartWithGridlinesIsNotATable() {
        List<IObject> contents = booktabs();
        // a bar of a bar chart: a thick vertical line inside the "table"
        contents.add(new LineChunk(0, 250, 600, 250, 690, 12));

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    @Test
    void imageBetweenRulesIsNotATable() {
        List<IObject> contents = booktabs();
        contents.add(new ImageChunk(new BoundingBox(0, 150, 640, 300, 690)));

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    @Test
    void fullWidthRowShadingIsAllowed() {
        List<IObject> contents = booktabs();
        // header shading: a 16pt band as wide as the table
        contents.add(new LineChunk(0, LEFT, 688, RIGHT, 688, 16));

        assertEquals(1, RuledTableProcessor.detectTables(contents).size());
    }

    @Test
    void shadingFromFilledRectangleIsAllowed() {
        List<IObject> contents = booktabs();
        // a filled rectangle becomes a line whose end points sit half its
        // height inside the rectangle; only its bounding box matches the table
        contents.add(new LineChunk(0, LEFT + 8, 688, RIGHT - 8, 688, 16));

        assertEquals(1, RuledTableProcessor.detectTables(contents).size());
    }

    @Test
    void wideTitleRowDoesNotEndTheTable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(720));
        // a table title spanning most of the width, as in "Fish species on IUCN Red List"
        contents.add(text("Fish species on the IUCN Red List here", LEFT + 10, 705));
        row(contents, 685, "Model", "Score", "Size");
        row(contents, 660, "Alpha", "52K", "7B");
        row(contents, 645, "Beta", "100K", "13B");
        contents.add(rule(635));

        List<TableBorder> tables = RuledTableProcessor.detectTables(contents);

        assertEquals(1, tables.size());
        assertEquals(4, tables.get(0).getNumberOfRows());
    }

    @Test
    void rulesOfDifferentWidthDoNotFrameATable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(700));
        row(contents, 685, "Model", "Score", "Size");
        row(contents, 660, "Alpha", "52K", "7B");
        contents.add(new LineChunk(0, LEFT, 635, RIGHT - 120, 635, 0.5));

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    /** A 15pt shading band over the table row whose top edge is {@code top}. */
    private static LineChunk stripe(double left, double right, double top) {
        // a filled rectangle: end points half its height inside the rectangle
        return new LineChunk(0, left + 7.5, top - 7.5, right - 7.5, top - 7.5, 15);
    }

    /**
     * A zebra-striped table with no rules: every other 15pt row is shaded, and a thin
     * divider runs down after the first column (doc 064 of the benchmark).
     */
    private static List<IObject> zebra() {
        List<IObject> contents = new ArrayList<>();
        String[][] rows = {{null, "Foreign", "Domestic"}, {"MANILA", "2454", "6,125"}, {"CEBU", "1138", "79,500"},
            {"BATANGAS", "958", "13,196"}, {"SUBIC", "313", "136"}};
        for (int i = 0; i < rows.length; i++) {
            double top = 700 - 15 * i;
            if (i % 2 == 0) {
                contents.add(stripe(LEFT, RIGHT, top));
            }
            row(contents, top - 11, rows[i]);
            contents.add(new LineChunk(0, 200, top - 15, 200, top, 0.5));
        }
        return contents;
    }

    @Test
    void detectsZebraStripedTable() {
        List<TableBorder> tables = RuledTableProcessor.detectTables(zebra());

        assertEquals(1, tables.size());
        TableBorder table = tables.get(0);
        assertEquals(5, table.getNumberOfRows());
        assertEquals(3, table.getNumberOfColumns());
        assertEquals(700, table.getTopY(), 0.01);
        assertEquals(625, table.getBottomY(), 0.01);
    }

    @Test
    void loneShadedTitleBarIsNotATable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(stripe(LEFT, RIGHT, 700));
        row(contents, 689, "Results", "by", "year");

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    @Test
    void barsOfDifferentLengthsAreNotStripes() {
        List<IObject> contents = new ArrayList<>();
        double[] rights = {RIGHT, 300, 360, 250, 330};
        for (int i = 0; i < rights.length; i++) {
            double top = 700 - 15 * i;
            contents.add(stripe(LEFT, rights[i], top));
            row(contents, top - 11, "Label", "12", "34");
        }

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    /** A booktabs group header centred in one column, its group marked by a cmidrule. */
    private static List<IObject> groupHeader(boolean withCmidrule) {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(720));
        row(contents, 705, "Name", "Group", null);
        if (withCmidrule) {
            contents.add(new LineChunk(0, 215, 699, 395, 699, 0.5));
        }
        row(contents, 685, "Model", "Score", "Size");
        row(contents, 660, "Alpha", "52K", "7B");
        row(contents, 645, "Beta", "100K", "13B");
        contents.add(rule(635));
        return contents;
    }

    @Test
    void cmidruleWidensGroupHeaderSpan() {
        TableBorder table = RuledTableProcessor.detectTables(groupHeader(true)).get(0);

        assertEquals(3, table.getNumberOfColumns());
        TableBorderCell header = table.getCell(0, 1);
        assertEquals(2, header.getColSpan());
        assertTrue(table.getCell(0, 2) == header, "the spanned position holds the same cell");
        assertEquals(1, table.getCell(0, 0).getColSpan());
    }

    @Test
    void groupHeaderWithoutCmidruleKeepsOneColumn() {
        TableBorder table = RuledTableProcessor.detectTables(groupHeader(false)).get(0);

        assertEquals(1, table.getCell(0, 1).getColSpan());
    }

    private static void cells(List<IObject> contents, double[] columns, double baseline, String... values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                contents.add(text(values[i], columns[i], baseline));
            }
        }
    }

    /**
     * A booktabs table whose top header ("Datasets") heads two cmidrule-marked groups
     * without a rule of its own, and whose row label column has a single header label.
     */
    @Test
    void loneHeaderSpansColumnGroupsAndLabelSpansHeaderRows() {
        double[] columns = {105, 170, 230, 290, 350};
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(720));
        cells(contents, columns, 705, null, null, "Datasets", null, null);
        cells(contents, columns, 685, "Name", "Instr", null, "Align", null);
        contents.add(new LineChunk(0, 165, 678, 280, 678, 0.5));
        contents.add(new LineChunk(0, 300, 678, 398, 678, 0.5));
        cells(contents, columns, 665, null, "A", "B", "C", "D");
        contents.add(rule(658));
        cells(contents, columns, 645, "Alpha", "1", "2", "3", "4");
        cells(contents, columns, 630, "Beta", "5", "6", "7", "8");
        contents.add(rule(620));

        TableBorder table = RuledTableProcessor.detectTables(contents).get(0);

        assertEquals(5, table.getNumberOfColumns());
        TableBorderCell top = table.getCell(0, 1);
        assertEquals(4, top.getColSpan());
        assertEquals(2, table.getCell(1, 1).getColSpan());
        TableBorderCell label = table.getCell(0, 0);
        assertEquals(3, label.getRowSpan());
        assertTrue(table.getCell(2, 0) == label, "the label covers the header rows");
        assertEquals(1, table.getCell(3, 0).getRowSpan());
    }

    /**
     * Inner rules only: full-width rules under the header and between the rows,
     * column lines between the columns, no outer frame (doc 182 of the benchmark).
     */
    private static List<IObject> openGrid(boolean withColumnLines) {
        List<IObject> contents = new ArrayList<>();
        row(contents, 705, null, "OCR", "Search");
        contents.add(rule(698));
        row(contents, 685, "Pack", "Reads", "Finds");
        contents.add(rule(675));
        row(contents, 662, "Use", "Forms", "Docs");
        if (withColumnLines) {
            contents.add(new LineChunk(0, 205, 698, 205, 650, 0.5));
            contents.add(new LineChunk(0, 305, 698, 305, 650, 0.5));
        }
        return contents;
    }

    @Test
    void detectsOpenGrid() {
        List<TableBorder> tables = RuledTableProcessor.detectTables(openGrid(true));

        assertEquals(1, tables.size());
        TableBorder table = tables.get(0);
        assertEquals(3, table.getNumberOfRows());
        assertEquals(3, table.getNumberOfColumns());
        assertTrue(table.getTopY() > 713, "the header row above the first rule is part of the table");
        assertEquals(650, table.getBottomY(), 0.01);
    }

    @Test
    void openGridNeedsColumnLines() {
        for (TableBorder table : RuledTableProcessor.detectTables(openGrid(false))) {
            assertTrue(table.getTopY() < 699, "without column lines only the ruled rows can form a table");
        }
    }

    /** A filled text box around a cell's text, as slide software draws one. */
    private static LineChunk box(double left, double right, double top, double bottom) {
        double height = top - bottom;
        return new LineChunk(0, left + height / 2, (top + bottom) / 2, right - height / 2, (top + bottom) / 2, height);
    }

    private static void boxRow(List<IObject> contents, double top, String... values) {
        for (int i = 0; i < values.length; i++) {
            contents.add(box(COLUMNS[i] - 5, COLUMNS[i] + 80, top, top - 12));
            contents.add(text(values[i], COLUMNS[i], top - 9));
        }
    }

    @Test
    void detectsTextBoxGrid() {
        List<IObject> contents = new ArrayList<>();
        boxRow(contents, 700, "Stage", "Function", "Benefit");
        boxRow(contents, 680, "Create", "Projects", "Speed");
        boxRow(contents, 660, "Label", "Data", "Quality");
        boxRow(contents, 640, "Deploy", "Endpoints", "Uptime");

        TableBorder table = RuledTableProcessor.detectBoxGrid(contents);

        assertTrue(table != null);
        assertEquals(4, table.getNumberOfRows());
        assertEquals(3, table.getNumberOfColumns());
    }

    @Test
    void staggeredTextBoxesAreNotAGrid() {
        // three columns of equal boxes, as in a magazine layout, but no row lines up
        List<IObject> contents = new ArrayList<>();
        for (int i = 0; i < COLUMNS.length; i++) {
            for (int j = 0; j < 3; j++) {
                double top = 700 - 30 * j - 9 * i;
                contents.add(box(COLUMNS[i] - 5, COLUMNS[i] + 80, top, top - 24));
                contents.add(text("Story", COLUMNS[i], top - 9));
            }
        }

        assertTrue(RuledTableProcessor.detectBoxGrid(contents) == null);
    }

    /** A table left blank to fill in: a tightly set header, then row labels only (doc 165). */
    @Test
    void detectsFillInTable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(new LineChunk(0, LEFT, 720, 300, 720, 0.5));
        contents.add(text("Added", 105, 705));
        contents.add(text("cation", 137, 705));
        contents.add(text("Settling", 175, 705));
        contents.add(text("Rates", 217, 705));
        String[] labels = {"K+", "Na+", "Ca2+", "Al3+"};
        for (int i = 0; i < labels.length; i++) {
            contents.add(text(labels[i], 105, 688 - 15 * i));
        }
        contents.add(new LineChunk(0, LEFT, 625, 300, 625, 0.5));

        List<TableBorder> tables = RuledTableProcessor.detectTables(contents);

        assertEquals(1, tables.size());
        assertEquals(5, tables.get(0).getNumberOfRows());
        assertEquals(2, tables.get(0).getNumberOfColumns());
    }

    @Test
    void labelsUnderAWideHeaderCellAreNotAFillInTable() {
        List<IObject> contents = new ArrayList<>();
        contents.add(new LineChunk(0, LEFT, 720, 300, 720, 0.5));
        row(contents, 705, "Note", "Details");
        for (int i = 0; i < 4; i++) {
            // the lines reach under the second header cell: running text, not labels
            contents.add(text("this text runs on past", 110, 688 - 15 * i));
        }
        contents.add(new LineChunk(0, LEFT, 625, 300, 625, 0.5));

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    /** A booktabs table with one body row highlighted by a fill under each of its cells (doc 188). */
    @Test
    void cellByCellRowHighlightIsShadingNotAGraphic() {
        List<IObject> contents = booktabs();
        // three fills side by side, together as wide as the table
        contents.add(new LineChunk(0, LEFT, 664, 205, 664, 10));
        contents.add(new LineChunk(0, 205, 664, 305, 664, 10));
        contents.add(new LineChunk(0, 305, 664, RIGHT, 664, 10));

        assertEquals(1, RuledTableProcessor.detectTables(contents).size());
    }

    @Test
    void anOversizedGlyphDoesNotJoinRows() {
        List<IObject> contents = new ArrayList<>();
        contents.add(rule(720));
        row(contents, 705, "Model", "Size", "Type");
        contents.add(rule(698));
        String[] models = {"Alpha", "Beta", "Gamma", "Delta"};
        for (int i = 0; i < models.length; i++) {
            double baseline = 688 - 9 * i;
            row(contents, baseline, models[i], null, "Base");
            // "~" in a math font: its box reaches well into the row below
            TextChunk tilde = new TextChunk(new BoundingBox(0, 220, baseline - 6, 225, baseline + 8), "~", 10, baseline);
            tilde.adjustSymbolEndsToBoundingBox(null);
            contents.add(tilde);
            contents.add(text("7B", 227, baseline));
        }
        contents.add(rule(650));

        TableBorder table = RuledTableProcessor.detectTables(contents).get(0);

        assertEquals(5, table.getNumberOfRows());
    }

    private static List<IObject> alignedGrid(boolean centredHeader) {
        List<IObject> contents = new ArrayList<>();
        if (centredHeader) {
            contents.add(text("Tube", 125, 705));
            contents.add(text("Water", 225, 705));
            contents.add(text("Glucose", 330, 705));
        } else {
            contents.add(text("Tube", 100, 705));
            contents.add(text("Water", 200, 705));
            contents.add(text("Glucose", 300, 705));
        }
        String[][] rows = {{"1", "8 ml", "6 ml"}, {"2", "12 ml", "0 ml"}, {"3", "6 ml", "6 ml"}, {"4", "2 ml", "6 ml"}};
        for (int i = 0; i < rows.length; i++) {
            contents.add(text(rows[i][0], 100, 688 - 15 * i));
            contents.add(text(rows[i][1], 200, 688 - 15 * i));
            contents.add(text(rows[i][2], 300, 688 - 15 * i));
        }
        return contents;
    }

    @Test
    void detectsBorderlessAlignedGridWithItsHeader() {
        for (boolean centred : new boolean[]{true, false}) {
            List<TableBorder> tables = RuledTableProcessor.detectAlignedGrids(alignedGrid(centred), new ArrayList<>());

            assertEquals(1, tables.size());
            assertEquals(5, tables.get(0).getNumberOfRows(), "header row included, centred=" + centred);
            assertEquals(3, tables.get(0).getNumberOfColumns());
        }
    }

    @Test
    void columnsOfRunningTextAreNotAnAlignedGrid() {
        List<IObject> contents = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            // three columns of prose: every cell far wider than a table cell
            contents.add(text("text text text text text text text text text text text text text", 20, 700 - 12 * i));
            contents.add(text("text text text text text text text text text text text text text", 360, 700 - 12 * i));
            contents.add(text("text text text text text text text text text text text text text", 700, 700 - 12 * i));
        }

        assertTrue(RuledTableProcessor.detectAlignedGrids(contents, new ArrayList<>()).isEmpty());
    }

    /** A header set so tightly that its words run from column to column (doc 117). */
    @Test
    void tightHeaderIsSplitAtTheDataColumns() {
        List<IObject> contents = new ArrayList<>();
        contents.add(text("Saccharometer", 100, 705));
        contents.add(text("Water", 168, 705));
        contents.add(text("Glucose", 240, 705));
        String[][] rows = {{"2", "24 ml", "0 ml"}, {"3", "12 ml", "12 ml"}, {"4", "4 ml", "12 ml"}};
        for (int i = 0; i < rows.length; i++) {
            contents.add(text(rows[i][0], 100, 688 - 15 * i));
            contents.add(text(rows[i][1], 168, 688 - 15 * i));
            contents.add(text(rows[i][2], 240, 688 - 15 * i));
        }

        List<TableBorder> tables = RuledTableProcessor.detectAlignedGrids(contents, new ArrayList<>());

        assertEquals(1, tables.size());
        assertEquals(4, tables.get(0).getNumberOfRows());
    }

    /** Rows of wrapped cells of different heights, parted by rules only; the last row is open. */
    private static List<IObject> ruledRows() {
        List<IObject> contents = new ArrayList<>();
        for (double y : new double[]{700, 630, 560, 490}) {
            contents.add(rule(y));
        }
        for (int row = 0; row < 4; row++) {
            double top = 688 - 70 * row;
            String[] use = {"Narrowing", "Use when one term", "gives too many", "hits, most of", "them irrelevant"};
            for (int i = 0; i < use.length; i++) {
                contents.add(text(use[i], 105, top - 12 * i));
            }
            contents.add(text("buffalo or bison", 220, top));
            contents.add(text("Searches either", 320, top));
        }
        return contents;
    }

    @Test
    void detectsWrappedRowsPartedByRules() {
        List<TableBorder> tables = RuledTableProcessor.detectTables(ruledRows());

        assertEquals(1, tables.size());
        assertEquals(4, tables.get(0).getNumberOfRows(), "the open row below the last rule belongs to the table");
        assertEquals(3, tables.get(0).getNumberOfColumns());
    }

    @Test
    void cellsWithTheirOwnListsStayInOneRow() {
        List<IObject> contents = new ArrayList<>();
        for (double y : new double[]{700, 670, 480}) {
            contents.add(rule(y));
        }
        contents.add(text("Traditional", 200, 688));
        contents.add(text("Informal", 300, 688));
        contents.add(text("logic course", 200, 676));
        contents.add(text("logic course", 300, 676));
        contents.add(text("Recommended", 105, 658));
        contents.add(text("Optional", 105, 468));
        for (int i = 0; i < 15; i++) {
            if (i < 6) {
                contents.add(text("Chapter " + (i + 1), 200, 658 - 12 * i));
            }
            contents.add(text("Section " + (i + 1), 300, 658 - 12 * i));
        }
        contents.add(text("Chapter 9", 200, 468));
        contents.add(text("Section 9", 300, 468));

        List<TableBorder> tables = RuledTableProcessor.detectTables(contents);

        assertEquals(1, tables.size());
        assertEquals(3, tables.get(0).getNumberOfRows(), "header, recommended and optional material");
        assertEquals(3, tables.get(0).getNumberOfColumns());
    }

    @Test
    void aTintedPanelBehindTheRowsIsNotAFigure() {
        List<IObject> contents = ruledRows();
        contents.add(0, new LineChunk(0, 250, 400, 250, 705, 310));

        assertEquals(1, RuledTableProcessor.detectTables(contents).size());
    }

    @Test
    void proseBetweenRepeatedRulesIsNotATable() {
        List<IObject> contents = new ArrayList<>();
        for (double y : new double[]{700, 660, 620, 580}) {
            contents.add(rule(y));
        }
        for (int row = 0; row < 3; row++) {
            contents.add(text("A quotation set between two rules across the page", 105, 688 - 40 * row));
            contents.add(text("and it goes on over a second line of plain text.", 105, 676 - 40 * row));
        }

        assertTrue(RuledTableProcessor.detectTables(contents).isEmpty());
    }

    @Test
    void rowsWithEmptyCellsStayInTheAlignedGrid() {
        List<IObject> contents = alignedGrid(false);
        contents.add(text("5", 100, 628));
        contents.add(text("4 ml", 300, 628));
        contents.add(text("6", 100, 613));
        contents.add(text("9 ml", 200, 613));
        contents.add(text("8 ml", 300, 613));

        List<TableBorder> tables = RuledTableProcessor.detectAlignedGrids(contents, new ArrayList<>());

        assertEquals(1, tables.size());
        assertEquals(7, tables.get(0).getNumberOfRows());
        assertEquals(3, tables.get(0).getNumberOfColumns());
    }

    /** A header reaching over the next column's cells must not end the grid at the first row with an empty cell. */
    @Test
    void aHeaderWiderThanItsColumnDoesNotSplitTheGrid() {
        List<IObject> contents = new ArrayList<>();
        contents.add(text("Category", 100, 705));
        contents.add(text("Dewey Decimal", 160, 705));
        contents.add(text("Category", 270, 705));
        String[][] rows = {{"Music", "780-789", "Law"}, {"Arts", "700-799", "Maps"}, {"History: General and", null, "Science"},
            {"Old World", "930-999", "Medicine"}, {"Religion", "200-299", "Naval"}};
        for (int i = 0; i < rows.length; i++) {
            contents.add(text(rows[i][0], 90, 688 - 15 * i));
            if (rows[i][1] != null) {
                contents.add(text(rows[i][1], 200, 688 - 15 * i));
            }
            contents.add(text(rows[i][2], 270, 688 - 15 * i));
        }

        List<TableBorder> tables = RuledTableProcessor.detectAlignedGrids(contents, new ArrayList<>());

        assertEquals(1, tables.size());
        assertEquals(5, tables.get(0).getNumberOfRows());
    }
}
