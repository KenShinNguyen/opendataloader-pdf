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

import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns the lines under a "Contents" or "Index" title into nested lists, page after page.
 *
 * <p>{@link PlainListProcessor} knows a table of contents by its section and page numbers.
 * A contents page without page numbers, and an index, gave it nothing to go by, and their
 * entries ran together into paragraphs ("Summary 4 Reasoning with observation ..."). Here
 * the title says what the lines are, and each line's place on the page gives its level.
 *
 * <p>Works on text lines, before the general list and paragraph detection, and leaves the
 * section as it is unless its lines read as entries.
 */
final class TitledListingProcessor {

    private static final Pattern CONTENTS_TITLE = Pattern.compile(
        "(?iu)(?:table of )?contents|m\u1ee5c l\u1ee5c");
    private static final Pattern INDEX_TITLE = Pattern.compile(
        "(?iu)(?:subject |name |author |general )?index|ch\u1ec9 m\u1ee5c");
    /** "bias 12–13, 154", "synopsis of valid forms 351–354a", "average see mean". */
    private static final Pattern INDEX_ENTRY = Pattern.compile("(?s).*(?:\\d{1,4}[a-z]{0,2}|\\bsee (?:also )?\\p{L}.*|\\bxem .*)");
    /** Pages, or the rest of them, moved to the next line: "162–163". */
    private static final Pattern PAGES_ONLY = Pattern.compile("[\\d\\s,;–-]+[a-z]?");
    private static final Pattern UNFINISHED = Pattern.compile("(?s).*(?:[,;–-]|\\b(?:and|or|of|the|in|to|for|with|see|see also))");

    private static final Pattern NUMBERED_ITEM = Pattern.compile("^\\d{1,3}[.)]\\s");

    private static final int MIN_ENTRIES = 8;
    private static final double MAX_NUMBERED_SHARE = 0.7;
    private static final int MAX_ENTRY_WORDS = 25;
    private static final int MAX_AVERAGE_WORDS = 10;
    private static final double MIN_INDEX_SHARE = 0.6;
    private static final double MAX_SENTENCE_SHARE = 0.1;
    private static final double TITLE_SIZE_RATIO = 1.15;
    private static final double SAME_SIZE_TOLERANCE = 0.1;
    /** A pitch above this many font sizes leaves a blank line. */
    private static final double BLANK_LINE_RATIO = 1.6;
    private static final double MIN_BLANK_LINE_SHARE = 0.6;
    private static final double LEVEL_TOLERANCE = 3.0;

    private TitledListingProcessor() {
    }

    private static final class Entry {
        final List<TextLine> lines = new ArrayList<>();
        final int page;
        String text = "";

        Entry(int page) {
            this.page = page;
        }

        void add(TextLine line) {
            lines.add(line);
            text = (text + " " + textOf(line)).strip();
        }

        TextLine last() {
            return lines.get(lines.size() - 1);
        }
    }

    static void process(List<List<IObject>> contents) {
        for (int page = 0; page < contents.size(); page++) {
            List<IObject> objects = contents.get(page);
            for (int i = 0; objects != null && i < objects.size(); i++) {
                if (!(objects.get(i) instanceof TextLine)) {
                    continue;
                }
                String title = textOf((TextLine) objects.get(i));
                boolean index = INDEX_TITLE.matcher(title).matches();
                if (index || CONTENTS_TITLE.matcher(title).matches()) {
                    processSection(contents, page, i, index);
                }
            }
        }
    }

    private static void processSection(List<List<IObject>> contents, int titlePage, int titleIndex, boolean index) {
        TextLine title = (TextLine) contents.get(titlePage).get(titleIndex);
        List<List<TextLine>> pages = readLines(contents, titlePage, titleIndex);
        if (pages == null || pages.isEmpty() || pages.get(0).isEmpty()
            || title.getFontSize() < TITLE_SIZE_RATIO * pages.get(0).get(0).getFontSize()) {
            return;
        }
        boolean blankLines = hasBlankLines(pages);
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            Entry open = null;
            for (TextLine line : pages.get(i)) {
                if (open == null || !continues(open, line, index, blankLines)) {
                    open = new Entry(titlePage + i);
                    entries.add(open);
                }
                open.add(line);
            }
        }
        if (index) {
            // "Page numbers in italics refer to figures, a denotes appendix."
            while (!entries.isEmpty() && entries.get(0).text.endsWith(".")) {
                entries.remove(0);
            }
        }
        if (!isListing(entries, index)) {
            return;
        }
        List<Double> levels = levels(entries);
        for (int i = 0; i < pages.size(); i++) {
            List<List<TextLine>> items = new ArrayList<>();
            List<Integer> depths = new ArrayList<>();
            for (Entry entry : entries) {
                if (entry.page == titlePage + i) {
                    items.add(entry.lines);
                    depths.add(level(levels, entry));
                }
            }
            if (!items.isEmpty()) {
                PDFList list = PlainListProcessor.nest(items, depths);
                List<IObject> page = contents.get(titlePage + i);
                page.set(page.indexOf(items.get(0).get(0)), list);
                items.forEach(lines -> page.removeAll(lines));
            }
        }
    }

    /**
     * The lines of the section page by page, up to the next title, or null when it holds
     * anything but lines or is set in columns, whose indents are not levels.
     */
    private static List<List<TextLine>> readLines(List<List<IObject>> contents, int titlePage, int titleIndex) {
        List<List<TextLine>> pages = new ArrayList<>();
        double size = 0;
        for (int page = titlePage; page < contents.size() && contents.get(page) != null; page++) {
            List<IObject> objects = contents.get(page);
            List<TextLine> lines = new ArrayList<>();
            for (int i = page == titlePage ? titleIndex + 1 : 0; i < objects.size(); i++) {
                if (!(objects.get(i) instanceof TextLine)) {
                    // Links in a listing are often underlined.
                    if (objects.get(i) instanceof SemanticHeaderOrFooter || objects.get(i) instanceof LineArtChunk
                        || objects.get(i) instanceof LineChunk) {
                        continue;
                    }
                    return null;
                }
                TextLine line = (TextLine) objects.get(i);
                if (textOf(line).isEmpty()) {
                    continue;
                }
                size = size == 0 ? line.getFontSize() : size;
                if (line.getFontSize() >= TITLE_SIZE_RATIO * size) {
                    pages.add(lines);
                    return pages;
                }
                if (Math.abs(line.getFontSize() - size) > SAME_SIZE_TOLERANCE * size
                    || !lines.isEmpty() && line.getBaseLine() >= lines.get(lines.size() - 1).getBaseLine()) {
                    return null;
                }
                lines.add(line);
            }
            pages.add(lines);
        }
        return pages;
    }

    /** Whether most entries have a blank line between them, so that a line close to the last one continues it. */
    private static boolean hasBlankLines(List<List<TextLine>> pages) {
        int pitches = 0;
        int blank = 0;
        for (List<TextLine> lines : pages) {
            for (int i = 1; i < lines.size(); i++) {
                pitches++;
                blank += isBlankLineBetween(lines.get(i - 1), lines.get(i)) ? 1 : 0;
            }
        }
        return blank >= MIN_BLANK_LINE_SHARE * pitches;
    }

    private static boolean isBlankLineBetween(TextLine line, TextLine next) {
        return line.getBaseLine() - next.getBaseLine() > BLANK_LINE_RATIO * line.getFontSize();
    }

    private static boolean continues(Entry entry, TextLine line, boolean index, boolean blankLines) {
        if (isBlankLineBetween(entry.last(), line)) {
            return false;
        }
        String text = textOf(line);
        if (blankLines || PAGES_ONLY.matcher(text).matches()) {
            return true;
        }
        if (index) {
            return UNFINISHED.matcher(entry.text).matches();
        }
        boolean sameLeft = Math.abs(line.getLeftX() - entry.last().getLeftX()) <= LEVEL_TOLERANCE;
        // "PART II BEING REASONABLE IN AN UNREASONABLE" / "WORLD"
        boolean capitals = isCapitals(entry.text) && isCapitals(text);
        return Character.isLowerCase(text.codePointAt(0)) || sameLeft && (capitals || UNFINISHED.matcher(entry.text).matches());
    }

    private static boolean isCapitals(String text) {
        return text.codePoints().filter(Character::isUpperCase).count() > 1
            && text.codePoints().noneMatch(Character::isLowerCase);
    }

    private static boolean isListing(List<Entry> entries, boolean index) {
        if (entries.size() < MIN_ENTRIES) {
            return false;
        }
        int words = 0;
        int sentences = 0;
        int indexed = 0;
        int numbered = 0;
        for (Entry entry : entries) {
            int count = entry.text.split("\\s+").length;
            if (!index && count > MAX_ENTRY_WORDS) {
                return false;
            }
            words += count;
            sentences += entry.text.endsWith(".") ? 1 : 0;
            numbered += NUMBERED_ITEM.matcher(entry.text).find() ? 1 : 0;
            indexed += INDEX_ENTRY.matcher(entry.text).matches() ? 1 : 0;
        }
        if (numbered > MAX_NUMBERED_SHARE * entries.size()) {
            return false; // an ordinary numbered list, which keeps its numbers
        }
        return words <= MAX_AVERAGE_WORDS * entries.size() && sentences <= MAX_SENTENCE_SHARE * entries.size()
            && (!index || indexed >= MIN_INDEX_SHARE * entries.size());
    }

    /** The left edges of the entries, outermost first. */
    private static List<Double> levels(List<Entry> entries) {
        List<Double> lefts = new ArrayList<>();
        for (Entry entry : entries) {
            double left = entry.lines.get(0).getLeftX();
            if (lefts.stream().noneMatch(known -> Math.abs(known - left) <= LEVEL_TOLERANCE)) {
                lefts.add(left);
            }
        }
        Collections.sort(lefts);
        return lefts;
    }

    private static int level(List<Double> levels, Entry entry) {
        for (int i = 0; i < levels.size(); i++) {
            if (Math.abs(levels.get(i) - entry.lines.get(0).getLeftX()) <= LEVEL_TOLERANCE) {
                return i;
            }
        }
        return 0;
    }

    private static String textOf(TextLine line) {
        return GeneratorUtils.getTextFromLines(List.of(line), OutputType.TXT).strip().replaceAll("\\s+", " ");
    }
}
