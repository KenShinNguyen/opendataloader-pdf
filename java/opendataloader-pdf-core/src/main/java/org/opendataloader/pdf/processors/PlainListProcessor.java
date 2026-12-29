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

import org.opendataloader.pdf.utils.OutputType;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Lists that a book sets as plain lines, without bullets.
 *
 * <ul>
 *   <li>A numbered table of contents ("3 Informal Fallacies 107", "3.1 Fallacies in General
 *   107", "Exercise 3.1 109") becomes one list nested by its section numbers. Read as text,
 *   some of its lines came out as headings, some as paragraphs and some as list items.</li>
 *   <li>Terms set side by side in short columns under the words that introduce them ("Some
 *   typical premise indicators are" / "since", "because", ... / "given that", ...) become
 *   one item each. They used to run together into a sentence.</li>
 *   <li>References that fill a table cell line by line ("Chapter 3", "Chapter 4", "Sections
 *   5.1–5.3") become one item each instead of a mix of lists and run-on lines.</li>
 * </ul>
 *
 * <p>Works on text lines, before the general list and paragraph detection.
 */
public final class PlainListProcessor {

    private static final Pattern NUMBERED_ENTRY = Pattern.compile("^\\d{1,2}(?:\\.\\d{1,2}){0,2}\\s+[“‘\"'(]?\\p{Lu}.*");
    private static final Pattern ENDS_WITH_PAGE = Pattern.compile(".*\\p{L}.*\\s\\d{1,4}$");
    private static final int MIN_CONTENTS_ENTRIES = 4;
    private static final int MIN_CONTENTS_SECTIONS = 2;
    private static final int MAX_ENTRY_LINES = 3;
    private static final double MIN_INDENT = 5.0;

    /** "Chapter 3", "Sections 5.1–5.3". */
    private static final Pattern REFERENCE = Pattern.compile("\\p{Lu}\\p{L}+ \\d{1,3}(?:\\.\\d{1,3})*(?:[-–]\\d{1,3}(?:\\.\\d{1,3})*)?");
    private static final int MIN_REFERENCES = 3;
    private static final double MIN_REFERENCE_SHARE = 0.6;

    /** Up to five words without digits or closing punctuation, going on from the introduction. */
    private static final Pattern TERM = Pattern.compile("\\p{Ll}[\\p{L}’'-]*(?: [\\p{L}’'-]+){0,4}");
    private static final Pattern INTRODUCTION = Pattern.compile(".*(?:\\p{Ll}|:)$");
    private static final int MIN_TERM_ROWS = 3;
    private static final int MIN_TERM_COLUMNS = 2;
    /** Cells of one line are at least this many font sizes apart, words are closer. */
    private static final double MIN_COLUMN_GAP_RATIO = 0.5;
    private static final double MAX_FIRST_ROW_GAP_RATIO = 3.0;
    private static final double MAX_ROW_GAP_RATIO = 1.7;
    private static final double COLUMN_TOLERANCE = 2.0;

    private PlainListProcessor() {
    }

    static List<IObject> process(List<IObject> contents) {
        return processTermColumns(processContentsEntries(contents));
    }

    private static final class Entry {
        final List<TextLine> lines = new ArrayList<>();
        final double left;
        /** Section number, null for an entry without one ("Exercise 3.1 109"). */
        final String number;
        String text;
        boolean child;

        Entry(TextLine line, String text, String number) {
            lines.add(line);
            left = line.getLeftX();
            this.text = text;
            this.number = number;
        }

        boolean isClosed() {
            return ENDS_WITH_PAGE.matcher(text).matches();
        }

        int page() {
            return Integer.parseInt(text.substring(text.lastIndexOf(' ') + 1));
        }

        int depth() {
            return number == null ? child ? Integer.MAX_VALUE : 0 : (int) number.chars().filter(c -> c == '.').count();
        }
    }

    static List<IObject> processContentsEntries(List<IObject> contents) {
        List<IObject> result = new ArrayList<>(contents.size());
        int i = 0;
        while (i < contents.size()) {
            List<Entry> entries = readEntries(contents, i);
            if (isContents(entries)) {
                result.add(nest(entries));
                i += entries.stream().mapToInt(entry -> entry.lines.size()).sum();
            } else {
                result.add(contents.get(i++));
            }
        }
        return result;
    }

    /** The unbroken run of complete entries that starts at the given line. */
    private static List<Entry> readEntries(List<IObject> contents, int start) {
        List<Entry> entries = new ArrayList<>();
        double numberedLeft = Double.MAX_VALUE;
        for (int i = start; i < contents.size() && contents.get(i) instanceof TextLine; i++) {
            TextLine line = (TextLine) contents.get(i);
            String text = textOf(line);
            Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
            if (last != null && !last.isClosed()) {
                if (last.lines.size() == MAX_ENTRY_LINES || NUMBERED_ENTRY.matcher(text).matches()) {
                    break;
                }
                last.lines.add(line);
                last.text += " " + text;
            } else if (NUMBERED_ENTRY.matcher(text).matches()) {
                entries.add(new Entry(line, text, text.substring(0, text.indexOf(' '))));
                numberedLeft = line.getLeftX();
            } else if (last != null && ENDS_WITH_PAGE.matcher(text).matches()) {
                Entry entry = new Entry(line, text, null);
                // "Glossary/Index 615" after the last chapter stands on its own
                entry.child = line.getLeftX() > numberedLeft + MIN_INDENT;
                entries.add(entry);
            } else {
                break;
            }
        }
        if (!entries.isEmpty() && !entries.get(entries.size() - 1).isClosed()) {
            entries.remove(entries.size() - 1);
        }
        return entries;
    }

    private static boolean isContents(List<Entry> entries) {
        int sections = 0;
        int page = 0;
        String number = null;
        for (Entry entry : entries) {
            if (entry.page() < page || entry.number != null && number != null && !follows(number, entry.number)) {
                return false;
            }
            page = entry.page();
            if (entry.number != null) {
                number = entry.number;
                sections += entry.depth() > 0 ? 1 : 0;
            }
        }
        return entries.size() >= MIN_CONTENTS_ENTRIES && sections >= MIN_CONTENTS_SECTIONS;
    }

    /** Whether every item of the list is a numbered entry of a table of contents. */
    static boolean isContentsList(PDFList list) {
        return list.getListItems().stream().allMatch(item -> {
            String text = item.getLines().stream().map(PlainListProcessor::textOf).collect(Collectors.joining(" "));
            return NUMBERED_ENTRY.matcher(text).matches() && ENDS_WITH_PAGE.matcher(text).matches();
        });
    }

    private static boolean follows(String previous, String next) {
        String[] first = previous.split("\\.");
        String[] second = next.split("\\.");
        for (int i = 0; i < Math.min(first.length, second.length); i++) {
            int difference = Integer.parseInt(second[i]) - Integer.parseInt(first[i]);
            if (difference != 0) {
                return difference > 0;
            }
        }
        return second.length > first.length;
    }

    private static PDFList nest(List<Entry> entries) {
        return nest(entries.stream().map(entry -> entry.lines).collect(Collectors.toList()),
                entries.stream().map(Entry::depth).collect(Collectors.toList()));
    }

    /** One list of the given items, each under the last item of a smaller depth before it. */
    static PDFList nest(List<List<TextLine>> entries, List<Integer> entryDepths) {
        PDFList root = new PDFList();
        // the open item at each depth and the list that holds it
        List<ListItem> items = new ArrayList<>();
        List<Integer> depths = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            int depth = entryDepths.get(i);
            while (!depths.isEmpty() && depths.get(depths.size() - 1) >= depth) {
                depths.remove(depths.size() - 1);
                items.remove(items.size() - 1);
            }
            ListItem item = item(entries.get(i));
            if (items.isEmpty()) {
                root.add(item);
            } else {
                List<IObject> children = items.get(items.size() - 1).getContents();
                if (children.isEmpty()) {
                    children.add(new PDFList());
                }
                ((PDFList) children.get(0)).add(item);
            }
            items.add(item);
            depths.add(depth);
        }
        // a list takes in the area of an item when the item is added, without its later children
        uniteChildren(root);
        return root;
    }

    private static void uniteChildren(PDFList list) {
        for (ListItem item : list.getListItems()) {
            for (IObject child : item.getContents()) {
                uniteChildren((PDFList) child);
                item.getBoundingBox().union(child.getBoundingBox());
            }
            list.getBoundingBox().union(item.getBoundingBox());
        }
    }

    private static ListItem item(List<TextLine> lines) {
        ListItem item = new ListItem(new BoundingBox(), null);
        lines.forEach(item::add);
        return item;
    }

    private static String textOf(TextLine line) {
        return GeneratorUtils.getTextFromLines(List.of(line), OutputType.TXT).strip().replaceAll("\\s+", " ");
    }

    /** The contents of a table cell as one list, when most of its lines are references. */
    static List<IObject> processReferenceCell(List<IObject> contents) {
        List<List<TextLine>> entries = new ArrayList<>();
        int references = 0;
        for (IObject content : contents) {
            if (!(content instanceof TextLine)) {
                return contents;
            }
            String text = textOf((TextLine) content);
            if (entries.isEmpty() || !text.isEmpty() && Character.isUpperCase(text.charAt(0))) {
                entries.add(new ArrayList<>());
            }
            entries.get(entries.size() - 1).add((TextLine) content);
        }
        for (List<TextLine> entry : entries) {
            String text = entry.stream().map(PlainListProcessor::textOf).collect(Collectors.joining(" "));
            references += REFERENCE.matcher(text).matches() ? 1 : 0;
        }
        if (references < MIN_REFERENCES || references < MIN_REFERENCE_SHARE * entries.size()) {
            return contents;
        }
        PDFList list = new PDFList();
        entries.forEach(entry -> list.add(item(entry)));
        return new ArrayList<>(List.of(list));
    }

    static List<IObject> processTermColumns(List<IObject> contents) {
        List<IObject> result = new ArrayList<>(contents);
        for (int i = 0; i + 1 < result.size(); i++) {
            if (!(result.get(i) instanceof TextLine) || !(result.get(i + 1) instanceof TextLine)
                    || !INTRODUCTION.matcher(textOf((TextLine) result.get(i))).matches()) {
                continue;
            }
            Set<IObject> used = Collections.newSetFromMap(new IdentityHashMap<>());
            PDFList list = readTermColumns(result, i, used);
            if (list != null) {
                result.add(i + 1, list);
                result.removeIf(used::contains);
            }
        }
        return result;
    }

    private static final class Cell {
        final TextLine line = new TextLine();
        TextLine source;

        double left() {
            return line.getLeftX();
        }
    }

    private static PDFList readTermColumns(List<IObject> contents, int index, Set<IObject> used) {
        TextLine introduction = (TextLine) contents.get(index);
        double left = introduction.getLeftX();
        double right = introduction.getRightX();
        for (int i = index - 1; i >= 0 && index - i <= 4 && contents.get(i) instanceof TextLine; i--) {
            if (Math.abs(contents.get(i).getLeftX() - left) < 2 * introduction.getFontSize()) {
                right = Math.max(right, contents.get(i).getRightX());
            }
        }
        List<Cell> cells = new ArrayList<>();
        for (IObject object : contents) {
            if (object instanceof TextLine && object.getTopY() < introduction.getCenterY()
                    && object.getLeftX() >= left - COLUMN_TOLERANCE && object.getLeftX() < right
                    && object.getRightX() <= right + COLUMN_TOLERANCE) {
                cells.addAll(cellsOf((TextLine) object));
            }
        }
        cells.sort(Comparator.comparingDouble((Cell cell) -> -cell.line.getBaseLine()).thenComparingDouble(Cell::left));
        List<List<Cell>> columns = new ArrayList<>();
        double baseLine = introduction.getBaseLine();
        int rows = 0;
        for (int i = 0; i < cells.size(); ) {
            List<Cell> row = new ArrayList<>();
            double rowLine = cells.get(i).line.getBaseLine();
            while (i < cells.size() && rowLine - cells.get(i).line.getBaseLine() < COLUMN_TOLERANCE) {
                row.add(cells.get(i++));
            }
            row.sort(Comparator.comparingDouble(Cell::left));
            double size = row.get(0).line.getFontSize();
            if (baseLine - rowLine > (rows == 0 ? MAX_FIRST_ROW_GAP_RATIO : MAX_ROW_GAP_RATIO) * size || !addRow(columns, row, rows == 0)) {
                break;
            }
            baseLine = rowLine;
            rows++;
        }
        if (columns.size() < MIN_TERM_COLUMNS || columns.get(MIN_TERM_COLUMNS - 1).size() < MIN_TERM_ROWS) {
            return null;
        }
        PDFList list = new PDFList();
        for (List<Cell> column : columns) {
            for (Cell cell : column) {
                list.add(item(List.of(cell.line)));
                used.add(cell.source);
            }
        }
        return list;
    }

    private static boolean addRow(List<List<Cell>> columns, List<Cell> row, boolean first) {
        String font = first ? fontOf(row.get(0)) : fontOf(columns.get(0).get(0));
        for (Cell cell : row) {
            if (!TERM.matcher(textOf(cell.line)).matches() || !Objects.equals(font, fontOf(cell))) {
                return false;
            }
        }
        if (first) {
            row.forEach(cell -> columns.add(new ArrayList<>(List.of(cell))));
            return row.size() >= MIN_TERM_COLUMNS;
        }
        int[] places = new int[row.size()];
        int column = -1;
        for (int i = 0; i < places.length; i++) {
            do {
                column++;
            } while (column < columns.size() && Math.abs(columns.get(column).get(0).left() - row.get(i).left()) > COLUMN_TOLERANCE);
            if (column >= columns.size()) {
                return false;
            }
            places[i] = column;
        }
        for (int i = 0; i < places.length; i++) {
            columns.get(places[i]).add(row.get(i));
        }
        return true;
    }

    private static String fontOf(Cell cell) {
        return cell.line.getFirstTextChunk().getFontName();
    }

    /** The parts of a line that wide gaps set apart. */
    private static List<Cell> cellsOf(TextLine line) {
        List<Cell> cells = new ArrayList<>();
        TextChunk previous = null;
        for (TextChunk chunk : line.getTextChunks()) {
            if (chunk.isWhiteSpaceChunk() || chunk.isEmpty()) {
                continue;
            }
            if (previous == null || chunk.getLeftX() - previous.getRightX() > MIN_COLUMN_GAP_RATIO * chunk.getFontSize()) {
                Cell cell = new Cell();
                cell.source = line;
                cells.add(cell);
            }
            cells.get(cells.size() - 1).line.add(chunk);
            previous = chunk;
        }
        return cells;
    }
}
