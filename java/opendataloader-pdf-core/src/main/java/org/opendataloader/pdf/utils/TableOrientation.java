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
package org.opendataloader.pdf.utils;

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;

import java.util.List;

/**
 * Reading direction of a table printed sideways on the page, as books do with a table too
 * wide for portrait ("TABLE 2.1 Ten schools of strategy making"). The grid the geometry
 * layer builds is the page's grid, so such a table came out transposed and with its rows
 * in reverse. Text drawn rotated keeps its glyph advances along the page's y axis, which is
 * what identifies it here: increasing y means the text runs bottom to top (the table was
 * turned 90 degrees counter-clockwise), decreasing y means top to bottom (clockwise).
 */
public final class TableOrientation {

    public static final int UPRIGHT = 0;
    /** Text runs bottom to top: page column i, read upwards, is table row i. */
    public static final int ROTATED_COUNTER_CLOCKWISE = 90;
    /** Text runs top to bottom: page column (last - i), read downwards, is table row i. */
    public static final int ROTATED_CLOCKWISE = 270;

    private TableOrientation() {
    }

    /** Orientation of a whole table: rotated only if most of its text is rotated one way. */
    public static int of(TableBorder table) {
        int[] counts = new int[3];
        for (int row = 0; row < table.getNumberOfRows(); row++) {
            for (int col = 0; col < table.getNumberOfColumns(); col++) {
                TableBorderCell cell = table.getRow(row).getCell(col);
                if (cell.getRowNumber() == row && cell.getColNumber() == col) {
                    for (IObject object : cell.getContents()) {
                        countChunks(object, counts);
                    }
                }
            }
        }
        int total = counts[0] + counts[1] + counts[2];
        if (total == 0) {
            return UPRIGHT;
        }
        if (counts[1] * 2 > total) {
            return ROTATED_COUNTER_CLOCKWISE;
        }
        if (counts[2] * 2 > total) {
            return ROTATED_CLOCKWISE;
        }
        return UPRIGHT;
    }

    private static void countChunks(IObject object, int[] counts) {
        if (object instanceof SemanticTextNode) {
            for (TextColumn column : ((SemanticTextNode) object).getColumns()) {
                for (TextBlock block : column.getBlocks()) {
                    for (TextLine line : block.getLines()) {
                        for (TextChunk chunk : line.getTextChunks()) {
                            count(chunk, counts);
                        }
                    }
                }
            }
        } else if (object instanceof TextLine) {
            for (TextChunk chunk : ((TextLine) object).getTextChunks()) {
                count(chunk, counts);
            }
        } else if (object instanceof TextChunk) {
            count((TextChunk) object, counts);
        }
    }

    private static void count(TextChunk chunk, int[] counts) {
        int direction = direction(chunk);
        if (direction == ROTATED_COUNTER_CLOCKWISE) {
            counts[1]++;
        } else if (direction == ROTATED_CLOCKWISE) {
            counts[2]++;
        } else if (chunk.getValue() != null && chunk.getValue().trim().length() > 1) {
            counts[0]++;
        }
    }

    /**
     * Direction of one chunk: rotated when it is taller than wide and its glyph advances
     * span its height rather than its width.
     */
    public static int direction(TextChunk chunk) {
        String value = chunk.getValue();
        List<Double> ends = chunk.getSymbolEnds();
        if (value == null || value.trim().length() < 2 || ends == null || ends.size() < 3) {
            return UPRIGHT;
        }
        double height = chunk.getBoundingBox().getHeight();
        double width = chunk.getBoundingBox().getWidth();
        if (height <= width) {
            return UPRIGHT;
        }
        double first = ends.get(0);
        double last = ends.get(ends.size() - 1);
        double span = Math.abs(last - first);
        double tolerance = Math.max(1.0, height * 0.05);
        if (Math.abs(span - height) > tolerance) {
            return UPRIGHT;
        }
        boolean startsAtBottom = Math.abs(first - chunk.getBottomY()) <= tolerance;
        boolean startsAtTop = Math.abs(first - chunk.getTopY()) <= tolerance;
        if (last > first && startsAtBottom) {
            return ROTATED_COUNTER_CLOCKWISE;
        }
        if (last < first && startsAtTop) {
            return ROTATED_CLOCKWISE;
        }
        return UPRIGHT;
    }

    /**
     * Whether the chunk's glyph advances run along y rather than x, however short it is:
     * its recorded glyph positions fall in its vertical extent, not its horizontal one.
     */
    public static boolean hasVerticalAdvances(TextChunk chunk) {
        List<Double> ends = chunk.getSymbolEnds();
        if (ends == null || ends.size() < 2) {
            return false;
        }
        double first = ends.get(0);
        double last = ends.get(ends.size() - 1);
        double tolerance = 1.0;
        boolean inX = first >= chunk.getLeftX() - tolerance && first <= chunk.getRightX() + tolerance
                && last >= chunk.getLeftX() - tolerance && last <= chunk.getRightX() + tolerance;
        boolean inY = first >= chunk.getBottomY() - tolerance && first <= chunk.getTopY() + tolerance
                && last >= chunk.getBottomY() - tolerance && last <= chunk.getTopY() + tolerance;
        return inY && !inX;
    }

    /** Number of rows of the table as read, for a page grid of the given size. */
    public static int readRows(int orientation, TableBorder table) {
        return orientation == UPRIGHT ? table.getNumberOfRows() : table.getNumberOfColumns();
    }

    /** Number of columns of the table as read. */
    public static int readColumns(int orientation, TableBorder table) {
        return orientation == UPRIGHT ? table.getNumberOfColumns() : table.getNumberOfRows();
    }

    /** Page-grid row of the cell read at ({@code row}, {@code col}). */
    public static int pageRow(int orientation, TableBorder table, int row, int col) {
        if (orientation == ROTATED_COUNTER_CLOCKWISE) {
            return table.getNumberOfRows() - 1 - col;
        }
        if (orientation == ROTATED_CLOCKWISE) {
            return col;
        }
        return row;
    }

    /** Page-grid column of the cell read at ({@code row}, {@code col}). */
    public static int pageColumn(int orientation, TableBorder table, int row, int col) {
        if (orientation == ROTATED_COUNTER_CLOCKWISE) {
            return row;
        }
        if (orientation == ROTATED_CLOCKWISE) {
            return table.getNumberOfColumns() - 1 - row;
        }
        return col;
    }
}
