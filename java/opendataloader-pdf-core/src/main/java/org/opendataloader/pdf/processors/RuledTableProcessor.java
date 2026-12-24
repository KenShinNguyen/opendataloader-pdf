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

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Detects tables drawn with horizontal rules only: the "booktabs" layout of
 * scientific papers and many reports, with a rule above the table, an
 * optional one under the header and one below the last row, but no vertical
 * lines.
 *
 * <p>veraPDF's border detection needs a grid of horizontal and vertical lines,
 * and the cluster method rarely groups such tables either, so their cells came
 * out as loose paragraphs. This processor finds a stack of full-width rules
 * with the same left and right ends, splits the text between them into rows
 * (text lines) and columns (vertical gaps that the rows share), and adds the
 * resulting grid to the page's {@code TableBordersCollection}. The usual
 * {@link TableBorderProcessor} pass then moves the text into the cells, as it
 * does for bordered tables. A table that overlaps one veraPDF already found is
 * left to veraPDF.
 *
 * <p>Zebra-striped tables, which have shaded rows instead of rules, are found
 * the same way: the top and bottom edges of shading bands of one width,
 * stacked with at most a plain row between them, stand in for the rules.
 */
public class RuledTableProcessor extends AbstractTableProcessor {

    /** Thicker "lines" are filled bands (cell shading), not rules. */
    private static final double MAX_RULE_THICKNESS = 2.0;
    private static final double MIN_RULE_LENGTH = 60.0;
    /** Rule pieces on one baseline closer than this are one rule (cmidrule gaps). */
    private static final double RULE_JOIN_GAP = 12.0;
    private static final double SAME_Y_EPSILON = 1.5;
    /** Frame rules of one table start and end within this distance of each other. */
    private static final double FRAME_END_EPSILON = 6.0;
    /** Frame rules further apart than this are not one table. */
    private static final double MAX_FRAME_GAP = 450.0;
    /** A gap between words wider than this many text heights separates cells. */
    private static final double CELL_GAP_RATIO = 0.8;
    private static final double MIN_COLUMN_GAP = 2.0;
    /** At least this share of rows must have two or more cells. */
    private static final double MIN_MULTI_CELL_ROWS_RATIO = 0.5;
    /** A one-cell line at least this share of the table width is running text. */
    private static final double MIN_PROSE_WIDTH_RATIO = 0.7;
    private static final double GRID_STEP = 0.5;
    private static final int CELL_CUT_COST = 1000;
    /** Thicker horizontal fills are panels or bars, not row shading. */
    private static final double MAX_BAND_THICKNESS = 40.0;
    /** Zebra bands are at most this many band heights apart (one plain row between). */
    private static final double MAX_BAND_GAP_RATIO = 1.5;
    /** A header line further above a grid's first rule than this many line heights is not part of it. */
    private static final double OPEN_HEADER_GAP_RATIO = 1.5;
    /** Text boxes of a box grid: taller than a rule, at most this tall, at least this wide. */
    private static final double MAX_BOX_HEIGHT = 120.0;
    private static final double MIN_BOX_WIDTH = 30.0;
    /** Boxes of one box-grid column share their left and right edges within this distance. */
    private static final double BOX_EDGE_EPSILON = 0.5;
    private static final int MIN_BOX_COLUMNS = 3;
    private static final int MIN_BOX_ROWS = 3;
    /** A chunk taller than this many times its line does not widen the line. */
    private static final double MAX_LINE_GROWTH = 1.3;
    /** A fill-in table has at least this many label rows of at most this many words, aligned within this. */
    private static final int MIN_FILL_IN_ROWS = 3;
    private static final int MAX_FILL_IN_LABEL_WORDS = 4;
    private static final double FILL_IN_ALIGN_TOLERANCE = 3.0;
    /** The gap splitting a fill-in table's header is at least this many times the usual word gap. */
    private static final double FILL_IN_GAP_RATIO = 2.5;
    /** Borderless aligned grids: cells split by gaps wider than this many line heights. */
    private static final double ALIGNED_CELL_GAP_RATIO = 1.5;
    /** A grid cell is at most this many line heights wide (about 24 characters). */
    private static final double ALIGNED_MAX_CELL_WIDTH_RATIO = 12.0;
    private static final int ALIGNED_MIN_COLUMNS = 3;
    private static final int ALIGNED_MIN_ROWS = 3;
    private static final double ALIGNED_TOLERANCE = 3.0;
    /** Grid rows are at most this many line heights apart. */
    private static final double ALIGNED_MAX_ROW_GAP_RATIO = 2.5;
    /** Rows at the top of a table that may hold column-group headers. */
    private static final int MAX_HEADER_ROWS = 4;

    /**
     * Also looks at pages whose text alone does not look tabular but that draw two or
     * more horizontal lines: a ruled table with few cells per row (a table left blank
     * to fill in) has no wide gaps between words for the text check to notice.
     */
    @Override
    public void processTables(List<List<IObject>> contents) {
        List<Integer> pageNumbers = new ArrayList<>(getPagesWithPossibleTables(contents));
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            if (!pageNumbers.contains(pageNumber) && countHorizontalLines(contents.get(pageNumber)) >= 2) {
                pageNumbers.add(pageNumber);
            }
        }
        Collections.sort(pageNumbers);
        processTables(contents, pageNumbers);
    }

    private static int countHorizontalLines(List<IObject> contents) {
        int count = 0;
        for (IObject content : contents) {
            if (content instanceof LineChunk && ((LineChunk) content).isHorizontalLine()) {
                count++;
            }
        }
        return count;
    }

    @Override
    protected List<List<TableBorder>> getTables(List<List<IObject>> contents, List<Integer> pageNumbers) {
        List<List<TableBorder>> tables = new ArrayList<>();
        for (int pageNumber : pageNumbers) {
            tables.add(detectTables(contents.get(pageNumber)));
        }
        return tables;
    }

    /**
     * Detects rule-framed tables among one page's contents.
     *
     * @param contents the page contents (text chunks and line chunks)
     * @return the detected tables, with empty cells
     */
    static List<TableBorder> detectTables(List<IObject> contents) {
        List<double[]> bands = zebraBands(contents);
        List<Rule> rules = collectRules(contents, bands);
        List<TableBorder> result = new ArrayList<>();
        boolean[] used = new boolean[rules.size()];
        result.addAll(detectOpenGrids(contents, rules, used));
        TableBorder boxGrid = detectBoxGrid(contents);
        if (boxGrid != null) {
            result.add(boxGrid);
        }
        // rules are sorted top to bottom (descending y)
        for (int start = 0; start < rules.size(); start++) {
            if (used[start]) {
                continue;
            }
            Rule top = rules.get(start);
            List<Rule> frame = new ArrayList<>();
            frame.add(top);
            for (int next = start + 1; next < rules.size(); next++) {
                Rule candidate = rules.get(next);
                if (!top.hasSameEnds(candidate)) {
                    continue;
                }
                Rule previous = frame.get(frame.size() - 1);
                if (previous.y - candidate.y > MAX_FRAME_GAP) {
                    break;
                }
                // Once a table is framed, a band with a prose line (a caption or
                // paragraph before the next table) ends it. Before that, a wide
                // one-cell line is a table title or spanning header, and a band
                // that is not tabular on its own does not end the frame either:
                // the region from the top rule is judged as a whole.
                List<Line> band = collectLines(contents, previous.y, candidate.y, top.left, top.right);
                if (band.isEmpty() || (frame.size() > 1 && containsProse(band, top.right - top.left))) {
                    break;
                }
                if (looksTabular(collectLines(contents, top.y, candidate.y, top.left, top.right))) {
                    frame.add(candidate);
                    used[next] = true;
                } else if (frame.size() > 1) {
                    break;
                }
            }
            if (frame.size() < 2) {
                continue;
            }
            Rule bottom = frame.get(frame.size() - 1);
            TableBorder table = buildTable(contents, top, bottom, bands);
            if (table != null) {
                used[start] = true;
                result.add(table);
            }
        }
        for (TableBorder table : detectRuledRows(contents, rules, bands)) {
            // a table found in one or a few of the rows is a wrapped row taken for a table,
            // and so is one that puts every line of a cell's own list in a row
            boolean ragged = hasRaggedRow(contents, table);
            if (result.stream().allMatch(found -> !overlap(found, table) || isPieceOf(found, table)
                || ragged && isInside(found, table))) {
                result.removeIf(found -> overlap(found, table));
                result.add(table);
            }
        }
        return result;
    }

    private static boolean isPieceOf(TableBorder piece, TableBorder table) {
        return piece.getTopY() <= table.getTopY() + SAME_Y_EPSILON
            && piece.getBottomY() >= table.getBottomY() - SAME_Y_EPSILON
            && piece.getTopY() - piece.getBottomY() < MAX_PIECE_RATIO * (table.getTopY() - table.getBottomY());
    }

    private static boolean isInside(TableBorder piece, TableBorder table) {
        return piece.getTopY() <= table.getTopY() + SAME_Y_EPSILON
            && piece.getBottomY() >= table.getBottomY() - SAME_Y_EPSILON;
    }

    /**
     * Whether some row holds cells that each list their own entries ("Chapter 3 / Chapter 4 /
     * ..." beside a list twice as long): every cell fills its lines from the top without a
     * gap, the row label is shorter than the lists, and the lists end on different lines. The
     * lines of a group of ordinary rows are filled alike in all data columns.
     */
    private static boolean hasRaggedRow(List<IObject> contents, TableBorder table) {
        int columns = table.getNumberOfColumns();
        if (columns < 3) {
            return false;
        }
        double[] edges = new double[columns + 1];
        for (int column = 0; column < columns; column++) {
            edges[column] = table.getLeftX(column);
        }
        edges[columns] = table.getRightX(columns - 1);
        boolean ragged = false;
        for (TableBorderRow row : table.getRows()) {
            if (row.getRowNumber() == 0) {
                continue;
            }
            List<Line> lines = collectLines(contents, row.getTopY(), row.getBottomY(), edges[0], edges[columns]);
            int[] filled = new int[columns];
            for (int index = 0; index < lines.size(); index++) {
                boolean[] cells = filledColumns(lines.get(index), edges);
                for (int column = 0; column < columns; column++) {
                    if (cells[column] && filled[column]++ != index) {
                        return false;
                    }
                }
            }
            int shortest = Integer.MAX_VALUE;
            int longest = 0;
            for (int column = 1; column < columns; column++) {
                shortest = Math.min(shortest, filled[column]);
                longest = Math.max(longest, filled[column]);
            }
            ragged |= filled[0] < shortest && longest - shortest >= MIN_RAGGED_LINES;
        }
        return ragged;
    }

    private static boolean overlap(TableBorder first, TableBorder second) {
        return first.getBottomY() < second.getTopY() && first.getTopY() > second.getBottomY()
            && first.getLeftX() < second.getRightX() && first.getRightX() > second.getLeftX();
    }

    /** Rules that part the rows of one table, at least this many. */
    private static final int MIN_ROW_RULES = 3;
    /** A table that fills less than this share of the ruled rows is only a piece of them. */
    private static final double MAX_PIECE_RATIO = 0.6;
    /** A row of wrapped cells is at most this many lines high. */
    private static final int MAX_ROW_LINES = 20;
    /** Cells that list their own entries differ by at least this many lines within one row. */
    private static final int MIN_RAGGED_LINES = 4;
    /** Column gaps shared by all rows are at least this many line heights wide. */
    private static final double ROW_COLUMN_GAP_RATIO = 0.65;
    /** Lines of one open row are less than this many line heights apart. */
    private static final double OPEN_ROW_GAP_RATIO = 1.0;

    /**
     * Tables whose cells wrap over several lines, with a rule between the rows and nothing
     * else drawn ("Narrowing a Search ... | buffalo and bison | Searches for citations
     * ..."). The cells of a row are set on their own line spacing, so the lines of a row
     * do not line up and the search for one-line rows above finds nothing. The rows are
     * the bands between the rules, and the columns are the vertical gaps that every band
     * shares. The first and the last row may be open: text above the first rule or below
     * the last one that keeps to the same columns.
     */
    static List<TableBorder> detectRuledRows(List<IObject> contents, List<Rule> rules, List<double[]> bands) {
        List<TableBorder> result = new ArrayList<>();
        boolean[] seen = new boolean[rules.size()];
        for (int start = 0; start < rules.size(); start++) {
            if (seen[start]) {
                continue;
            }
            Rule top = rules.get(start);
            List<Rule> group = new ArrayList<>();
            List<List<Line>> rows = new ArrayList<>();
            group.add(top);
            for (int next = start + 1; next < rules.size(); next++) {
                Rule candidate = rules.get(next);
                if (!top.hasSameEnds(candidate)) {
                    continue;
                }
                List<Line> row = collectLines(contents, group.get(group.size() - 1).y, candidate.y, top.left, top.right);
                if (row.isEmpty() || row.size() > MAX_ROW_LINES * 2 || containsProse(row, top.right - top.left)) {
                    break;
                }
                seen[next] = true;
                group.add(candidate);
                rows.add(row);
            }
            Rule bottom = group.get(group.size() - 1);
            // a tinted panel behind the whole table and lines between its columns are no figure
            if (group.size() < MIN_ROW_RULES
                || containsGraphics(contents, top.y, bottom.y, top.left, top.right, bands, true)) {
                continue;
            }
            double[] columnEdges = sharedColumns(rows, top.left, top.right);
            if (columnEdges == null) {
                continue;
            }
            List<Line> above = openRow(collectLines(contents, top.y + MAX_FRAME_GAP, top.y, top.left, top.right),
                top.y, columnEdges, true);
            List<Line> below = openRow(collectLines(contents, bottom.y, bottom.y - MAX_FRAME_GAP, top.left, top.right),
                bottom.y, columnEdges, false);
            List<Double> rowEdges = new ArrayList<>();
            for (Line line : above) {
                widen(columnEdges, line);
            }
            for (Line line : below) {
                widen(columnEdges, line);
            }
            if (!above.isEmpty()) {
                rowEdges.add(above.stream().mapToDouble(line -> line.top).max().getAsDouble() + SAME_Y_EPSILON);
            }
            group.forEach(rule -> rowEdges.add(rule.y));
            if (!below.isEmpty()) {
                rowEdges.add(below.stream().mapToDouble(line -> line.bottom).min().getAsDouble() - SAME_Y_EPSILON);
            }
            result.add(plainGrid(top.pageNumber, rowEdges, columnEdges));
        }
        return result;
    }

    /** Column edges of the vertical gaps that no word of any row touches, or null when the rows are not a table. */
    private static double[] sharedColumns(List<List<Line>> rows, double left, double right) {
        List<double[]> covered = new ArrayList<>();
        double height = 0;
        for (List<Line> row : rows) {
            for (Line line : row) {
                height = Math.max(height, lineHeight(line));
                line.words.forEach(word -> covered.add(word.clone()));
            }
        }
        covered.sort(Comparator.comparingDouble(word -> word[0]));
        List<double[]> columns = new ArrayList<>();
        for (double[] word : covered) {
            double[] last = columns.isEmpty() ? null : columns.get(columns.size() - 1);
            if (last != null && word[0] - last[1] < ROW_COLUMN_GAP_RATIO * height) {
                last[1] = Math.max(last[1], word[1]);
            } else {
                columns.add(word);
            }
        }
        if (columns.size() < 2) {
            return null;
        }
        double[] edges = new double[columns.size() + 1];
        // text may start a little outside the rules; its first letter must not be cut off
        edges[0] = Math.min(left, columns.get(0)[0] - SAME_Y_EPSILON);
        for (int column = 1; column < columns.size(); column++) {
            edges[column] = (columns.get(column - 1)[1] + columns.get(column)[0]) / 2;
        }
        edges[columns.size()] = Math.max(right, columns.get(columns.size() - 1)[1] + SAME_Y_EPSILON);
        boolean wrapped = false;
        int[] filledRows = new int[columns.size()];
        for (List<Line> row : rows) {
            // the corner above the row labels may be empty, everything below it is labelled
            boolean header = row == rows.get(0) && rows.size() > 1;
            int[] lines = new int[columns.size()];
            for (Line line : row) {
                boolean[] filled = filledColumns(line, edges);
                for (int column = 0; column < filled.length; column++) {
                    lines[column] += filled[column] ? 1 : 0;
                }
            }
            int filled = 0;
            int most = 0;
            for (int column = 0; column < lines.length; column++) {
                filled += lines[column] > 0 ? 1 : 0;
                filledRows[column] += lines[column] > 0 ? 1 : 0;
                most = Math.max(most, lines[column]);
            }
            if (lines[0] == 0 && !header || filled < 2 || most > MAX_ROW_LINES) {
                return null;
            }
            wrapped |= most > 1;
        }
        for (int filled : filledRows) {
            if (2 * filled < rows.size()) {
                return null;
            }
        }
        return wrapped ? edges : null;
    }

    /**
     * The lines of a row that has no rule on its outer side: next to the rule, close to
     * each other, every word inside one column. Its first line has two or more cells; a
     * title above the table has one.
     */
    private static List<Line> openRow(List<Line> lines, double ruleY, double[] columnEdges, boolean above) {
        List<Line> row = new ArrayList<>();
        double edge = ruleY;
        for (int step = 0; step < lines.size() && row.size() < 2 * MAX_ROW_LINES; step++) {
            Line line = lines.get(above ? lines.size() - 1 - step : step);
            double gap = above ? line.bottom - edge : edge - line.top;
            double limit = lineHeight(line) * (row.isEmpty() ? OPEN_HEADER_GAP_RATIO : OPEN_ROW_GAP_RATIO);
            boolean inside = line.segments.stream()
                .allMatch(cell -> columnAt(cell[0], columnEdges) == columnAt(cell[1], columnEdges));
            if (gap > limit || !inside) {
                break;
            }
            row.add(line);
            edge = above ? Math.max(edge, line.top) : Math.min(edge, line.bottom);
        }
        if (above) {
            while (!row.isEmpty() && filledCount(row.get(row.size() - 1), columnEdges) < 2) {
                row.remove(row.size() - 1);
            }
        } else if (!row.isEmpty() && filledCount(row.get(0), columnEdges) < 2) {
            row.clear();
        }
        return row;
    }

    private static void widen(double[] columnEdges, Line line) {
        int last = columnEdges.length - 1;
        for (double[] word : line.words) {
            columnEdges[0] = Math.min(columnEdges[0], word[0] - SAME_Y_EPSILON);
            columnEdges[last] = Math.max(columnEdges[last], word[1] + SAME_Y_EPSILON);
        }
    }

    private static int filledCount(Line line, double[] columnEdges) {
        int count = 0;
        for (boolean filled : filledColumns(line, columnEdges)) {
            count += filled ? 1 : 0;
        }
        return count;
    }

    private static TableBorder plainGrid(Integer pageNumber, List<Double> rowEdges, double[] columnEdges) {
        int rowCount = rowEdges.size() - 1;
        int columnCount = columnEdges.length - 1;
        TableBorder table = new TableBorder(rowCount, columnCount);
        table.setBoundingBox(new BoundingBox(pageNumber, columnEdges[0], rowEdges.get(rowCount),
            columnEdges[columnCount], rowEdges.get(0)));
        for (int row = 0; row < rowCount; row++) {
            TableBorderRow tableRow = new TableBorderRow(row, columnCount, 0L);
            tableRow.setBoundingBox(new BoundingBox(pageNumber, columnEdges[0], rowEdges.get(row + 1),
                columnEdges[columnCount], rowEdges.get(row)));
            table.getRows()[row] = tableRow;
            for (int column = 0; column < columnCount; column++) {
                TableBorderCell cell = new TableBorderCell(row, column, 1, 1, 0L);
                cell.setSemanticType(row == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                cell.setBoundingBox(new BoundingBox(pageNumber, columnEdges[column], rowEdges.get(row + 1),
                    columnEdges[column + 1], rowEdges.get(row)));
                tableRow.getCells()[column] = cell;
            }
        }
        table.calculateCoordinatesUsingBoundingBoxesOfRowsAndColumns();
        return table;
    }

    /**
     * Borderless tables: three or more consecutive lines, each made of the same number
     * (three or more) of short cells set apart by wide gaps, whose cells start or end at
     * the same x positions, with an optional header line above that has as many cells
     * (centred headers need not line up with the data). Columns of running text are
     * kept out by the cell width limit, lines inside tables already found are skipped.
     */
    static List<TableBorder> detectAlignedGrids(List<IObject> contents, List<TableBorder> found) {
        List<TableBorder> result = new ArrayList<>();
        List<Line> lines = collectLines(contents, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
        List<List<double[]>> cells = new ArrayList<>();
        for (Line line : lines) {
            cells.add(gridCells(line, found));
        }
        for (int start = 0; start < lines.size(); ) {
            GridRows rows = cells.get(start) == null ? null : gridRows(lines, cells, start, found);
            GridRows below = rows == null || start + 1 >= lines.size() || cells.get(start + 1) == null
                ? null : gridRows(lines, cells, start + 1, found);
            // A header set wider than its column stops the rows below it early; it is then
            // no guide to the columns.
            TableBorder table = rows == null || !rows.isGrid() || (below != null && below.isGrid() && below.end > rows.end)
                ? null : buildAlignedGrid(lines, rows.spans, start, rows.end);
            if (table != null) {
                result.add(table);
                start = rows.end;
            } else {
                start++;
            }
        }
        return result;
    }

    /** The rows of a possible grid from its first line on, and the columns they give. */
    private static final class GridRows {
        double[][] spans;
        int start;
        int end;
        /** Rows with a cell in every column, and those of them on the edges of the first row's cells. */
        int fullRows = 1;
        int alignedRows = 1;

        boolean isGrid() {
            return alignedRows >= ALIGNED_MIN_ROWS && fullRows >= MIN_FULL_ROWS_RATIO * (end - start);
        }
    }

    /**
     * Rows with every cell fix the columns; rows with some cells empty may stand between
     * and after them, as long as each cell keeps to one of those columns.
     */
    private static GridRows gridRows(List<Line> lines, List<List<double[]>> cells, int start, List<TableBorder> found) {
        GridRows rows = new GridRows();
        double[][] spans = cells.get(start).stream().map(double[]::clone).toArray(double[][]::new);
        rows.spans = spans;
        rows.start = start;
        rows.end = start + 1;
        while (rows.end < lines.size() && lines.get(rows.end - 1).bottom - lines.get(rows.end).top
                <= ALIGNED_MAX_ROW_GAP_RATIO * lineHeight(lines.get(rows.end))) {
            double[][] row = fitRow(lines.get(rows.end), spans, found);
            if (cells.get(rows.end) != null && sameColumns(cells.get(start), cells.get(rows.end))) {
                row = cells.get(rows.end).toArray(new double[0][]);
                rows.alignedRows++;
            }
            if (row == null) {
                break;
            }
            rows.fullRows += Arrays.stream(row).allMatch(Objects::nonNull) ? 1 : 0;
            for (int column = 0; column < spans.length; column++) {
                if (row[column] != null) {
                    spans[column][0] = Math.min(spans[column][0], row[column][0]);
                    spans[column][1] = Math.max(spans[column][1], row[column][1]);
                }
            }
            rows.end++;
        }
        return rows;
    }

    /** At least this share of an aligned grid's rows must have a cell in every column. */
    private static final double MIN_FULL_ROWS_RATIO = 0.4;

    /**
     * The line's cells by column of the grid, null where the row is empty, or null when the
     * line is no row of it: it has two or more cells, each over one column only, at least
     * half of them on the column's edge.
     */
    private static double[][] fitRow(Line line, double[][] spans, List<TableBorder> found) {
        List<double[]> cells = lineCells(line, found);
        double[][] row = cells == null ? null : fitCells(cells, spans);
        if (row != null || insideTable(line, found)) {
            return row;
        }
        // A long cell can come close to the next one: part the words where a column starts.
        List<double[]> parted = new ArrayList<>();
        int previous = -1;
        for (double[] word : line.words) {
            int column = spans.length - 1;
            while (column > 0 && word[0] < spans[column][0] - ALIGNED_TOLERANCE) {
                column--;
            }
            if (column == previous) {
                parted.get(parted.size() - 1)[1] = word[1];
            } else {
                if (previous >= 0 && word[0] - parted.get(parted.size() - 1)[1] < MIN_PARTED_GAP_RATIO * lineHeight(line)) {
                    return null;
                }
                parted.add(word.clone());
                previous = column;
            }
        }
        return fitCells(parted, spans);
    }

    /** A gap where a known column starts is a cell gap from this many line heights on. */
    private static final double MIN_PARTED_GAP_RATIO = 0.5;

    private static double[][] fitCells(List<double[]> cells, double[][] spans) {
        if (cells.size() < 2 || cells.size() > spans.length) {
            return null;
        }
        double[][] row = new double[spans.length][];
        int aligned = 0;
        int previous = -1;
        for (double[] cell : cells) {
            int column = -1;
            for (int index = 0; index < spans.length; index++) {
                if (cell[0] < spans[index][1] + ALIGNED_TOLERANCE && cell[1] > spans[index][0] - ALIGNED_TOLERANCE) {
                    if (column >= 0) {
                        return null;
                    }
                    column = index;
                }
            }
            if (column <= previous) {
                return null;
            }
            previous = column;
            row[column] = cell;
            if (Math.abs(cell[0] - spans[column][0]) <= ALIGNED_TOLERANCE
                || Math.abs(cell[1] - spans[column][1]) <= ALIGNED_TOLERANCE) {
                aligned++;
            }
        }
        return 2 * aligned >= cells.size() ? row : null;
    }

    private static boolean insideTable(Line line, List<TableBorder> found) {
        return found.stream().anyMatch(table -> line.top > table.getBottomY() && line.bottom < table.getTopY());
    }

    private static double lineHeight(Line line) {
        return line.top - line.bottom;
    }

    /** The line's cells as {left, right}, or null when it is not a grid row. */
    private static List<double[]> gridCells(Line line, List<TableBorder> found) {
        List<double[]> cells = lineCells(line, found);
        return cells == null || cells.size() < ALIGNED_MIN_COLUMNS ? null : cells;
    }

    /** The line's short cells as {left, right}, or null when one is too wide or a table holds the line. */
    private static List<double[]> lineCells(Line line, List<TableBorder> found) {
        if (insideTable(line, found)) {
            return null;
        }
        double height = lineHeight(line);
        List<double[]> cells = new ArrayList<>();
        for (double[] word : line.words) {
            double[] last = cells.isEmpty() ? null : cells.get(cells.size() - 1);
            if (last != null && word[0] - last[1] < ALIGNED_CELL_GAP_RATIO * height) {
                last[1] = Math.max(last[1], word[1]);
            } else {
                cells.add(new double[]{word[0], word[1]});
            }
        }
        for (double[] cell : cells) {
            if (cell[1] - cell[0] > ALIGNED_MAX_CELL_WIDTH_RATIO * height) {
                return null;
            }
        }
        return cells;
    }

    private static boolean sameColumns(List<double[]> first, List<double[]> other) {
        if (first.size() != other.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            double[] a = first.get(index);
            double[] b = other.get(index);
            if (Math.abs(a[0] - b[0]) > ALIGNED_TOLERANCE && Math.abs(a[1] - b[1]) > ALIGNED_TOLERANCE) {
                return false;
            }
        }
        return true;
    }

    private static TableBorder buildAlignedGrid(List<Line> lines, double[][] spans, int start, int end) {
        int columnCount = spans.length;
        // a header line just above with one cell per column, each between its neighbours
        int first = start;
        if (start > 0) {
            Line above = lines.get(start - 1);
            List<double[]> header = headerCells(above, spans);
            if (header != null && above.bottom - lines.get(start).top
                <= ALIGNED_MAX_ROW_GAP_RATIO * lineHeight(lines.get(start))) {
                boolean fits = true;
                for (int column = 0; column < columnCount; column++) {
                    double center = (header.get(column)[0] + header.get(column)[1]) / 2;
                    fits &= (column == 0 || center > spans[column - 1][1])
                        && (column == columnCount - 1 || center < spans[column + 1][0]);
                    // a header reaching over the cells of the next column cannot share its edge
                    fits &= column == 0 || Math.min(spans[column][0], header.get(column)[0])
                        > Math.max(spans[column - 1][1], header.get(column - 1)[1]);
                }
                if (fits) {
                    first = start - 1;
                    for (int column = 0; column < columnCount; column++) {
                        spans[column][0] = Math.min(spans[column][0], header.get(column)[0]);
                        spans[column][1] = Math.max(spans[column][1], header.get(column)[1]);
                    }
                }
            }
        }
        for (int column = 1; column < columnCount; column++) {
            if (spans[column][0] <= spans[column - 1][1]) {
                return null;
            }
        }
        double left = spans[0][0] - SAME_Y_EPSILON;
        double right = spans[columnCount - 1][1] + SAME_Y_EPSILON;
        double[] columnEdges = new double[columnCount + 1];
        columnEdges[0] = left;
        for (int column = 1; column < columnCount; column++) {
            columnEdges[column] = (spans[column - 1][1] + spans[column][0]) / 2;
        }
        columnEdges[columnCount] = right;
        List<Double> rowEdges = new ArrayList<>();
        rowEdges.add(lines.get(first).top + SAME_Y_EPSILON);
        for (int row = first + 1; row < end; row++) {
            rowEdges.add((lines.get(row - 1).bottom + lines.get(row).top) / 2);
        }
        rowEdges.add(lines.get(end - 1).bottom - SAME_Y_EPSILON);
        return plainGrid(lines.get(first).chunks.get(0).getPageNumber(), rowEdges, columnEdges);
    }

    /**
     * A header line's cells, one per column: its gap-separated cells when there are as
     * many as columns (centred headers), else its words grouped by the data column they
     * start in, when no word reaches into the next column (tightly set headers that
     * start where their columns do).
     */
    private static List<double[]> headerCells(Line line, double[][] spans) {
        int columnCount = spans.length;
        double height = lineHeight(line);
        List<double[]> cells = new ArrayList<>();
        for (double[] word : line.words) {
            double[] last = cells.isEmpty() ? null : cells.get(cells.size() - 1);
            if (last != null && word[0] - last[1] < ALIGNED_CELL_GAP_RATIO * height) {
                last[1] = Math.max(last[1], word[1]);
            } else {
                cells.add(new double[]{word[0], word[1]});
            }
        }
        if (cells.size() == columnCount) {
            return cells;
        }
        double[][] grouped = new double[columnCount][];
        for (double[] word : line.words) {
            int column = columnCount - 1;
            while (column > 0 && word[0] < spans[column][0] - ALIGNED_TOLERANCE) {
                column--;
            }
            if (word[0] < spans[0][0] - ALIGNED_TOLERANCE
                || (column + 1 < columnCount && word[1] > spans[column + 1][0] - ALIGNED_TOLERANCE)) {
                return null;
            }
            grouped[column] = grouped[column] == null ? word.clone()
                : new double[]{Math.min(grouped[column][0], word[0]), Math.max(grouped[column][1], word[1])};
        }
        List<double[]> result = new ArrayList<>();
        for (double[] cell : grouped) {
            if (cell == null) {
                return null;
            }
            result.add(cell);
        }
        return result;
    }

    /**
     * Tables drawn with inner rules only: full-width rules between the rows and
     * vertical lines between the columns, but no outer frame (a "tic-tac-toe" grid,
     * common in slides and brochures). The header row sits above the first rule and
     * the last row below the last one, so their extent comes from the column lines
     * or, where these stop at the rules, from the text lines that fit the columns.
     */
    static List<TableBorder> detectOpenGrids(List<IObject> contents, List<Rule> rules, boolean[] used) {
        List<TableBorder> result = new ArrayList<>();
        List<double[]> verticals = verticalRules(contents);
        if (verticals.size() < 2) {
            return result;
        }
        for (int start = 0; start < rules.size(); start++) {
            if (used[start]) {
                continue;
            }
            Rule top = rules.get(start);
            List<Integer> group = new ArrayList<>();
            group.add(start);
            for (int next = start + 1; next < rules.size(); next++) {
                if (!used[next] && top.hasSameEnds(rules.get(next))) {
                    group.add(next);
                }
            }
            if (group.size() < 2) {
                continue;
            }
            Rule last = rules.get(group.get(group.size() - 1));
            TableBorder table = buildOpenGrid(contents, rules, group, verticals, top, last);
            if (table != null) {
                for (int index : group) {
                    used[index] = true;
                }
                result.add(table);
            }
        }
        return result;
    }

    /**
     * A table laid out as text boxes (slides exported to PDF): every cell is a filled
     * box around its text, and the boxes of one column share their left and right
     * edges exactly. The grid lines, if any, are part of a picture behind the boxes.
     * Rows are split where a horizontal gutter crosses all columns but at most one (a
     * cell spanning rows); a box crossing such gutters spans those rows.
     *
     * @return the table, or null when the page has no such grid
     */
    static TableBorder detectBoxGrid(List<IObject> contents) {
        List<double[]> boxes = new ArrayList<>();
        Integer pageNumber = null;
        for (IObject content : contents) {
            if (content instanceof LineChunk && ((LineChunk) content).isHorizontalLine()) {
                double height = content.getTopY() - content.getBottomY();
                double width = content.getRightX() - content.getLeftX();
                if (height > MAX_RULE_THICKNESS && height <= MAX_BOX_HEIGHT && width >= MIN_BOX_WIDTH
                    && holdsText(contents, content)) {
                    // left, right, top, bottom
                    boxes.add(new double[]{content.getLeftX(), content.getRightX(), content.getTopY(),
                        content.getBottomY()});
                    pageNumber = content.getPageNumber();
                }
            }
        }
        // columns: box edges shared by at least MIN_BOX_ROWS boxes
        List<List<double[]>> columns = new ArrayList<>();
        for (double[] box : boxes) {
            List<double[]> column = null;
            for (List<double[]> candidate : columns) {
                double[] first = candidate.get(0);
                if (Math.abs(first[0] - box[0]) <= BOX_EDGE_EPSILON && Math.abs(first[1] - box[1]) <= BOX_EDGE_EPSILON) {
                    column = candidate;
                    break;
                }
            }
            if (column == null) {
                column = new ArrayList<>();
                columns.add(column);
            }
            boolean duplicate = false;
            for (double[] other : column) {
                duplicate |= Math.abs(other[2] - box[2]) <= SAME_Y_EPSILON && Math.abs(other[3] - box[3]) <= SAME_Y_EPSILON;
            }
            if (!duplicate) {
                column.add(box);
            }
        }
        columns.removeIf(column -> column.size() < MIN_BOX_ROWS);
        columns.sort(Comparator.comparingDouble(column -> column.get(0)[0]));
        for (int index = 1; index < columns.size(); index++) {
            if (columns.get(index).get(0)[0] < columns.get(index - 1).get(0)[1]) {
                return null;
            }
        }
        if (columns.size() < MIN_BOX_COLUMNS) {
            return null;
        }
        double top = Double.NEGATIVE_INFINITY;
        double bottom = Double.POSITIVE_INFINITY;
        for (List<double[]> column : columns) {
            for (double[] box : column) {
                top = Math.max(top, box[2]);
                bottom = Math.min(bottom, box[3]);
            }
        }
        // gutters: runs of y where all columns but at most one are free
        int columnCount = columns.size();
        List<Double> rowLines = new ArrayList<>();
        rowLines.add(top + SAME_Y_EPSILON);
        List<Double> ys = new ArrayList<>();
        List<Integer> freeCounts = new ArrayList<>();
        for (double y = top - GRID_STEP; y > bottom; y -= GRID_STEP) {
            int free = 0;
            for (List<double[]> column : columns) {
                boolean covered = false;
                for (double[] box : column) {
                    covered |= y < box[2] && y > box[3];
                }
                if (!covered) {
                    free++;
                }
            }
            ys.add(y);
            freeCounts.add(free);
        }
        // within each gutter, the row line goes in the middle of its longest stretch
        // with the most free columns
        int fullGutters = 0;
        for (int start = 0; start < ys.size(); ) {
            if (freeCounts.get(start) < columnCount - 1) {
                start++;
                continue;
            }
            int end = start;
            int most = 0;
            while (end < ys.size() && freeCounts.get(end) >= columnCount - 1) {
                most = Math.max(most, freeCounts.get(end));
                end++;
            }
            int bestStart = start;
            int bestLength = 0;
            for (int index = start; index < end; ) {
                if (freeCounts.get(index) != most) {
                    index++;
                    continue;
                }
                int stretchEnd = index;
                while (stretchEnd < end && freeCounts.get(stretchEnd) == most) {
                    stretchEnd++;
                }
                if (stretchEnd - index > bestLength) {
                    bestStart = index;
                    bestLength = stretchEnd - index;
                }
                index = stretchEnd;
            }
            rowLines.add((ys.get(bestStart) + ys.get(bestStart + bestLength - 1)) / 2);
            if (most == columnCount) {
                fullGutters++;
            }
            start = end;
        }
        rowLines.add(bottom - SAME_Y_EPSILON);
        int rowCount = rowLines.size() - 1;
        if (rowCount < MIN_BOX_ROWS || fullGutters < MIN_BOX_ROWS - 1) {
            return null;
        }
        double left = columns.get(0).get(0)[0] - SAME_Y_EPSILON;
        double right = columns.get(columnCount - 1).get(0)[1] + SAME_Y_EPSILON;
        double[] columnEdges = new double[columnCount + 1];
        columnEdges[0] = left;
        for (int index = 1; index < columnCount; index++) {
            columnEdges[index] = (columns.get(index - 1).get(0)[1] + columns.get(index).get(0)[0]) / 2;
        }
        columnEdges[columnCount] = right;
        // per column, the last row a box starting in a row spans to
        int[][] rowSpanEnd = new int[rowCount][columnCount];
        for (int row = 0; row < rowCount; row++) {
            for (int column = 0; column < columnCount; column++) {
                rowSpanEnd[row][column] = row;
            }
        }
        for (int column = 0; column < columnCount; column++) {
            for (double[] box : columns.get(column)) {
                int first = -1;
                int last = -1;
                for (int row = 0; row < rowCount; row++) {
                    double rowHeight = rowLines.get(row) - rowLines.get(row + 1);
                    double overlap = Math.min(box[2], rowLines.get(row)) - Math.max(box[3], rowLines.get(row + 1));
                    if (overlap > rowHeight / 2) {
                        if (first < 0) {
                            first = row;
                        }
                        last = row;
                    }
                }
                if (first >= 0) {
                    rowSpanEnd[first][column] = Math.max(rowSpanEnd[first][column], last);
                }
            }
        }
        TableBorder table = new TableBorder(rowCount, columnCount);
        table.setBoundingBox(new BoundingBox(pageNumber, left, rowLines.get(rowCount), right, rowLines.get(0)));
        for (int row = 0; row < rowCount; row++) {
            TableBorderRow tableRow = new TableBorderRow(row, columnCount, 0L);
            tableRow.setBoundingBox(new BoundingBox(pageNumber, left, rowLines.get(row + 1), right, rowLines.get(row)));
            table.getRows()[row] = tableRow;
        }
        for (int row = 0; row < rowCount; row++) {
            for (int column = 0; column < columnCount; column++) {
                if (table.getRows()[row].getCells()[column] != null) {
                    continue;
                }
                int lastRow = rowSpanEnd[row][column];
                TableBorderCell cell = new TableBorderCell(row, column, lastRow - row + 1, 1, 0L);
                cell.setSemanticType(row == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                cell.setBoundingBox(new BoundingBox(pageNumber, columnEdges[column], rowLines.get(lastRow + 1),
                    columnEdges[column + 1], rowLines.get(row)));
                for (int covered = row; covered <= lastRow; covered++) {
                    table.getRows()[covered].getCells()[column] = cell;
                }
            }
        }
        table.calculateCoordinatesUsingBoundingBoxesOfRowsAndColumns();
        return table;
    }

    /** Whether some text chunk's centre lies inside the box. */
    private static boolean holdsText(List<IObject> contents, IObject box) {
        for (IObject content : contents) {
            if (content instanceof TextChunk && !((TextChunk) content).isWhiteSpaceChunk()) {
                double centerX = (content.getLeftX() + content.getRightX()) / 2;
                double centerY = (content.getTopY() + content.getBottomY()) / 2;
                if (centerX > box.getLeftX() && centerX < box.getRightX()
                    && centerY < box.getTopY() && centerY > box.getBottomY()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Thin vertical lines as {x, top, bottom}. */
    private static List<double[]> verticalRules(List<IObject> contents) {
        List<double[]> verticals = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof LineChunk) {
                LineChunk line = (LineChunk) content;
                if (line.isVerticalLine() && line.getWidth() <= MAX_RULE_THICKNESS) {
                    verticals.add(new double[]{(line.getStartX() + line.getEndX()) / 2,
                        Math.max(line.getStartY(), line.getEndY()), Math.min(line.getStartY(), line.getEndY())});
                }
            }
        }
        return verticals;
    }

    private static TableBorder buildOpenGrid(List<IObject> contents, List<Rule> rules, List<Integer> group,
                                             List<double[]> verticals, Rule top, Rule last) {
        double left = top.left;
        double right = top.right;
        // column lines: strictly inside the rules, crossing all of them
        List<double[]> dividers = new ArrayList<>();
        for (double[] vertical : verticals) {
            if (vertical[0] > left + FRAME_END_EPSILON && vertical[0] < right - FRAME_END_EPSILON
                && vertical[1] >= top.y - FRAME_END_EPSILON && vertical[2] <= last.y + FRAME_END_EPSILON) {
                dividers.add(vertical);
            }
        }
        dividers.sort(Comparator.comparingDouble(v -> v[0]));
        List<Double> columnLines = new ArrayList<>();
        double upper = top.y;
        double lower = last.y;
        for (double[] divider : dividers) {
            if (columnLines.isEmpty() || divider[0] - columnLines.get(columnLines.size() - 1) > MIN_COLUMN_GAP) {
                columnLines.add(divider[0]);
            }
            upper = Math.max(upper, divider[1]);
            lower = Math.min(lower, divider[2]);
        }
        if (columnLines.size() < 2) {
            return null;
        }
        double[] columnEdges = new double[columnLines.size() + 2];
        columnEdges[0] = left;
        for (int i = 0; i < columnLines.size(); i++) {
            columnEdges[i + 1] = columnLines.get(i);
        }
        columnEdges[columnEdges.length - 1] = right;
        if (upper - top.y <= FRAME_END_EPSILON) {
            upper = headerTop(contents, top.y, left, right, columnEdges);
        }
        List<Double> rowLines = new ArrayList<>();
        rowLines.add(upper);
        for (int index : group) {
            double y = rules.get(index).y;
            if (y < rowLines.get(rowLines.size() - 1) - FRAME_END_EPSILON && y > lower + FRAME_END_EPSILON) {
                rowLines.add(y);
            }
        }
        rowLines.add(lower);
        int rowCount = rowLines.size() - 1;
        int columnCount = columnEdges.length - 1;
        if (rowCount < 2 || containsGraphics(contents, upper, lower, left, right, List.of(), true)) {
            return null;
        }
        // every row and every column holds text
        boolean[] rowFilled = new boolean[rowCount];
        boolean[] columnFilled = new boolean[columnCount];
        for (IObject content : contents) {
            if (!(content instanceof TextChunk) || ((TextChunk) content).isWhiteSpaceChunk()) {
                continue;
            }
            double centerX = (content.getLeftX() + content.getRightX()) / 2;
            double centerY = (content.getTopY() + content.getBottomY()) / 2;
            if (centerX <= left || centerX >= right || centerY >= upper || centerY <= lower) {
                continue;
            }
            for (int row = 0; row < rowCount; row++) {
                if (centerY < rowLines.get(row) && centerY > rowLines.get(row + 1)) {
                    rowFilled[row] = true;
                }
            }
            columnFilled[columnAt(centerX, columnEdges)] = true;
        }
        for (boolean filled : rowFilled) {
            if (!filled) {
                return null;
            }
        }
        for (boolean filled : columnFilled) {
            if (!filled) {
                return null;
            }
        }
        Integer pageNumber = top.pageNumber;
        TableBorder table = new TableBorder(rowCount, columnCount);
        table.setBoundingBox(new BoundingBox(pageNumber, left, lower, right, upper));
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            double rowTop = rowLines.get(rowNumber);
            double rowBottom = rowLines.get(rowNumber + 1);
            TableBorderRow row = new TableBorderRow(rowNumber, columnCount, 0L);
            row.setBoundingBox(new BoundingBox(pageNumber, left, rowBottom, right, rowTop));
            table.getRows()[rowNumber] = row;
            for (int columnNumber = 0; columnNumber < columnCount; columnNumber++) {
                TableBorderCell cell = new TableBorderCell(rowNumber, columnNumber, 1, 1, 0L);
                cell.setSemanticType(rowNumber == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                cell.setBoundingBox(new BoundingBox(pageNumber, columnEdges[columnNumber], rowBottom,
                    columnEdges[columnNumber + 1], rowTop));
                row.getCells()[columnNumber] = cell;
            }
        }
        table.calculateCoordinatesUsingBoundingBoxesOfRowsAndColumns();
        return table;
    }

    /**
     * Top of the header row above a grid's first rule: the text lines just above the
     * rule whose cells each stay inside one column, with at least two of them.
     */
    private static double headerTop(List<IObject> contents, double ruleY, double left, double right,
                                    double[] columnEdges) {
        List<Line> lines = collectLines(contents, ruleY + MAX_FRAME_GAP, ruleY, left, right);
        double top = ruleY;
        double bottom = ruleY;
        for (int index = lines.size() - 1; index >= 0; index--) {
            Line line = lines.get(index);
            double height = line.top - line.bottom;
            if (bottom - line.top > Math.max(height, 2 * SAME_Y_EPSILON) * OPEN_HEADER_GAP_RATIO
                || line.segments.size() < 2) {
                break;
            }
            for (double[] segment : line.segments) {
                if (columnAt(segment[0], columnEdges) != columnAt(segment[1], columnEdges)) {
                    return top;
                }
            }
            top = line.top + SAME_Y_EPSILON;
            bottom = line.bottom;
        }
        return top;
    }

    private static List<Rule> collectRules(List<IObject> contents, List<double[]> bands) {
        List<Rule> pieces = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof LineChunk) {
                LineChunk line = (LineChunk) content;
                if (line.isHorizontalLine() && line.getWidth() <= MAX_RULE_THICKNESS) {
                    double left = Math.min(line.getStartX(), line.getEndX());
                    double right = Math.max(line.getStartX(), line.getEndX());
                    pieces.add(new Rule(line.getPageNumber(), left, right, (line.getStartY() + line.getEndY()) / 2));
                }
            }
        }
        Integer pageNumber = null;
        for (IObject content : contents) {
            if (content instanceof LineChunk) {
                pageNumber = content.getPageNumber();
                break;
            }
        }
        pieces.addAll(bandEdges(bands, pageNumber));
        pieces.sort(Comparator.comparingDouble((Rule r) -> -r.y).thenComparingDouble(r -> r.left));
        List<Rule> rules = new ArrayList<>();
        for (Rule piece : pieces) {
            Rule last = rules.isEmpty() ? null : rules.get(rules.size() - 1);
            if (last != null && Math.abs(last.y - piece.y) <= SAME_Y_EPSILON
                && piece.left - last.right <= RULE_JOIN_GAP) {
                last.right = Math.max(last.right, piece.right);
            } else {
                rules.add(piece);
            }
        }
        rules.removeIf(rule -> rule.right - rule.left < MIN_RULE_LENGTH);
        return rules;
    }

    /**
     * Row edges of a zebra-striped table, which has no rules: shading bands of one
     * width, stacked with at most a plain row between them. The top and bottom edge of
     * each band act as rules, so the frame search above treats the stripes like a
     * ruled table. A lone band (a title bar) or bands of different widths (a bar
     * chart) give nothing.
     */
    static List<double[]> zebraBands(List<IObject> contents) {
        List<double[]> pieces = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof LineChunk) {
                LineChunk line = (LineChunk) content;
                if (line.isHorizontalLine() && line.getWidth() > MAX_RULE_THICKNESS
                    && line.getWidth() <= MAX_BAND_THICKNESS) {
                    // left, right, top, bottom
                    pieces.add(new double[]{content.getLeftX(), content.getRightX(),
                        content.getTopY(), content.getBottomY()});
                }
            }
        }
        List<double[]> striped = new ArrayList<>();
        if (pieces.size() < 2) {
            return striped;
        }
        // Widest first, so a cell's inset fill joins the band it sits in.
        pieces.sort(Comparator.comparingDouble((double[] b) -> -(b[2] - b[3])).thenComparingDouble(b -> -b[2]));
        List<double[]> bands = new ArrayList<>();
        for (double[] piece : pieces) {
            double[] joined = null;
            for (double[] band : bands) {
                double overlap = Math.min(band[2], piece[2]) - Math.max(band[3], piece[3]);
                if (overlap >= 0.8 * Math.min(band[2] - band[3], piece[2] - piece[3])
                    && piece[0] - band[1] <= RULE_JOIN_GAP && band[0] - piece[1] <= RULE_JOIN_GAP) {
                    joined = band;
                    break;
                }
            }
            if (joined != null) {
                joined[0] = Math.min(joined[0], piece[0]);
                joined[1] = Math.max(joined[1], piece[1]);
            } else {
                bands.add(piece.clone());
            }
        }
        bands.removeIf(band -> band[1] - band[0] < MIN_RULE_LENGTH);
        for (double[] band : bands) {
            double height = band[2] - band[3];
            for (double[] other : bands) {
                if (other == band || Math.abs(other[0] - band[0]) > FRAME_END_EPSILON
                    || Math.abs(other[1] - band[1]) > FRAME_END_EPSILON) {
                    continue;
                }
                double gap = Math.max(other[3] - band[2], band[3] - other[2]);
                if (gap >= -SAME_Y_EPSILON && gap <= MAX_BAND_GAP_RATIO * height) {
                    striped.add(band);
                    break;
                }
            }
        }
        return striped;
    }

    private static List<Rule> bandEdges(List<double[]> bands, Integer pageNumber) {
        List<Rule> edges = new ArrayList<>();
        for (double[] band : bands) {
            edges.add(new Rule(pageNumber, band[0], band[1], band[2]));
            edges.add(new Rule(pageNumber, band[0], band[1], band[3]));
        }
        return edges;
    }

    private static boolean insideBand(IObject content, List<double[]> bands) {
        for (double[] band : bands) {
            if (content.getLeftX() >= band[0] - SAME_Y_EPSILON && content.getRightX() <= band[1] + SAME_Y_EPSILON
                && content.getTopY() <= band[2] + SAME_Y_EPSILON && content.getBottomY() >= band[3] - SAME_Y_EPSILON) {
                return true;
            }
        }
        return false;
    }

    /** Text lines whose middle lies between the two rules and inside [left, right]. */
    private static List<Line> collectLines(List<IObject> contents, double topY, double bottomY,
                                           double left, double right) {
        List<TextChunk> chunks = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof TextChunk) {
                TextChunk chunk = (TextChunk) content;
                if (chunk.isEmpty() || chunk.isWhiteSpaceChunk()) {
                    continue;
                }
                double centerY = (chunk.getTopY() + chunk.getBottomY()) / 2;
                double centerX = (chunk.getLeftX() + chunk.getRightX()) / 2;
                if (centerY < topY && centerY > bottomY && centerX > left - 2 && centerX < right + 2) {
                    chunks.add(chunk);
                }
            }
        }
        chunks.sort(Comparator.comparingDouble((TextChunk c) -> -(c.getTopY() + c.getBottomY()) / 2));
        List<Line> lines = new ArrayList<>();
        for (TextChunk chunk : chunks) {
            Line line = lines.isEmpty() ? null : lines.get(lines.size() - 1);
            double centerY = (chunk.getTopY() + chunk.getBottomY()) / 2;
            if (line != null && centerY <= line.top && centerY >= line.bottom) {
                line.add(chunk);
            } else {
                lines.add(new Line(chunk));
            }
        }
        for (Line line : lines) {
            line.buildSegments();
        }
        return lines;
    }

    /**
     * Whether anything but thin horizontal rules and full-width row shading is
     * drawn between the rules:
     * bars, vertical lines or images mean a chart (whose gridlines look like
     * table rules) or a figure, not a rule-framed table.
     */
    private static boolean containsGraphics(List<IObject> contents, double topY, double bottomY,
                                            double left, double right, List<double[]> bands) {
        return containsGraphics(contents, topY, bottomY, left, right, bands, false);
    }

    /**
     * @param columnLines whether thin vertical lines are the table's column dividers
     */
    private static boolean containsGraphics(List<IObject> contents, double topY, double bottomY,
                                            double left, double right, List<double[]> bands,
                                            boolean columnLines) {
        boolean striped = false;
        for (double[] band : bands) {
            if (band[2] <= topY + SAME_Y_EPSILON && band[3] >= bottomY - SAME_Y_EPSILON
                && Math.abs(band[0] - left) <= FRAME_END_EPSILON && Math.abs(band[1] - right) <= FRAME_END_EPSILON) {
                striped = true;
                break;
            }
        }
        for (IObject content : contents) {
            boolean graphic = content instanceof ImageChunk;
            if (content instanceof LineChunk) {
                LineChunk line = (LineChunk) content;
                boolean rule = line.isHorizontalLine() && line.getWidth() <= MAX_RULE_THICKNESS;
                // a band as wide as the table is row shading; horizontal bar-chart
                // bars have varying lengths
                // Either the end points or the bounding box may match the table:
                // a stroked band's box is widened by its line caps, a filled
                // rectangle's end points are moved in by half its height.
                double startX = Math.min(line.getStartX(), line.getEndX());
                double endX = Math.max(line.getStartX(), line.getEndX());
                boolean shading = line.isHorizontalLine()
                    && ((Math.abs(startX - left) <= FRAME_END_EPSILON
                        || Math.abs(content.getLeftX() - left) <= FRAME_END_EPSILON)
                    && (Math.abs(endX - right) <= FRAME_END_EPSILON
                        || Math.abs(content.getRightX() - right) <= FRAME_END_EPSILON)
                    || isRowShadingPiece(contents, content, left, right));
                // In a zebra-striped table, the stripes' cell fills and thin column
                // dividers belong to the table.
                boolean stripe = striped && (insideBand(content, bands)
                    || (!line.isHorizontalLine() && line.getWidth() <= MAX_RULE_THICKNESS));
                boolean divider = columnLines && line.isVerticalLine() && line.getWidth() <= MAX_RULE_THICKNESS;
                // a fill behind the whole grid is the slide or page background
                boolean background = columnLines && content.getLeftX() <= left && content.getRightX() >= right
                    && content.getTopY() >= topY && content.getBottomY() <= bottomY;
                graphic = !rule && !shading && !stripe && !divider && !background;
            }
            if (!graphic) {
                continue;
            }
            // overlap, not containment: chart bars often start below the band
            double overlapY = Math.min(content.getTopY(), topY - SAME_Y_EPSILON)
                - Math.max(content.getBottomY(), bottomY + SAME_Y_EPSILON);
            double overlapX = Math.min(content.getRightX(), right) - Math.max(content.getLeftX(), left);
            if (overlapY > 0 && overlapX > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a horizontal fill is one cell of a highlighted row: the fills on its band
     * (same top and bottom), placed side by side, cover the table from edge to edge.
     */
    private static boolean isRowShadingPiece(List<IObject> contents, IObject piece, double left, double right) {
        List<double[]> spans = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof LineChunk && ((LineChunk) content).isHorizontalLine()
                && Math.abs(content.getTopY() - piece.getTopY()) <= SAME_Y_EPSILON
                && Math.abs(content.getBottomY() - piece.getBottomY()) <= SAME_Y_EPSILON) {
                spans.add(new double[]{content.getLeftX(), content.getRightX()});
            }
        }
        spans.sort(Comparator.comparingDouble(span -> span[0]));
        double reached = left + FRAME_END_EPSILON;
        for (double[] span : spans) {
            if (span[0] > reached + SAME_Y_EPSILON) {
                break;
            }
            reached = Math.max(reached, span[1]);
        }
        return spans.size() > 1 && spans.get(0)[0] >= left - FRAME_END_EPSILON
            && reached >= right - FRAME_END_EPSILON && spans.get(spans.size() - 1)[1] <= right + FRAME_END_EPSILON;
    }

    private static boolean containsProse(List<Line> lines, double tableWidth) {
        for (Line line : lines) {
            if (line.segments.size() == 1) {
                double[] segment = line.segments.get(0);
                if (segment[1] - segment[0] >= tableWidth * MIN_PROSE_WIDTH_RATIO) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean looksTabular(List<Line> lines) {
        if (isFillInTable(lines)) {
            return true;
        }
        int multiCell = 0;
        for (Line line : lines) {
            if (line.segments.size() >= 2) {
                multiCell++;
            }
        }
        return multiCell > 0 && multiCell >= lines.size() * MIN_MULTI_CELL_ROWS_RATIO;
    }

    /**
     * A table left blank to fill in: a header row with two or more cells, then short
     * row labels under its first cell, the other columns empty ("K+", "Na+" under
     * "Added cation", nothing yet under "Settling Rates").
     */
    static boolean isFillInTable(List<Line> lines) {
        if (lines.size() < MIN_FILL_IN_ROWS + 1) {
            return false;
        }
        if (lines.get(0).segments.size() < 2) {
            splitFillInHeader(lines);
            if (lines.get(0).segments.size() < 2) {
                return false;
            }
        }
        double[] firstHeader = lines.get(0).segments.get(0);
        double secondHeaderLeft = lines.get(0).segments.get(1)[0];
        for (Line line : lines.subList(1, lines.size())) {
            if (line.segments.size() != 1) {
                return false;
            }
            double[] label = line.segments.get(0);
            if (Math.abs(label[0] - firstHeader[0]) > FILL_IN_ALIGN_TOLERANCE || label[1] >= secondHeaderLeft
                || line.words.size() > MAX_FILL_IN_LABEL_WORDS) {
                return false;
            }
        }
        return true;
    }

    /**
     * Splits a fill-in table's header, set too tightly for its cells to separate, at its
     * widest word gap: the gap must clearly stand out from the others and lie right of
     * every row label below.
     */
    private static void splitFillInHeader(List<Line> lines) {
        Line header = lines.get(0);
        if (header.segments.size() != 1 || header.words.size() < 3) {
            return;
        }
        double labelsRight = Double.NEGATIVE_INFINITY;
        for (Line line : lines.subList(1, lines.size())) {
            for (double[] segment : line.segments) {
                labelsRight = Math.max(labelsRight, segment[1]);
            }
        }
        List<Double> gaps = new ArrayList<>();
        int widest = -1;
        for (int index = 1; index < header.words.size(); index++) {
            double gap = header.words.get(index)[0] - header.words.get(index - 1)[1];
            gaps.add(gap);
            if (widest < 0 || gap > gaps.get(widest - 1)) {
                widest = index;
            }
        }
        double widestGap = gaps.get(widest - 1);
        List<Double> others = new ArrayList<>(gaps);
        others.remove(widest - 1);
        Collections.sort(others);
        double median = others.get(others.size() / 2);
        if (widestGap < FILL_IN_GAP_RATIO * median || header.words.get(widest)[0] <= labelsRight) {
            return;
        }
        double[] segment = header.segments.get(0);
        header.segments.clear();
        header.segments.add(new double[]{segment[0], header.words.get(widest - 1)[1]});
        header.segments.add(new double[]{header.words.get(widest)[0], segment[1]});
    }

    private static TableBorder buildTable(List<IObject> contents, Rule top, Rule bottom, List<double[]> bands) {
        double left = top.left;
        double right = top.right;
        List<Line> lines = collectLines(contents, top.y, bottom.y, left, right);
        if (lines.size() < 2 || !looksTabular(lines) || containsGraphics(contents, top.y, bottom.y, left, right, bands)) {
            return null;
        }
        List<Double> separators = findColumnSeparators(lines, left, right);
        if (separators.isEmpty()) {
            return null;
        }
        int rowCount = lines.size();
        int columnCount = separators.size() + 1;
        double[] columnEdges = new double[columnCount + 1];
        columnEdges[0] = left;
        for (int i = 0; i < separators.size(); i++) {
            columnEdges[i + 1] = separators.get(i);
        }
        columnEdges[columnCount] = right;
        double[] rowEdges = new double[rowCount + 1];
        rowEdges[0] = top.y;
        for (int i = 1; i < rowCount; i++) {
            rowEdges[i] = (lines.get(i - 1).bottom + lines.get(i).top) / 2;
        }
        rowEdges[rowCount] = bottom.y;

        List<double[]> partialRules = partialRules(contents, top.y, bottom.y, left, right);

        int[][] spanEnds = new int[rowCount][];
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            spanEnds[rowNumber] = columnSpans(lines.get(rowNumber), columnEdges);
            double belowY = rowNumber + 1 < rowCount ? lines.get(rowNumber + 1).top : bottom.y;
            groupHeaderSpans(lines.get(rowNumber), lines.get(rowNumber).bottom, belowY, partialRules,
                columnEdges, spanEnds[rowNumber]);
        }
        boolean[][] filled = new boolean[rowCount][];
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            filled[rowNumber] = filledColumns(lines.get(rowNumber), columnEdges);
        }
        spanLoneHeadersOverGroups(spanEnds, filled);
        int[] rowSpanEnd = headerRowSpans(spanEnds, filled);

        Integer pageNumber = top.pageNumber;
        TableBorder table = new TableBorder(rowCount, columnCount);
        table.setBoundingBox(new BoundingBox(pageNumber, left, bottom.y, right, top.y));
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            TableBorderRow row = new TableBorderRow(rowNumber, columnCount, 0L);
            row.setBoundingBox(new BoundingBox(pageNumber, left, rowEdges[rowNumber + 1], right, rowEdges[rowNumber]));
            table.getRows()[rowNumber] = row;
        }
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            TableBorderRow row = table.getRows()[rowNumber];
            int[] spanEnd = spanEnds[rowNumber];
            for (int columnNumber = 0; columnNumber < columnCount; ) {
                int lastColumn = spanEnd[columnNumber];
                if (row.getCells()[columnNumber] != null) {
                    columnNumber = lastColumn + 1;
                    continue;
                }
                int lastRow = rowNumber == 0 && lastColumn == columnNumber ? rowSpanEnd[columnNumber] : rowNumber;
                TableBorderCell cell = new TableBorderCell(rowNumber, columnNumber, lastRow - rowNumber + 1,
                    lastColumn - columnNumber + 1, 0L);
                cell.setSemanticType(rowNumber == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                cell.setBoundingBox(new BoundingBox(pageNumber, columnEdges[columnNumber],
                    rowEdges[lastRow + 1], columnEdges[lastColumn + 1], rowEdges[rowNumber]));
                for (int coveredRow = rowNumber; coveredRow <= lastRow; coveredRow++) {
                    for (int covered = columnNumber; covered <= lastColumn; covered++) {
                        table.getRows()[coveredRow].getCells()[covered] = cell;
                    }
                }
                columnNumber = lastColumn + 1;
            }
        }
        table.calculateCoordinatesUsingBoundingBoxesOfRowsAndColumns();
        return table;
    }

    /**
     * Rule pieces inside the table that are shorter than it: the "cmidrules" a booktabs
     * table draws under a header that groups several columns.
     *
     * @return pieces as {left, right, y}
     */
    private static List<double[]> partialRules(List<IObject> contents, double topY, double bottomY,
                                               double left, double right) {
        List<double[]> pieces = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof LineChunk) {
                LineChunk line = (LineChunk) content;
                double y = (line.getStartY() + line.getEndY()) / 2;
                double pieceLeft = Math.min(line.getStartX(), line.getEndX());
                double pieceRight = Math.max(line.getStartX(), line.getEndX());
                if (line.isHorizontalLine() && line.getWidth() <= MAX_RULE_THICKNESS
                    && y < topY - SAME_Y_EPSILON && y > bottomY + SAME_Y_EPSILON
                    && pieceLeft >= left - FRAME_END_EPSILON && pieceRight <= right + FRAME_END_EPSILON
                    && pieceRight - pieceLeft < right - left - 2 * FRAME_END_EPSILON) {
                    pieces.add(new double[]{pieceLeft, pieceRight, y});
                }
            }
        }
        return pieces;
    }

    /**
     * Widens the spans of a header row whose cell is underlined by a cmidrule: the rule
     * marks the columns the header groups ("Instruction" over three dataset columns),
     * even when the header text is centred within a single one of them.
     */
    private static void groupHeaderSpans(Line line, double lineBottom, double belowY, List<double[]> partialRules,
                                         double[] columnEdges, int[] spanEnd) {
        int columnCount = columnEdges.length - 1;
        for (double[] rule : partialRules) {
            if (rule[2] >= lineBottom || rule[2] <= belowY) {
                continue;
            }
            int first = -1;
            int last = -1;
            for (int column = 0; column < columnCount; column++) {
                double center = (columnEdges[column] + columnEdges[column + 1]) / 2;
                if (center >= rule[0] - 2 && center <= rule[1] + 2) {
                    if (first < 0) {
                        first = column;
                    }
                    last = column;
                }
            }
            if (first < 0 || last == first) {
                continue;
            }
            int segmentsOver = 0;
            for (double[] segment : line.segments) {
                if (segment[1] > columnEdges[first] && segment[0] < columnEdges[last + 1]) {
                    segmentsOver++;
                }
            }
            if (segmentsOver != 1) {
                continue;
            }
            for (int column = first; column < last; column++) {
                spanEnd[column] = Math.max(spanEnd[column], last);
            }
        }
    }

    /**
     * Which columns of a row hold text.
     */
    private static boolean[] filledColumns(Line line, double[] columnEdges) {
        boolean[] filled = new boolean[columnEdges.length - 1];
        for (double[] segment : line.segments) {
            int first = columnAt(segment[0], columnEdges);
            int last = columnAt(segment[1], columnEdges);
            for (int column = first; column <= last; column++) {
                filled[column] = true;
            }
        }
        return filled;
    }

    private static boolean hasGroupSpan(int[] spanEnd) {
        for (int column = 0; column < spanEnd.length; column++) {
            if (spanEnd[column] > column) {
                return true;
            }
        }
        return false;
    }

    /**
     * A row holding a single header above a row of column groups ("Training Datasets"
     * over "Instruction" and "Alignment") heads all of those groups, even when no rule
     * underlines it: its cell spans from the first group to the last.
     */
    static void spanLoneHeadersOverGroups(int[][] spanEnds, boolean[][] filled) {
        for (int row = 0; row + 1 < spanEnds.length; row++) {
            int[] below = spanEnds[row + 1];
            int first = -1;
            int last = -1;
            for (int column = 0; column < below.length; column++) {
                if (below[column] > column && (column == 0 || below[column - 1] != below[column])) {
                    if (first < 0) {
                        first = column;
                    }
                    last = below[column];
                }
            }
            if (first < 0 || hasGroupSpan(spanEnds[row])) {
                continue;
            }
            int filledCount = 0;
            boolean insideGroups = false;
            for (int column = 0; column < filled[row].length; column++) {
                if (filled[row][column]) {
                    filledCount++;
                    insideGroups = column >= first && column <= last;
                }
            }
            if (filledCount != 1 || !insideGroups) {
                continue;
            }
            for (int column = first; column < last; column++) {
                spanEnds[row][column] = last;
            }
        }
    }

    /**
     * For each column, the last row its first-row cell spans down to. In a multi-row
     * header (rows that hold column groups, and the row below them), a column that no
     * group crosses and that holds a single label ("Properties") is one cell over the
     * whole header.
     *
     * @return per column, the last row of its header cell (0 when it does not span)
     */
    static int[] headerRowSpans(int[][] spanEnds, boolean[][] filled) {
        int columnCount = spanEnds[0].length;
        int[] rowSpanEnd = new int[columnCount];
        int lastGroupRow = -1;
        for (int row = 0; row < Math.min(spanEnds.length, MAX_HEADER_ROWS); row++) {
            if (hasGroupSpan(spanEnds[row])) {
                lastGroupRow = row;
            }
        }
        int headerEnd = lastGroupRow + 1;
        if (lastGroupRow < 0 || headerEnd >= spanEnds.length - 1) {
            return rowSpanEnd;
        }
        for (int column = 0; column < columnCount; column++) {
            int labels = 0;
            boolean crossed = false;
            for (int row = 0; row <= headerEnd; row++) {
                crossed |= spanEnds[row][column] > column || (column > 0 && spanEnds[row][column - 1] >= column);
                if (filled[row][column]) {
                    labels++;
                }
            }
            if (!crossed && labels == 1) {
                rowSpanEnd[column] = headerEnd;
            }
        }
        return rowSpanEnd;
    }

    /**
     * For each column, the last column its cell spans in this row: a cell
     * whose text crosses column separators (a spanning header such as
     * "Training Datasets") covers every column it reaches.
     */
    private static int[] columnSpans(Line line, double[] columnEdges) {
        int columnCount = columnEdges.length - 1;
        int[] spanEnd = new int[columnCount];
        for (int column = 0; column < columnCount; column++) {
            spanEnd[column] = column;
        }
        for (double[] segment : line.segments) {
            int first = columnAt(segment[0], columnEdges);
            int last = columnAt(segment[1], columnEdges);
            for (int column = first; column < last; column++) {
                spanEnd[column] = Math.max(spanEnd[column], last);
            }
        }
        // a cell spanning into another span extends it
        for (int column = columnCount - 2; column >= 0; column--) {
            if (spanEnd[column] > column) {
                spanEnd[column] = Math.max(spanEnd[column], spanEnd[column + 1]);
            }
        }
        return spanEnd;
    }

    private static int columnAt(double x, double[] columnEdges) {
        for (int column = 0; column < columnEdges.length - 2; column++) {
            if (x < columnEdges[column + 1]) {
                return column;
            }
        }
        return columnEdges.length - 2;
    }

    /**
     * X positions between columns. A column gap is a vertical strip that no
     * cell of the dense rows (those with the most cells, usually the body)
     * touches; header cells may span it. Inside each strip the separator goes
     * where it cuts the fewest header cells and words.
     */
    static List<Double> findColumnSeparators(List<Line> lines, double left, double right) {
        List<Integer> counts = new ArrayList<>();
        for (Line line : lines) {
            if (line.segments.size() >= 2) {
                counts.add(line.segments.size());
            }
        }
        if (counts.isEmpty()) {
            return new ArrayList<>();
        }
        counts.sort(null);
        int denseMinimum = counts.get(counts.size() / 2);
        int size = (int) Math.ceil((right - left) / GRID_STEP) + 1;
        int[] dense = new int[size];
        int[] all = new int[size];
        for (Line line : lines) {
            if (line.segments.size() >= denseMinimum) {
                for (double[] segment : line.segments) {
                    int from = Math.max(0, (int) Math.floor((segment[0] - left) / GRID_STEP));
                    int to = Math.min(size - 1, (int) Math.ceil((segment[1] - left) / GRID_STEP));
                    for (int i = from; i <= to; i++) {
                        dense[i]++;
                    }
                }
            }
            // Cutting a cell costs more than cutting between words, and more in
            // rows with more cells: a row with few cells is a spanning header
            // that gets split anyway.
            int weight = line.segments.size();
            for (double[] segment : line.segments) {
                int from = Math.max(0, (int) Math.floor((segment[0] - left) / GRID_STEP));
                int to = Math.min(size - 1, (int) Math.ceil((segment[1] - left) / GRID_STEP));
                for (int i = from; i <= to; i++) {
                    all[i] += weight * CELL_CUT_COST;
                }
            }
            for (double[] word : line.words) {
                int from = Math.max(0, (int) Math.floor((word[0] - left) / GRID_STEP));
                int to = Math.min(size - 1, (int) Math.ceil((word[1] - left) / GRID_STEP));
                for (int i = from; i <= to; i++) {
                    all[i] += weight;
                }
            }
        }
        int first = 0;
        while (first < size && dense[first] == 0) {
            first++;
        }
        int last = size - 1;
        while (last >= 0 && dense[last] == 0) {
            last--;
        }
        List<Double> separators = new ArrayList<>();
        int i = first;
        while (i <= last) {
            if (dense[i] != 0) {
                i++;
                continue;
            }
            int start = i;
            while (i <= last && dense[i] == 0) {
                i++;
            }
            if ((i - start) * GRID_STEP < MIN_COLUMN_GAP) {
                continue;
            }
            int minimum = Integer.MAX_VALUE;
            for (int k = start; k < i; k++) {
                minimum = Math.min(minimum, all[k]);
            }
            int bestStart = start;
            int bestLength = 0;
            for (int k = start; k < i; ) {
                if (all[k] != minimum) {
                    k++;
                    continue;
                }
                int runStart = k;
                while (k < i && all[k] == minimum) {
                    k++;
                }
                if (k - runStart > bestLength) {
                    bestLength = k - runStart;
                    bestStart = runStart;
                }
            }
            separators.add(left + (bestStart + bestStart + bestLength) / 2.0 * GRID_STEP);
        }
        return separators;
    }

    /** A horizontal rule, possibly joined from several collinear pieces. */
    private static final class Rule {
        final Integer pageNumber;
        double left;
        double right;
        final double y;

        Rule(Integer pageNumber, double left, double right, double y) {
            this.pageNumber = pageNumber;
            this.left = left;
            this.right = right;
            this.y = y;
        }

        boolean hasSameEnds(Rule other) {
            return Math.abs(left - other.left) <= FRAME_END_EPSILON
                && Math.abs(right - other.right) <= FRAME_END_EPSILON;
        }
    }

    /** One text line of the table: its chunks and the cells they form. */
    static final class Line {
        final List<TextChunk> chunks = new ArrayList<>();
        double top;
        double bottom;
        final List<double[]> segments = new ArrayList<>();
        final List<double[]> words = new ArrayList<>();

        Line(TextChunk first) {
            top = first.getTopY();
            bottom = first.getBottomY();
            chunks.add(first);
        }

        void add(TextChunk chunk) {
            chunks.add(chunk);
            // A glyph with an oversized box (a "∼" set in a math font) would stretch
            // the line over the next one, which would then join it, and so on down.
            if (chunk.getTopY() - chunk.getBottomY() <= (top - bottom) * MAX_LINE_GROWTH) {
                top = Math.max(top, chunk.getTopY());
                bottom = Math.min(bottom, chunk.getBottomY());
            }
        }

        /** Words of the line, merged into cells wherever the gap is narrower than a column gap. */
        void buildSegments() {
            double height = 0;
            for (TextChunk chunk : chunks) {
                // the line's own height: an oversized glyph box would widen the cell gap
                if (chunk.getHeight() <= (top - bottom) * MAX_LINE_GROWTH) {
                    height = Math.max(height, chunk.getHeight());
                }
                addWords(chunk, words);
            }
            words.sort(Comparator.comparingDouble(w -> w[0]));
            double gap = height * CELL_GAP_RATIO;
            for (double[] word : words) {
                double[] last = segments.isEmpty() ? null : segments.get(segments.size() - 1);
                if (last != null && word[0] - last[1] < gap) {
                    last[1] = Math.max(last[1], word[1]);
                } else {
                    segments.add(new double[]{word[0], word[1]});
                }
            }
        }

        private static void addWords(TextChunk chunk, List<double[]> words) {
            String value = chunk.getValue();
            int length = value.length();
            int before = words.size();
            int start = -1;
            for (int i = 0; i <= length; i++) {
                boolean space = i == length || Character.isWhitespace(value.charAt(i));
                if (!space && start < 0) {
                    start = i;
                } else if (space && start >= 0) {
                    Double from = symbolStart(chunk, start);
                    Double to = symbolEnd(chunk, i - 1);
                    if (from != null && to != null && to >= from) {
                        words.add(new double[]{from, to});
                    }
                    start = -1;
                }
            }
            if (words.size() == before) {
                words.add(new double[]{chunk.getLeftX(), chunk.getRightX()});
            }
        }

        private static Double symbolStart(TextChunk chunk, int index) {
            try {
                return chunk.getSymbolStartCoordinate(index);
            } catch (RuntimeException e) {
                return chunk.getLeftX();
            }
        }

        private static Double symbolEnd(TextChunk chunk, int index) {
            try {
                return chunk.getSymbolEndCoordinate(index);
            } catch (RuntimeException e) {
                return chunk.getRightX();
            }
        }
    }
}
