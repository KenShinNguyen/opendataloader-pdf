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

import org.opendataloader.pdf.utils.TableOrientation;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reading order for pipe tables. The source grid stays in PDF coordinates. */
final class MarkdownTableLayout {
    private static final Pattern TITLE = Pattern.compile("(?i)^table\\s+(\\d+(?:[.]\\d+)*)\\b.*");
    private static final Pattern CONTINUATION = Pattern.compile("(?i)^table\\s+(\\d+(?:[.]\\d+)*)\\s*\\(\\s*continued\\s*\\)$");
    private final Map<TableBorder, TableBorder> next = new IdentityHashMap<>();
    private final Map<TableBorder, TableBorder> headers = new IdentityHashMap<>();
    private final Set<IObject> omitted = Collections.newSetFromMap(new IdentityHashMap<>());

    boolean skip(IObject item) {
        return omitted.contains(item);
    }

    TableBorder next(TableBorder table) {
        return next.get(table);
    }

    TableBorder header(TableBorder table) {
        return headers.get(table);
    }

    // Only join explicitly labelled continuations on consecutive pages. Footnotes
    // may follow "(Continued)" on the first page and must still be emitted.
    void findContinuations(List<List<IObject>> pages, boolean preservePages) {
        next.clear();
        headers.clear();
        omitted.clear();
        for (int page = 1; page < pages.size(); page++) {
            List<IObject> after = pages.get(page);
            int first = 0;
            while (first < after.size() && after.get(first) instanceof SemanticHeaderOrFooter) {
                first++;
            }
            if (first + 1 >= after.size() || !(after.get(first + 1) instanceof TableBorder)) {
                continue;
            }
            Matcher label = CONTINUATION.matcher(text(after.get(first)));
            if (!label.matches()) {
                continue;
            }
            TableBorder second = (TableBorder) after.get(first + 1);
            List<IObject> before = pages.get(page - 1);
            for (int i = before.size() - 1; i > 0; i--) {
                if (!(before.get(i) instanceof TableBorder)) {
                    continue;
                }
                TableBorder table = (TableBorder) before.get(i);
                Matcher title = TITLE.matcher(text(before.get(i - 1)));
                // An explicit link from the geometry layer
                // can replace the trailing "(Continued)" on the first page.
                boolean trailer = i + 1 < before.size() && text(before.get(i + 1)).matches("(?i)\\(\\s*continued\\s*\\)");
                if (title.matches() && title.group(1).equals(label.group(1))
                        && (trailer || table.getNextTable() == second) && compatible(table, second)) {
                    if (preservePages) {
                        headers.put(second, headers.getOrDefault(table, table));
                    } else {
                        next.put(table, second);
                        if (trailer) {
                            omitted.add(before.get(i + 1));
                        }
                        omitted.add(after.get(first));
                        omitted.add(second);
                    }
                }
                break;
            }
        }
    }

    static boolean repeatsHeader(TableBorder first, TableBorder next) {
        int header = groupTitle(first) == null ? 0 : 1;
        boolean nonempty = false;
        for (int c = 0; c < first.getNumberOfColumns(); c++) {
            String original = cellText(first.getCell(header, c));
            if (original == null || !original.equals(cellText(next.getCell(0, c)))) {
                return false;
            }
            nonempty |= !original.isEmpty();
        }
        return nonempty;
    }

    private static String cellText(TableBorderCell cell) {
        StringBuilder value = new StringBuilder();
        for (IObject item : cell.getContents()) {
            // Equal text alone cannot establish that a picture, formula or
            // nested list on the continuation page repeats the first header.
            if (!(item instanceof SemanticTextNode)) {
                return null;
            }
            value.append(text(item)).append(' ');
        }
        return value.toString().trim().replaceAll("\\s+", " ");
    }

    private static String text(IObject item) {
        return item instanceof SemanticTextNode ? ((SemanticTextNode) item).getValue().trim() : "";
    }

    static boolean compatible(TableBorder a, TableBorder b) {
        if (a == b || a.isTextBlock() || b.isTextBlock() || a.getNumberOfColumns() < 2
                || a.getNumberOfColumns() != b.getNumberOfColumns()
                || a.getNumberOfRows() == 0 || b.getNumberOfRows() == 0) {
            return false;
        }
        for (int c = 0; c < a.getNumberOfColumns(); c++) {
            if (Math.abs(a.getCell(0, c).getWidth() - b.getCell(0, c).getWidth()) > 1.0) {
                return false;
            }
        }
        return rotation(a) == 0 && rotation(b) == 0;
    }

    // A lone group label over all columns (or all but an empty
    // stub) belongs above the pipe table. The next tier names the fields.
    static SemanticTextNode groupTitle(TableBorder table) {
        int columns = table.getNumberOfColumns();
        if (columns < 3 || table.getNumberOfRows() < 3) {
            return null;
        }
        int first = table.getCell(0, 0).getContents().isEmpty() ? 1 : 0;
        TableBorderCell group = table.getCell(0, first);
        if (group.getColSpan() != columns - first || group.getRowSpan() != 1
                || group.getContents().size() != 1 || !(group.getContents().get(0) instanceof SemanticTextNode)) {
            return null;
        }
        for (int c = first; c < columns; c++) {
            TableBorderCell field = table.getCell(1, c);
            if (field.getRowNumber() != 1 || field.getColSpan() != 1 || field.getContents().isEmpty()) {
                return null;
            }
        }
        return (SemanticTextNode) group.getContents().get(0);
    }

    // A vertical label in a horizontal table is common. Rotate only a flat
    // grid whose text consistently runs in one vertical direction.
    static int rotation(TableBorder table) {
        int direction = 0;
        int votes = 0;
        for (int r = 0; r < table.getNumberOfRows(); r++) {
            for (int c = 0; c < table.getNumberOfColumns(); c++) {
                TableBorderCell cell = table.getCell(r, c);
                if (cell.getRowSpan() != 1 || cell.getColSpan() != 1) {
                    return 0;
                }
                for (IObject item : cell.getContents()) {
                    if (!(item instanceof SemanticTextNode) || ((SemanticTextNode) item).isEmpty()) {
                        continue;
                    }
                    TextChunk run = ((SemanticTextNode) item).getFirstLine().getFirstTextChunk();
                    int vote = run.isBottomUpVerticalText() ? 1 : run.isUpBottomVerticalText() ? -1 : 0;
                    if (vote == 0) {
                        int directionFromAdvances = TableOrientation.direction(run);
                        vote = directionFromAdvances == TableOrientation.ROTATED_COUNTER_CLOCKWISE ? 1
                                : directionFromAdvances == TableOrientation.ROTATED_CLOCKWISE ? -1 : 0;
                    }
                    if (vote == 0 || (direction != 0 && direction != vote)) {
                        return 0;
                    }
                    direction = vote;
                    votes++;
                }
            }
        }
        return votes >= 3 ? direction : 0;
    }
}
