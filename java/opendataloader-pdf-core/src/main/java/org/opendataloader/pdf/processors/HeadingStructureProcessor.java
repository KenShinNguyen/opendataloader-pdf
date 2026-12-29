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

import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Document-level clean-up of headings that the per-page heading detection cannot do on its
 * own, found converting a book:
 * <ul>
 *   <li>a chapter number set on its own line above the chapter title ("13" / "Intuition as
 *   a must-have...") came out as two headings, the title one level below its own number;</li>
 *   <li>a letter-spaced display word came out split ("Par t 5");</li>
 *   <li>section headings sat at H5/H6, because every distinct text style - a boxed
 *   "SCENARIO" label, a single odd heading - claimed a level of its own between the
 *   chapter title and the sections, although none of them actually contains the sections.</li>
 * </ul>
 */
public final class HeadingStructureProcessor {

    private static final Pattern CHAPTER_NUMBER = Pattern.compile("\\d{1,3}|[IVXLC]{1,7}");
    /** "Par t": a word with its last letter split off by letter-spacing. */
    private static final Pattern SPLIT_LAST_LETTER = Pattern.compile("\\b([A-Za-z]{2,}) ([b-hj-z])\\b");
    private static final int MAX_HEADING_LEVEL = 6;

    private HeadingStructureProcessor() {
    }

    /** The label above a numbered box, "Garden Tip 4.2". */
    private static final Pattern BOX_LABEL = Pattern.compile("(\\p{Lu}\\p{L}+(?: \\p{L}+){0,3}) \\d{1,2}[.-]\\d{1,2}");

    /**
     * Gives every label of a numbered series the same role. The label of a box above a title
     * looks like the first line of a passage, while the same label on its own was a heading.
     */
    static void promoteLabelSeries(List<List<IObject>> contents) {
        Map<String, SemanticTextNode> series = new HashMap<>();
        forEachLabel(contents, (page, index, node, label) -> {
            if (node instanceof SemanticHeading) {
                series.merge(label, node, (a, b) -> a.getFontSize() <= b.getFontSize() ? a : b);
            }
        });
        if (series.isEmpty()) {
            return;
        }
        forEachLabel(contents, (page, index, node, label) -> {
            SemanticTextNode heading = series.get(label);
            if (heading != null && node.getClass() == SemanticParagraph.class
                    && node.getFontSize() >= heading.getFontSize() - 0.1
                    && Math.abs(node.getFontWeight() - heading.getFontWeight()) < 1) {
                SemanticHeading promoted = new SemanticHeading(node);
                page.set(index, promoted);
                StaticLayoutContainers.getHeadings().add(promoted);
            }
        });
    }

    private interface LabelVisitor {
        void visit(List<IObject> page, int index, SemanticTextNode node, String label);
    }

    private static void forEachLabel(List<List<IObject>> contents, LabelVisitor visitor) {
        for (List<IObject> page : contents) {
            for (int i = 0; page != null && i < page.size(); i++) {
                if (page.get(i) instanceof SemanticTextNode) {
                    SemanticTextNode node = (SemanticTextNode) page.get(i);
                    Matcher label = BOX_LABEL.matcher(node.getValue() == null ? "" : node.getValue().trim());
                    if (node.getLinesNumber() == 1 && label.matches()) {
                        visitor.visit(page, i, node, label.group(1));
                    }
                }
            }
        }
    }

    /**
     * Joins a heading that is only a chapter number onto the heading right after it on the
     * same page, and repairs letter-spaced words in every heading.
     */
    public static void mergeChapterNumbersAndRepairSpacing(List<List<IObject>> contents) {
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            List<IObject> pageContents = contents.get(pageNumber);
            if (pageContents == null) {
                continue;
            }
            List<IObject> result = new ArrayList<>(pageContents.size());
            for (int i = 0; i < pageContents.size(); i++) {
                IObject current = pageContents.get(i);
                if (current instanceof SemanticHeading) {
                    repairLetterSpacing((SemanticHeading) current);
                    if (i + 1 < pageContents.size() && pageContents.get(i + 1) instanceof SemanticHeading
                            && joinChapterNumber((SemanticHeading) current, (SemanticHeading) pageContents.get(i + 1))) {
                        List<SemanticHeading> headings = StaticLayoutContainers.getHeadings();
                        if (headings != null) {
                            headings.remove(current);
                        }
                        continue;
                    }
                }
                result.add(current);
            }
            contents.set(pageNumber, result);
        }
    }

    private static boolean joinChapterNumber(SemanticHeading number, SemanticHeading title) {
        String value = number.getValue();
        String titleValue = title.getValue();
        if (value == null || titleValue == null || !CHAPTER_NUMBER.matcher(value.trim()).matches()
                || titleValue.trim().isEmpty() || CHAPTER_NUMBER.matcher(titleValue.trim()).matches()) {
            return false;
        }
        TextChunk firstChunk = firstChunk(title);
        if (firstChunk == null || firstChunk.getValue() == null) {
            return false;
        }
        firstChunk.setValue(value.trim() + " " + firstChunk.getValue());
        return true;
    }

    private static void repairLetterSpacing(SemanticHeading heading) {
        for (TextLine line : lines(heading)) {
            for (TextChunk chunk : line.getTextChunks()) {
                String value = chunk.getValue();
                if (value != null && value.indexOf(' ') > 0) {
                    chunk.setValue(joinSplitLastLetters(value));
                }
            }
            joinSplitLastLetterChunks(line.getTextChunks());
        }
    }

    static String joinSplitLastLetters(String value) {
        Matcher matcher = SPLIT_LAST_LETTER.matcher(value);
        StringBuilder result = new StringBuilder();
        int copied = 0;
        while (matcher.find()) {
            String joined = matcher.group(1) + matcher.group(2);
            if (GeneratorUtils.isEnglishWord(joined)) {
                result.append(value, copied, matcher.start()).append(joined);
                copied = matcher.end();
            }
        }
        result.append(value, copied, value.length());
        return result.toString();
    }

    /** The same split when "Par" and "t" ended up in separate chunks. */
    private static void joinSplitLastLetterChunks(List<TextChunk> chunks) {
        for (int i = 0; i + 1 < chunks.size(); i++) {
            TextChunk left = chunks.get(i);
            int next = i + 1;
            while (next < chunks.size() && chunks.get(next).getValue() != null
                    && chunks.get(next).getValue().isBlank()) {
                next++;
            }
            if (next >= chunks.size()) {
                return;
            }
            TextChunk right = chunks.get(next);
            String leftValue = left.getValue();
            String rightValue = right.getValue();
            if (leftValue == null || rightValue == null || !rightValue.matches("[b-hj-z]")) {
                continue;
            }
            Matcher lastWord = Pattern.compile("([A-Za-z]{2,})$").matcher(leftValue);
            if (lastWord.find() && GeneratorUtils.isEnglishWord(lastWord.group(1) + rightValue)) {
                left.setValue(leftValue + rightValue);
                right.setValue("");
                for (int k = i + 1; k < next; k++) {
                    chunks.get(k).setValue("");
                }
            }
        }
    }

    /**
     * Re-levels headings by how they actually nest. Each distinct text style gets a level
     * of its own in {@link HeadingProcessor#detectHeadingsLevels()}; a style that never
     * contains the headings below it in reading order (a boxed label, a one-off heading)
     * still pushes them a level deeper. Here a style's level is one below the style that
     * most often precedes it directly as its nearest shallower heading - its real parent -
     * so sections that follow chapter titles become the level after the chapter title.
     */
    public static void relevelHeadings(List<List<IObject>> contents) {
        List<SemanticHeading> ordered = new ArrayList<>();
        for (List<IObject> pageContents : contents) {
            if (pageContents == null) {
                continue;
            }
            for (IObject object : pageContents) {
                if (object instanceof SemanticHeading) {
                    ordered.add((SemanticHeading) object);
                }
            }
        }
        if (ordered.size() < 2) {
            return;
        }
        TreeSet<Integer> levels = new TreeSet<>();
        Map<Integer, Map<Integer, Integer>> parentCounts = new HashMap<>();
        int previousLevel = -1;
        for (SemanticHeading heading : ordered) {
            int level = heading.getHeadingLevel() == null ? 1 : heading.getHeadingLevel();
            levels.add(level);
            if (previousLevel > 0 && previousLevel < level) {
                parentCounts.computeIfAbsent(level, key -> new HashMap<>()).merge(previousLevel, 1, Integer::sum);
            }
            previousLevel = level;
        }
        Map<Integer, Integer> newLevels = new TreeMap<>();
        Integer previous = null;
        for (Integer level : levels) {
            int newLevel;
            if (previous == null) {
                newLevel = 1;
            } else {
                Integer parent = mostCommonParent(parentCounts.get(level));
                newLevel = Math.min(MAX_HEADING_LEVEL,
                        (parent != null ? newLevels.get(parent) : newLevels.get(previous)) + 1);
            }
            newLevels.put(level, newLevel);
            previous = level;
        }
        // The first section may precede the largest display style (e.g.
        // an introduction before Part 1). Nest only under visible ancestors.
        List<Integer> ancestors = new ArrayList<>();
        for (SemanticHeading heading : ordered) {
            int level = heading.getHeadingLevel() == null ? 1 : heading.getHeadingLevel();
            int rank = newLevels.get(level);
            while (!ancestors.isEmpty() && ancestors.get(ancestors.size() - 1) >= rank) {
                ancestors.remove(ancestors.size() - 1);
            }
            ancestors.add(rank);
            heading.setHeadingLevel(ancestors.size());
        }
    }

    private static Integer mostCommonParent(Map<Integer, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return null;
        }
        Integer best = null;
        for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
            if (best == null || entry.getValue() > counts.get(best)
                    || (entry.getValue().equals(counts.get(best)) && entry.getKey() > best)) {
                best = entry.getKey();
            }
        }
        return best;
    }

    private static TextChunk firstChunk(SemanticHeading heading) {
        for (TextLine line : lines(heading)) {
            for (TextChunk chunk : line.getTextChunks()) {
                if (chunk.getValue() != null && !chunk.getValue().isBlank()) {
                    return chunk;
                }
            }
        }
        return null;
    }

    private static List<TextLine> lines(SemanticHeading heading) {
        List<TextLine> lines = new ArrayList<>();
        for (TextColumn column : heading.getColumns()) {
            for (TextBlock block : column.getBlocks()) {
                lines.addAll(block.getLines());
            }
        }
        return lines;
    }
}
