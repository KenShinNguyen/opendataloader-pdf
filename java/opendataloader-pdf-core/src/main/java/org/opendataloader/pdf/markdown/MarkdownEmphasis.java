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

import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Marks bold, italic and subscript runs in a paragraph's finished text.
 *
 * <p>The text is put together first (line joins, hyphens, list labels, footnote references)
 * exactly as it is without emphasis; the styles of the source glyphs are then laid over it
 * by walking both side by side. The marks are control characters until
 * {@link #resolve}, so escaping in between cannot touch them. Text that cannot be lined up
 * with its glyphs is left unmarked.
 */
final class MarkdownEmphasis {

    private static final int BOLD = 1;
    private static final int ITALIC = 2;
    private static final int SUBSCRIPT = 4;

    private static final char BOLD_MARK = '\u0003';
    private static final char ITALIC_MARK = '\u0004';
    private static final char SUBSCRIPT_START = '\u0005';
    private static final char SUBSCRIPT_END = '\u0006';

    /**
     * The weight in the font name; subset fonts often declare no usable weight themselves.
     * TeX documents name theirs "NimbusRomNo9L-Medi", "-ReguItal", "CMBX10" and "CMTI10".
     */
    private static final Pattern BOLD_NAME = Pattern.compile("(?i:bold|black|heavy)|-Medi(?:Ital)?$|\\b(?:CM|SF)BX");
    private static final Pattern ITALIC_NAME = Pattern.compile(
        "(?i:italic|oblique)|-(?:[A-Za-z]*[a-z])?It(?:al)?$|\\b(?:CM|SF)(?:BX)?TI");
    private static final Pattern ROMAN_NUMBER = Pattern.compile("[ivxlc]{2,}");
    private static final Pattern CONTENTS_ENTRY = Pattern.compile("\\P{Punct}[^\n]*\\s\\d{1,4}\\s*");
    /** Glyphs the finished text may lack in one place: a stripped list label, a dropped hyphen. */
    private static final int MAX_SKIPPED = 12;
    /** Characters that must agree again after a gap. */
    private static final int RESYNC_LENGTH = 4;
    private static final double MAX_SUBSCRIPT_SIZE_RATIO = 0.8;
    private static final double MIN_SUBSCRIPT_DROP = 0.03;
    private static final double MAX_SUBSCRIPT_DROP = 0.5;
    private static final int MAX_SUBSCRIPT_LENGTH = 3;

    private MarkdownEmphasis() {
    }

    static List<TextLine> linesOf(SemanticTextNode node) {
        List<TextLine> lines = new ArrayList<>();
        for (TextColumn column : node.getColumns()) {
            for (TextBlock block : column.getBlocks()) {
                lines.addAll(block.getLines());
            }
        }
        return lines;
    }

    /**
     * @param plainPrefix characters at the start of the text to leave unmarked (a list label)
     * @param heading     whether the text is a heading, which is emphasised as a whole already
     * @param cell        whether the text stands in a table, where a cell set in bold as a
     *                    whole is a header or a label
     */
    static String mark(String text, List<TextLine> lines, int plainPrefix, boolean heading, boolean cell) {
        if (text.indexOf('*') >= 0 || text.chars().anyMatch(c -> c >= BOLD_MARK && c <= SUBSCRIPT_END)) {
            return text;
        }
        StringBuilder glyphs = new StringBuilder();
        List<Integer> glyphStyles = new ArrayList<>();
        collectGlyphs(lines, glyphs, glyphStyles);
        int[] styles = align(text, glyphs, glyphStyles);
        if (styles == null) {
            return text;
        }
        boolean wholeBold = true;
        for (int i = 0; i < styles.length; i++) {
            wholeBold &= (styles[i] & BOLD) != 0 || !Character.isLetterOrDigit(text.charAt(i));
        }
        // and so is a line of a table of contents ("Exercise 3.1 109")
        boolean label = cell || CONTENTS_ENTRY.matcher(text).matches();
        int kept = heading ? SUBSCRIPT : label && wholeBold ? ITALIC | SUBSCRIPT : BOLD | ITALIC | SUBSCRIPT;
        for (int i = 0; i < styles.length; i++) {
            styles[i] = styles[i] & (i < plainPrefix ? SUBSCRIPT : kept);
        }
        return insertMarks(text, styles);
    }

    /** @param html whether the text stands in an HTML table, where Markdown is not read */
    static String resolve(String text, boolean html) {
        String result = text;
        if (html) {
            result = pairTags(pairTags(result, BOLD_MARK, "strong"), ITALIC_MARK, "em");
        }
        return result.replace(String.valueOf(BOLD_MARK), "**").replace(String.valueOf(ITALIC_MARK), "*")
                .replace(String.valueOf(SUBSCRIPT_START), "<sub>").replace(String.valueOf(SUBSCRIPT_END), "</sub>");
    }

    private static String pairTags(String text, char mark, String tag) {
        StringBuilder result = new StringBuilder(text.length() + 16);
        boolean open = false;
        for (char c : text.toCharArray()) {
            if (c == mark) {
                result.append(open ? "</" : "<").append(tag).append('>');
                open = !open;
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

    private static void collectGlyphs(List<TextLine> lines, StringBuilder glyphs, List<Integer> styles) {
        for (TextLine line : lines) {
            TextChunk previous = null;
            for (TextChunk chunk : line.getTextChunks()) {
                if (chunk.getValue() == null || chunk.getValue().isBlank()) {
                    continue;
                }
                int style = styleOf(chunk) | (isSubscript(chunk, previous) ? SUBSCRIPT : 0);
                String value = MarkdownGenerator.expandLigatures(chunk.getValue());
                for (int i = 0; i < value.length(); i++) {
                    if (!isIgnored(value.charAt(i))) {
                        glyphs.append(value.charAt(i));
                        styles.add(style);
                    }
                }
                if ((style & SUBSCRIPT) == 0) {
                    previous = chunk;
                }
            }
        }
    }

    private static int styleOf(TextChunk chunk) {
        String font = chunk.getFontName() == null ? "" : chunk.getFontName();
        boolean bold = BOLD_NAME.matcher(font).find();
        boolean italic = ITALIC_NAME.matcher(font).find();
        return (bold ? BOLD : 0) | (italic ? ITALIC : 0);
    }

    /** The "2" of H₂O: short, clearly smaller than the letter right before it, and lowered. */
    private static boolean isSubscript(TextChunk chunk, TextChunk previous) {
        String value = chunk.getValue().trim();
        if (previous == null || value.length() > MAX_SUBSCRIPT_LENGTH
                || !value.chars().allMatch(Character::isLetterOrDigit)) {
            return false;
        }
        String before = previous.getValue();
        double size = previous.getFontSize();
        double drop = previous.getBaseLine() - chunk.getBaseLine();
        return Character.isLetterOrDigit(before.charAt(before.length() - 1))
                && chunk.getFontSize() <= size * MAX_SUBSCRIPT_SIZE_RATIO
                && drop >= size * MIN_SUBSCRIPT_DROP && drop <= size * MAX_SUBSCRIPT_DROP;
    }

    private static boolean isIgnored(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c < ' ';
    }

    /** The style of every character of the text, or null when it does not follow the glyphs. */
    private static int[] align(String text, StringBuilder glyphs, List<Integer> glyphStyles) {
        int[] styles = new int[text.length()];
        int next = 0;
        int unmatched = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isIgnored(c)) {
                continue;
            }
            int found = next < glyphs.length() && glyphs.charAt(next) == c ? next : resync(text, i, glyphs, next);
            if (found < 0) {
                // "~~" around struck text has no glyphs
                if (c != '~' && ++unmatched > 2) {
                    return null;
                }
                continue;
            }
            styles[i] = glyphStyles.get(found);
            next = found + 1;
        }
        return styles;
    }

    private static int resync(String text, int from, StringBuilder glyphs, int next) {
        StringBuilder wanted = new StringBuilder();
        for (int i = from; i < text.length() && wanted.length() < RESYNC_LENGTH; i++) {
            if (!isIgnored(text.charAt(i))) {
                wanted.append(text.charAt(i));
            }
        }
        int found = glyphs.indexOf(wanted.toString(), next);
        return found >= 0 && found - next <= MAX_SKIPPED ? found : -1;
    }

    private static String insertMarks(String text, int[] styles) {
        StringBuilder[] before = new StringBuilder[text.length() + 1];
        for (int start = 0; start < text.length(); ) {
            if (isIgnored(text.charAt(start)) || styles[start] == 0) {
                start++;
                continue;
            }
            int style = styles[start];
            int end = start + 1;
            for (int i = end; i < text.length() && (isIgnored(text.charAt(i)) || styles[i] == style); i++) {
                // a run ends at a control character (a footnote reference), not at a space
                if (text.charAt(i) < ' ' && !Character.isWhitespace(text.charAt(i))) {
                    break;
                }
                if (!isIgnored(text.charAt(i))) {
                    end = i + 1;
                }
            }
            addMarks(text, styles, start, end, before);
            start = end;
        }
        StringBuilder result = new StringBuilder(text.length() + 16);
        for (int i = 0; i <= text.length(); i++) {
            if (before[i] != null) {
                result.append(before[i]);
            }
            if (i < text.length()) {
                result.append(text.charAt(i));
            }
        }
        return result.toString();
    }

    private static void addMarks(String text, int[] styles, int start, int end, StringBuilder[] before) {
        int style = styles[start];
        if ((style & SUBSCRIPT) != 0) {
            marksAt(before, start).append(SUBSCRIPT_START);
            marksAt(before, end).insert(0, SUBSCRIPT_END);
            return;
        }
        // CommonMark opens emphasis in front of punctuation only after a space or
        // punctuation, and closes it behind punctuation only before one.
        while (start < end && !Character.isLetterOrDigit(text.charAt(start))
                && start > 0 && Character.isLetterOrDigit(text.charAt(start - 1))) {
            start++;
        }
        while (end > start && end < text.length() && Character.isLetterOrDigit(text.charAt(end))
                && !Character.isLetterOrDigit(text.charAt(end - 1))) {
            end--;
        }
        while (start < end && isIgnored(text.charAt(start))) {
            start++;
        }
        while (end > start && isIgnored(text.charAt(end - 1))) {
            end--;
        }
        // bold page and exercise numbers are layout, not emphasis
        boolean hasText = text.substring(start, end).chars().anyMatch(Character::isLetter)
                && !ROMAN_NUMBER.matcher(text.substring(start, end)).matches();
        // Two runs without a space between them would run their marks together.
        if (!hasText || before[start] != null) {
            return;
        }
        String mark = ((style & BOLD) != 0 ? String.valueOf(BOLD_MARK) : "")
                + ((style & ITALIC) != 0 ? String.valueOf(ITALIC_MARK) : "");
        marksAt(before, start).append(mark);
        marksAt(before, end).append(new StringBuilder(mark).reverse());
    }

    private static StringBuilder marksAt(StringBuilder[] before, int index) {
        if (before[index] == null) {
            before[index] = new StringBuilder();
        }
        return before[index];
    }
}
