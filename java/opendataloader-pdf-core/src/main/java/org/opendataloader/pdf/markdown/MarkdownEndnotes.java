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

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the notes a book collects at its end, under a title such as "Endnotes".
 *
 * <p>Notes at the foot of a page are told by their small type. Endnotes are often set in
 * the size of the body, as numbered lists that restart on every page and break wherever a
 * line happens to start with a year ("(2000) 'The affect heuristic..."). They came out as
 * plain lists, and every "[^12]" in the text pointed at nothing.
 *
 * <p>The notes are read line by line: a note starts at the line with the next number and
 * runs to the next note or heading. The result is used only if it defines nearly all the
 * references in the text; otherwise the section is written as before.
 */
final class MarkdownEndnotes {

    private static final Pattern TITLE = Pattern.compile(
            "(?iu)\\s*(?:end\\s?notes|notes|chú thích|ghi chú)\\s*:?\\s*");
    private static final Pattern NOTE = Pattern.compile("^\\s*(\\d{1,3})[.)]?\\s+\\S.*", Pattern.DOTALL);
    private static final Pattern REFERENCE = Pattern.compile("\u0001(\\d{1,3})\u0002");
    private static final int MIN_NOTES = 3;
    private static final double MIN_DEFINED_SHARE = 0.8;
    /** The title of the notes may be followed by the title of their first group. */
    private static final int MAX_HEADINGS_WITHOUT_NOTES = 2;

    /** The lines of one note, or lines that belong to none (label is null). */
    static final class Segment {
        private String label;
        final List<TextLine> lines = new ArrayList<>();

        Segment(String label) {
            this.label = label;
        }

        String getLabel() {
            return label;
        }
    }

    private MarkdownEndnotes() {
    }

    /**
     * What to write in place of each element of the notes section. An element whose lines
     * all continue a note begun earlier has an empty list; headings are not in the map.
     *
     * @param acrossPages whether a note may take in lines from the next page
     */
    static Map<IObject, List<Segment>> find(List<IObject> flat, boolean acrossPages) {
        for (int i = 0; i < flat.size(); i++) {
            if (!isTitle(flat.get(i))) {
                continue;
            }
            Set<String> defined = new HashSet<>();
            Map<IObject, List<Segment>> notes = read(flat, i + 1, acrossPages, defined);
            if (defined.size() < MIN_NOTES) {
                continue;
            }
            Set<String> references = references(flat, notes);
            long found = references.stream().filter(defined::contains).count();
            if (!references.isEmpty() && found >= MIN_DEFINED_SHARE * references.size()) {
                // Viewers hide a definition nothing refers to (its mark is inside an image,
                // say), so such a note is written out as ordinary text with its number.
                notes.values().forEach(segments -> segments.stream()
                        .filter(segment -> !references.contains(segment.label)).forEach(segment -> segment.label = null));
                return notes;
            }
        }
        return Map.of();
    }

    private static boolean isTitle(IObject object) {
        return object instanceof SemanticTextNode && ((SemanticTextNode) object).getValue() != null
                && TITLE.matcher(((SemanticTextNode) object).getValue()).matches();
    }

    private static Map<IObject, List<Segment>> read(List<IObject> flat, int start, boolean acrossPages, Set<String> defined) {
        Map<IObject, List<Segment>> result = new IdentityHashMap<>();
        int last = 0;
        int section = 1;
        int emptyHeadings = 0;
        Segment open = null;
        Integer openPage = null;
        for (int i = start; i < flat.size(); i++) {
            IObject object = flat.get(i);
            if (object instanceof SemanticHeaderOrFooter) {
                continue;
            }
            if (object instanceof SemanticHeading) {
                if (++emptyHeadings > MAX_HEADINGS_WITHOUT_NOTES) {
                    break;
                }
                open = null;
                continue;
            }
            List<TextLine> lines = new ArrayList<>();
            if (!(object instanceof SemanticTextNode || object instanceof PDFList) || !addLines(object, lines)) {
                open = null;
                continue;
            }
            if (!acrossPages && !Objects.equals(openPage, object.getPageNumber())) {
                open = null;
            }
            openPage = object.getPageNumber();
            List<Segment> segments = new ArrayList<>();
            boolean anyNote = open != null;
            for (TextLine line : lines) {
                Matcher matcher = NOTE.matcher(line.getValue());
                int number = matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
                // Numbers restart only under the heading of the next chapter's notes.
                boolean restarts = number == 1 && last > 1 && emptyHeadings > 0;
                if (number == last + 1 || restarts) {
                    section += restarts ? 1 : 0;
                    last = number;
                    emptyHeadings = 0;
                    open = new Segment(MarkdownGenerator.footnoteLabel(section, number));
                    defined.add(open.label);
                    segments.add(open);
                    anyNote = true;
                } else if (open == null) {
                    open = new Segment(null);
                    segments.add(open);
                }
                open.lines.add(line);
            }
            if (anyNote) {
                result.put(object, segments);
            }
            if (open != null && open.label == null) {
                open = null;
            }
        }
        return result;
    }

    /** Collects the lines of a text or list in reading order; false if it holds anything else. */
    private static boolean addLines(IObject object, List<TextLine> lines) {
        if (object instanceof SemanticTextNode) {
            lines.addAll(MarkdownEmphasis.linesOf((SemanticTextNode) object));
            return true;
        }
        if (!(object instanceof PDFList)) {
            return false;
        }
        for (ListItem item : ((PDFList) object).getListItems()) {
            lines.addAll(item.getLines());
            for (IObject content : item.getContents()) {
                if (!addLines(content, lines)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The labels the references in the text will be given, outside the notes themselves. */
    private static Set<String> references(List<IObject> flat, Map<IObject, List<Segment>> notes) {
        Set<String> labels = new HashSet<>();
        int[] state = {1, 0};
        for (IObject object : flat) {
            if (!notes.containsKey(object)) {
                addReferences(object, state, labels);
            }
        }
        return labels;
    }

    private static void addReferences(IObject object, int[] state, Set<String> labels) {
        if (object instanceof SemanticTextNode) {
            MarkdownEmphasis.linesOf((SemanticTextNode) object).forEach(line -> addReferences(line, state, labels));
        } else if (object instanceof PDFList) {
            for (ListItem item : ((PDFList) object).getListItems()) {
                item.getLines().forEach(line -> addReferences(line, state, labels));
                item.getContents().forEach(content -> addReferences(content, state, labels));
            }
        } else if (object instanceof TableBorder) {
            for (TableBorderRow row : ((TableBorder) object).getRows()) {
                for (TableBorderCell cell : row.getCells()) {
                    if (cell != null && cell.getRowNumber() == row.getRowNumber()) {
                        cell.getContents().forEach(content -> addReferences(content, state, labels));
                    }
                }
            }
        }
    }

    private static void addReferences(TextLine line, int[] state, Set<String> labels) {
        StringBuilder text = new StringBuilder();
        MarkdownGenerator.getTextFromLineForMarkdown(line, text);
        Matcher matcher = REFERENCE.matcher(text);
        while (matcher.find()) {
            int number = Integer.parseInt(matcher.group(1));
            if (number <= state[1]) {
                state[0]++;
            }
            state[1] = number;
            labels.add(MarkdownGenerator.footnoteLabel(state[0], number));
        }
    }
}
