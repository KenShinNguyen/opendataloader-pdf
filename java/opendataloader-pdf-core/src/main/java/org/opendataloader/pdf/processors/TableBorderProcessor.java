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

import org.opendataloader.pdf.utils.TableOrientation;

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.regex.Pattern;

public class TableBorderProcessor {

    private static final double LINE_ART_PERCENT = 0.9;
    /** A ruled grid whose rows are all lower than this cannot hold a line of text. */
    private static final double MIN_TEXT_ROW_HEIGHT = 9.0;
    /** A table of contents has at least this many entries with page numbers. */
    private static final int MIN_CONTENTS_ENTRIES = 3;
    private static final Pattern PAGE_NUMBER = Pattern.compile("\\d{1,4}");
    private static final double NEIGHBOUR_TABLE_EPSILON = 0.2;

    /**
     * Maximum depth for nested table processing.
     * Real-world PDFs rarely have tables nested more than 2-3 levels.
     * This limit prevents stack overflow from malicious or malformed PDFs.
     */
    private static final int MAX_NESTED_TABLE_DEPTH = 10;

    /**
     * Thread-local counter for tracking current nesting depth.
     */
    private static final ThreadLocal<Integer> currentDepth = ThreadLocal.withInitial(() -> 0);

    public static List<IObject> processTableBorders(List<IObject> contents, int pageNumber) {
        // Check if TableBordersCollection exists (may be null if no borders detected during preprocessing)
        if (StaticContainers.getTableBordersCollection() == null) {
            return new ArrayList<>(contents);
        }

        // Check depth limit to prevent stack overflow from deeply nested tables
        int depth = currentDepth.get();
        if (depth >= MAX_NESTED_TABLE_DEPTH) {
            // Exceeded maximum nesting depth - return contents without further table processing
            return new ArrayList<>(contents);
        }

        try {
            currentDepth.set(depth + 1);
            if (depth == 0) {
                removeOrnamentGrids(contents, pageNumber);
            }

            List<IObject> newContents = new ArrayList<>();
            Set<TableBorder> processedTableBorders = new LinkedHashSet<>();
            for (IObject content : contents) {
                TableBorder tableBorder = addContentToTableBorder(content);
                if (tableBorder != null) {
                    if (content instanceof LineChunk && tableBorder.isOneCellTable()) {
                        continue;
                    }
                    if (!processedTableBorders.contains(tableBorder)) {
                        processedTableBorders.add(tableBorder);
                        newContents.add(tableBorder);
                    }
                    if (content instanceof TextChunk
                            && !TableOrientation.hasVerticalAdvances((TextChunk) content)) {
                        // A rotated chunk's glyph positions run along y, so the x-based
                        // split below would cut bogus "before"/"after" fragments out of it.
                        TextChunk textChunk = (TextChunk) content;
                        // The range helpers clip along X, but vertical glyph advances
                        // are Y coordinates. A contained run has no outside fragments.
                        if (textChunk.isVerticalText() && tableBorder.getBoundingBox().contains(textChunk.getBoundingBox())) {
                            continue;
                        }
                        TextChunk textChunkPart = getTextChunkPartBeforeTable(textChunk, tableBorder);
                        if (textChunkPart != null && !textChunkPart.isEmpty() && !textChunkPart.isWhiteSpaceChunk()) {
                            newContents.add(textChunkPart);
                        }
                        textChunkPart = getTextChunkPartAfterTable(textChunk, tableBorder);
                        if (textChunkPart != null && !textChunkPart.isEmpty() && !textChunkPart.isWhiteSpaceChunk()) {
                            newContents.add(textChunkPart);
                        }
                    }
                } else {
                    newContents.add(content);
                }
            }
            Map<TableBorder, TableBorder> normalizedTables = new HashMap<>();
            for (TableBorder border : processedTableBorders) {
                StaticContainers.getTableBordersCollection().removeTableBorder(border, pageNumber);
                TableBorder normalizedTable = normalizeAndProcessTableBorder(contents, border, pageNumber);
                normalizedTables.put(border, normalizedTable);
                // Remove the outer table while processing its contents, then restore the page index
                // with the final instance so later lookups still see the normalized table.
//                StaticContainers.getTableBordersCollection().getTableBorders(pageNumber).add(normalizedTable);
            }
            for (int index = 0; index < newContents.size(); index++) {
                IObject content = newContents.get(index);
                if (content instanceof TableBorder && normalizedTables.containsKey(content)) {
                    newContents.set(index, normalizedTables.get(content));
                }
            }
            return newContents;
        } finally {
            // Reset depth when exiting this level (clean up ThreadLocal)
            if (depth == 0) {
                currentDepth.remove();
            } else {
                currentDepth.set(depth);
            }
        }
    }

    /**
     * Rules crossed by short ticks, such as the "+" marks on the leaders of a table of
     * contents, make grids of a few points: nothing on the page lies inside them and no row
     * is high enough for a line of text. They are ornaments, not tables, and left on the
     * page they would cut the text lines they touch.
     */
    static void removeOrnamentGrids(List<IObject> contents, int pageNumber) {
        SortedSet<TableBorder> tables = StaticContainers.getTableBordersCollection().getTableBorders(pageNumber);
        if (tables == null || tables.isEmpty()) {
            return;
        }
        List<TableBorder> ornaments = new ArrayList<>();
        for (TableBorder table : tables) {
            if (isOrnamentGrid(table, contents) || isContentsList(table, contents)) {
                ornaments.add(table);
            }
        }
        for (TableBorder ornament : ornaments) {
            StaticContainers.getTableBordersCollection().removeTableBorder(ornament, pageNumber);
        }
    }

    /**
     * A table of contents laid out in columns: a column of entries and a last column of
     * page numbers that never decrease down the page. It is a list, not a table, and is
     * left to text processing as lines of entries.
     */
    static boolean isContentsList(TableBorder table, List<IObject> contents) {
        int columnCount = table.getNumberOfColumns();
        if (columnCount < 2 || table.getNumberOfRows() < MIN_CONTENTS_ENTRIES) {
            return false;
        }
        double numbersLeftX = table.getLeftX(columnCount - 1);
        double numbersRightX = table.getRightX(columnCount - 1);
        List<TextChunk> numbers = new ArrayList<>();
        int entries = 0;
        int textEntries = 0;
        BoundingBox box = table.getBoundingBox();
        for (IObject content : contents) {
            if (!(content instanceof TextChunk)) {
                continue;
            }
            TextChunk chunk = (TextChunk) content;
            if (chunk.isWhiteSpaceChunk() || chunk.getCenterY() < box.getBottomY() || chunk.getCenterY() > box.getTopY()
                    || chunk.getRightX() < box.getLeftX() || chunk.getLeftX() > box.getRightX()) {
                continue;
            }
            TextChunk numberPart = TextChunkUtils.getTextChunkPartForRange(chunk, numbersLeftX, numbersRightX, true);
            if (numberPart != null && !numberPart.isEmpty() && !numberPart.isWhiteSpaceChunk()) {
                numbers.add(numberPart);
            }
            TextChunk entryPart = TextChunkUtils.getTextChunkPartForRange(chunk, box.getLeftX(), numbersLeftX, true);
            if (entryPart != null && !entryPart.isEmpty() && !entryPart.isWhiteSpaceChunk()) {
                entries++;
                if (entryPart.getValue().chars().anyMatch(Character::isLetter)) {
                    textEntries++;
                }
            }
        }
        if (2 * textEntries < entries) {
            return false;
        }
        numbers.sort(Comparator.comparingDouble(TextChunk::getCenterY).reversed()
            .thenComparingDouble(TextChunk::getLeftX));
        int count = 0;
        int previous = Integer.MIN_VALUE;
        for (TextChunk number : numbers) {
            for (String token : number.getValue().trim().split("\\s+")) {
                if (!PAGE_NUMBER.matcher(token).matches()) {
                    return false;
                }
                int page = Integer.parseInt(token);
                if (page < previous) {
                    return false;
                }
                previous = page;
                count++;
            }
        }
        return count >= MIN_CONTENTS_ENTRIES;
    }

    private static boolean isOrnamentGrid(TableBorder table, List<IObject> contents) {
        for (int rowNumber = 0; rowNumber < table.getNumberOfRows(); rowNumber++) {
            TableBorderRow row = table.getRow(rowNumber);
            if (row == null || row.getHeight() >= MIN_TEXT_ROW_HEIGHT) {
                return false;
            }
        }
        BoundingBox box = table.getBoundingBox();
        for (IObject content : contents) {
            if (content instanceof LineChunk || content instanceof LineArtChunk) {
                continue;
            }
            double centerX = content.getCenterX();
            double centerY = content.getCenterY();
            if (centerX > box.getLeftX() && centerX < box.getRightX()
                    && centerY > box.getBottomY() && centerY < box.getTopY()) {
                return false;
            }
        }
        return true;
    }

    private static TableBorder addContentToTableBorder(IObject content) {
        if (StaticContainers.getTableBordersCollection() == null) {
            return null;
        }
        TableBorder tableBorder = StaticContainers.getTableBordersCollection().getTableBorder(content.getBoundingBox());
        if (tableBorder != null) {
            if (content instanceof LineChunk) {
                return tableBorder;
            }
            if (content instanceof LineArtChunk && BoundingBox.areSameBoundingBoxes(tableBorder.getBoundingBox(), content.getBoundingBox())) {
                return tableBorder;
            }
            Set<TableBorderCell> tableBorderCells = tableBorder.getTableBorderCells(content);
            if (!tableBorderCells.isEmpty()) {
                if (tableBorderCells.size() > 1 && content instanceof TextChunk) {
                    TextChunk textChunk = (TextChunk) content;
                    for (TableBorderCell tableBorderCell : tableBorderCells) {
                        TextChunk currentTextChunk = getTextChunkPartForTableCell(textChunk, tableBorderCell);
                        if (currentTextChunk != null && !currentTextChunk.isEmpty()) {
                            tableBorderCell.addContentObject(currentTextChunk);
                        }
                    }
                } else {
                    for (TableBorderCell tableBorderCell : tableBorderCells) {
                        if (content instanceof LineArtChunk &&
                                tableBorderCell.getBoundingBox().getIntersectionPercent(content.getBoundingBox()) > LINE_ART_PERCENT) {
                            return tableBorder;
                        }
                        tableBorderCell.addContentObject(content);
                        break;
                    }
                }
                return tableBorder;
            }
            if (content instanceof LineArtChunk) {
                return tableBorder;
            }
        }
        return null;
    }

    public static void processTableBorder(TableBorder tableBorder, int pageNumber) {
        processTableBorderContents(tableBorder, pageNumber);
    }

    static TableBorder normalizeAndProcessTableBorder(List<IObject> rawPageContents, TableBorder tableBorder, int pageNumber) {
        TableBorder normalizedTable = TableStructureNormalizer.normalize(rawPageContents, tableBorder);
        processTableBorderContents(normalizedTable, pageNumber);
        return normalizedTable;
    }

    private static void processTableBorderContents(TableBorder tableBorder, int pageNumber) {
        for (int rowNumber = 0; rowNumber < tableBorder.getNumberOfRows(); rowNumber++) {
            TableBorderRow row = tableBorder.getRow(rowNumber);
            for (int colNumber = 0; colNumber < tableBorder.getNumberOfColumns(); colNumber++) {
                TableBorderCell tableBorderCell = row.getCell(colNumber);
                if (tableBorderCell.getRowNumber() == rowNumber && tableBorderCell.getColNumber() == colNumber) {
                    tableBorderCell.setContents(processTableCellContent(tableBorderCell.getContents(), pageNumber));
                }
            }
        }
    }

    private static List<IObject> processTableCellContent(List<IObject> contents, int pageNumber) {
        List<IObject> newContents = TableBorderProcessor.processTableBorders(contents, pageNumber);
        newContents = TextLineProcessor.processTextLines(newContents);
        List<List<IObject>> contentsList = new ArrayList<>(1);
        contentsList.add(PlainListProcessor.processReferenceCell(newContents));
        ListProcessor.processLists(contentsList, true);
        newContents = contentsList.get(0);
        newContents = ParagraphProcessor.processParagraphs(newContents);
        newContents = ListProcessor.processListsFromTextNodes(newContents);
        HeadingProcessor.processHeadings(newContents, true);
        DocumentProcessor.setIDs(newContents);
        CaptionProcessor.processCaptions(newContents);
        contentsList.set(0, newContents);
        ListProcessor.checkNeighborLists(contentsList);
        newContents = contentsList.get(0);
        return newContents;
    }

    public static void checkNeighborTables(List<List<IObject>> contents) {
        TableBorder previousTable = null;
        for (List<IObject> iObjects : contents) {
            for (IObject content : iObjects) {
                if (content instanceof TableBorder && !((TableBorder) content).isTextBlock()) {
                    TableBorder currentTable = (TableBorder) content;
                    if (previousTable != null) {
                        checkNeighborTables(previousTable, currentTable);
                    }
                    previousTable = currentTable;
                } else {
                    if (!HeaderFooterProcessor.isHeaderOrFooter(content) &&
                            !(content instanceof LineChunk) && !(content instanceof LineArtChunk)
                            && !isContinuationCaption(content)) {
                        previousTable = null;
                    }
                }
            }
        }
    }

    private static final java.util.regex.Pattern CONTINUATION_CAPTION =
            java.util.regex.Pattern.compile("(?i)^.{0,40}\\(?\\s*continued\\s*\\)?\\s*$");

    /**
     * The "TABLE 9.1 (Continued)" line a book prints above the second half of a table that
     * runs over a page break. It sits between the two halves, so without this the two
     * were never recognised as one table.
     */
    public static boolean isContinuationCaption(IObject content) {
        if (!(content instanceof SemanticTextNode)) {
            return false;
        }
        String value = ((SemanticTextNode) content).getValue();
        return value != null && CONTINUATION_CAPTION.matcher(value.trim()).matches();
    }

    private static void checkNeighborTables(TableBorder previousTable, TableBorder currentTable) {
        if (currentTable.getNumberOfColumns() != previousTable.getNumberOfColumns()) {
            return;
        }
        if (!NodeUtils.areCloseNumbers(currentTable.getWidth(), previousTable.getWidth(), NEIGHBOUR_TABLE_EPSILON)) {
            return;
        }
        for (int columnNumber = 0; columnNumber < previousTable.getNumberOfColumns(); columnNumber++) {
            TableBorderCell cell1 = previousTable.getCell(0, columnNumber);
            TableBorderCell cell2 = currentTable.getCell(0, columnNumber);
            if (!NodeUtils.areCloseNumbers(cell1.getWidth(), cell2.getWidth(), NEIGHBOUR_TABLE_EPSILON)) {
                return;
            }
        }
        previousTable.setNextTable(currentTable);
        currentTable.setPreviousTable(previousTable);
    }

    private static TextChunk getTextChunkPartForTableCell(TextChunk textChunk, TableBorderCell cell) {
        return TextChunkUtils.getTextChunkPartForRange(textChunk, cell.getLeftX(), cell.getRightX(), true);
    }

    public static TextChunk getTextChunkPartBeforeTable(TextChunk textChunk, TableBorder table) {
        return TextChunkUtils.getTextChunkPartBeforeBoundingBox(textChunk, table.getBoundingBox());
    }

    public static TextChunk getTextChunkPartAfterTable(TextChunk textChunk, TableBorder table) {
        return TextChunkUtils.getTextChunkPartAfterBoundingBox(textChunk, table.getBoundingBox());
    }
}
