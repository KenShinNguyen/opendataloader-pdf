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
import java.util.Comparator;
import java.util.List;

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
        return result;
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
                    && (Math.abs(startX - left) <= FRAME_END_EPSILON
                        || Math.abs(content.getLeftX() - left) <= FRAME_END_EPSILON)
                    && (Math.abs(endX - right) <= FRAME_END_EPSILON
                        || Math.abs(content.getRightX() - right) <= FRAME_END_EPSILON);
                // In a zebra-striped table, the stripes' cell fills and thin column
                // dividers belong to the table.
                boolean stripe = striped && (insideBand(content, bands)
                    || (!line.isHorizontalLine() && line.getWidth() <= MAX_RULE_THICKNESS));
                graphic = !rule && !shading && !stripe;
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
        int multiCell = 0;
        for (Line line : lines) {
            if (line.segments.size() >= 2) {
                multiCell++;
            }
        }
        return multiCell > 0 && multiCell >= lines.size() * MIN_MULTI_CELL_ROWS_RATIO;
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

        Integer pageNumber = top.pageNumber;
        TableBorder table = new TableBorder(rowCount, columnCount);
        table.setBoundingBox(new BoundingBox(pageNumber, left, bottom.y, right, top.y));
        for (int rowNumber = 0; rowNumber < rowCount; rowNumber++) {
            TableBorderRow row = new TableBorderRow(rowNumber, columnCount, 0L);
            row.setBoundingBox(new BoundingBox(pageNumber, left, rowEdges[rowNumber + 1], right, rowEdges[rowNumber]));
            table.getRows()[rowNumber] = row;
            int[] spanEnd = columnSpans(lines.get(rowNumber), columnEdges);
            double belowY = rowNumber + 1 < rowCount ? lines.get(rowNumber + 1).top : bottom.y;
            groupHeaderSpans(lines.get(rowNumber), lines.get(rowNumber).bottom, belowY, partialRules,
                columnEdges, spanEnd);
            for (int columnNumber = 0; columnNumber < columnCount; ) {
                int lastColumn = spanEnd[columnNumber];
                TableBorderCell cell = new TableBorderCell(rowNumber, columnNumber, 1,
                    lastColumn - columnNumber + 1, 0L);
                cell.setSemanticType(rowNumber == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                cell.setBoundingBox(new BoundingBox(pageNumber, columnEdges[columnNumber],
                    rowEdges[rowNumber + 1], columnEdges[lastColumn + 1], rowEdges[rowNumber]));
                for (int covered = columnNumber; covered <= lastColumn; covered++) {
                    row.getCells()[covered] = cell;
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
            top = Math.max(top, chunk.getTopY());
            bottom = Math.min(bottom, chunk.getBottomY());
        }

        /** Words of the line, merged into cells wherever the gap is narrower than a column gap. */
        void buildSegments() {
            double height = 0;
            for (TextChunk chunk : chunks) {
                height = Math.max(height, chunk.getHeight());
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
