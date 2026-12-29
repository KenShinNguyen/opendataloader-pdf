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

import org.opendataloader.pdf.utils.BulletedParagraphUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.TextAlignment;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.CaptionUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ChunksMergeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;

import java.util.*;
import java.util.regex.Pattern;

public class ParagraphProcessor {

    public static final double DIFFERENT_LINES_PROBABILITY = 0.75;
    /** A line at least this much bolder (a regular-to-bold step is 300) is set apart. */
    private static final double MIN_HEADING_WEIGHT_STEP = 200;
    /** A line whose largest glyphs are at least this many times larger is set apart. */
    private static final double MIN_HEADING_SIZE_RATIO = 1.15;

    public static List<IObject> processParagraphs(List<IObject> contents) {
        DocumentProcessor.setIndexesForContentsList(contents);
        List<TextBlock> blocks = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof TextLine) {
                blocks.add(new TextBlock((TextLine) content));
            }
        }
        List<TextBlock> paragraphs = new ArrayList<>(blocks.size());
        boolean glossary = isGlossary(blocks);
        for (List<TextBlock> run : splitAtParagraphGaps(blocks)) {
            paragraphs.addAll(detectParagraphs(run, glossary));
        }
        return getContentsWithDetectedParagraphs(contents, paragraphs);
    }

    private static List<TextBlock> detectParagraphs(List<TextBlock> blocks, boolean glossary) {
        blocks = joinRunInLabels(blocks, glossary);
        blocks = detectParagraphsWithJustifyAlignments(blocks);
        blocks = detectFirstAndLastLinesOfParagraphsWithJustifyAlignments(blocks);
        blocks = detectParagraphsWithLeftAlignments(blocks, true);
        blocks = detectParagraphsWithLeftAlignments(blocks, false);
        blocks = detectFirstLinesOfParagraphWithLeftAlignments(blocks);
        blocks = detectParagraphsWithCenterAlignments(blocks);
        blocks = detectParagraphsWithRightAlignments(blocks);
        blocks = detectTwoLinesParagraphs(blocks);
        return joinBoldTails(processOtherLines(blocks));
    }

    /** A line pitch this many times the pitch next to it leaves a blank space between paragraphs. */
    private static final double PARAGRAPH_GAP_RATIO = 1.45;
    /** Lines closer than this share of the font size are scripts or fragments, not a line pitch. */
    private static final double MIN_LINE_PITCH_RATIO = 0.8;
    /** A line ending this many font sizes short of the text it stands in is the last of its paragraph. */
    private static final double SHORT_LINE_RATIO = 2.0;
    private static final double SAME_SIZE_TOLERANCE = 0.05;
    /** A gap this wide between two paragraphs of one pitch divides them even after a line that fills the column. */
    private static final double WIDE_GAP_RATIO = 1.7;
    private static final double SAME_PITCH_TOLERANCE = 0.1;
    private static final double BOLD_WEIGHT = 600;
    private static final double MOSTLY_BOLD = 0.9;
    private static final Pattern LABEL = Pattern.compile("^\\p{Lu}\\p{L}+(?: \\d{1,2})?:\\s");
    private static final String SENTENCE_END = ".?!:;\u2026";
    private static final String CLOSING_MARKS = "\u201d\u2019\"')]";

    /**
     * Cuts the lines where the page leaves a blank space between paragraphs. The passes
     * below decide on alignment and compare two blocks at a time, so a short paragraph (a
     * definition of two lines) used to run into the one below it across a gap twice the
     * line pitch. The pitch is compared with the lines right above and below, never with
     * a fixed size, so double-spaced text is not cut.
     */
    private static List<List<TextBlock>> splitAtParagraphGaps(List<TextBlock> blocks) {
        List<List<TextBlock>> runs = new ArrayList<>();
        List<TextBlock> run = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            if (!run.isEmpty() && (isParagraphGap(blocks, i) || isRecolouredHeading(blocks, i))) {
                runs.add(run);
                run = new ArrayList<>();
            }
            run.add(blocks.get(i));
        }
        if (!run.isEmpty()) {
            runs.add(run);
        }
        return runs;
    }

    private static boolean isParagraphGap(List<TextBlock> blocks, int index) {
        TextLine line = blocks.get(index - 1).getLastLine();
        TextLine next = blocks.get(index).getFirstLine();
        double gap = linePitch(line, next);
        if (Double.isNaN(gap)) {
            return false;
        }
        if (gap > PARAGRAPH_GAP_RATIO * line.getFontSize() && isSetApartByWeight(line, next)) {
            return true;
        }
        double above = index > 1 ? linePitch(blocks.get(index - 2).getLastLine(), line) : Double.NaN;
        double below = index + 1 < blocks.size()
            ? linePitch(next, blocks.get(index + 1).getFirstLine()) : Double.NaN;
        double pitch = Double.isNaN(above) ? below : Double.isNaN(below) ? above : Math.min(above, below);
        if (Double.isNaN(pitch) || gap <= PARAGRAPH_GAP_RATIO * pitch) {
            return false;
        }
        String text = line.getValue().trim();
        String nextText = next.getValue().trim();
        if (text.isEmpty() || nextText.isEmpty()) {
            return false;
        }
        if (endsSentence(text)) {
            return true;
        }
        // Without a full stop the sentence may go on past a tall formula or a figure.
        double right = Math.max(next.getRightX(), Double.isNaN(above) ? 0 : blocks.get(index - 2).getLastLine().getRightX());
        boolean betweenParagraphs = gap >= WIDE_GAP_RATIO * pitch && Math.abs(above - below) <= SAME_PITCH_TOLERANCE * pitch;
        return !Character.isLowerCase(nextText.codePointAt(0))
            && (betweenParagraphs || line.getRightX() < right - SHORT_LINE_RATIO * line.getFontSize());
    }

    /**
     * Whether the weight of two lines with a blank space between them shows that the second
     * starts a paragraph: a bold term up to its colon, a bold term under another one, or a
     * line all in bold ("Conclusion: ...") under a complete sentence that is not.
     */
    private static boolean isSetApartByWeight(TextLine line, TextLine next) {
        String nextText = next.getValue().trim();
        if (startsWithBoldLabel(next)) {
            return true;
        }
        if (nextText.isEmpty() || !Character.isUpperCase(nextText.codePointAt(0))) {
            return false;
        }
        double share = boldShare(line);
        double nextShare = boldShare(next);
        if (share < 1 && nextShare >= MOSTLY_BOLD && LABEL.matcher(nextText).find()) {
            // "Conclusion: ...", whatever the line above ends with and even if its full stop is plain
            return true;
        }
        return nextShare == 1 && share < 1 && endsSentence(line.getValue().trim())
            || share < 1 && nextShare < 1 && startsBold(line) && startsBold(next);
    }

    static boolean startsBold(TextLine line) {
        for (TextChunk chunk : line.getTextChunks()) {
            if (!chunk.isWhiteSpaceChunk()) {
                return chunk.getFontWeight() >= BOLD_WEIGHT;
            }
        }
        return false;
    }

    /** Share of the characters of a line that are set in bold. */
    static double boldShare(TextLine line) {
        int bold = 0;
        int all = 0;
        for (TextChunk chunk : line.getTextChunks()) {
            if (!chunk.isWhiteSpaceChunk()) {
                all += chunk.getValue().length();
                bold += chunk.getFontWeight() >= BOLD_WEIGHT ? chunk.getValue().length() : 0;
            }
        }
        return all == 0 ? 0 : (double) bold / all;
    }

    /**
     * Whether the line opens with a term in bold up to a colon and goes on in plain weight:
     * "Theory: a general explanation of ...". Under a blank space it starts a paragraph,
     * whatever the line above looks like.
     */
    static boolean startsWithBoldLabel(TextLine line) {
        StringBuilder label = new StringBuilder();
        double weight = 0;
        for (TextChunk chunk : line.getTextChunks()) {
            if (chunk.isWhiteSpaceChunk()) {
                label.append(' ');
                continue;
            }
            if (label.toString().isBlank()) {
                weight = chunk.getFontWeight();
                if (weight < BOLD_WEIGHT) {
                    return false;
                }
            } else if (chunk.getFontWeight() <= weight - MIN_HEADING_WEIGHT_STEP) {
                return label.toString().trim().endsWith(":") || chunk.getValue().trim().startsWith(":");
            }
            label.append(chunk.getValue());
        }
        return false;
    }

    static boolean endsSentence(String text) {
        int end = text.length() - 1;
        while (end > 0 && CLOSING_MARKS.indexOf(text.charAt(end)) >= 0) {
            end--;
        }
        return SENTENCE_END.indexOf(text.charAt(end)) >= 0;
    }

    /** Baseline distance of two lines of one column set in the same size, NaN for any other pair. */
    private static double linePitch(TextLine line, TextLine next) {
        double size = line.getFontSize();
        double pitch = line.getBaseLine() - next.getBaseLine();
        if (size <= 0 || pitch < MIN_LINE_PITCH_RATIO * size
            || Math.abs(size - next.getFontSize()) > SAME_SIZE_TOLERANCE * size
            || !Objects.equals(line.getPageNumber(), next.getPageNumber())
            || Math.min(line.getRightX(), next.getRightX()) <= Math.max(line.getLeftX(), next.getLeftX())) {
            return Double.NaN;
        }
        return pitch;
    }

    /** Two bold lines, each in a colour of its own: a chapter title over the title of its first box. */
    private static boolean isRecolouredHeading(List<TextBlock> blocks, int index) {
        TextLine line = blocks.get(index - 1).getLastLine();
        TextLine next = blocks.get(index).getFirstLine();
        String nextText = next.getValue().trim();
        if (nextText.isEmpty() || Character.isLowerCase(nextText.codePointAt(0))
            || averageWeight(line) < BOLD_WEIGHT || averageWeight(next) < BOLD_WEIGHT) {
            return false;
        }
        double[] colour = singleColour(line);
        double[] nextColour = singleColour(next);
        return colour != null && nextColour != null && !sameColour(colour, nextColour);
    }

    private static double[] singleColour(TextLine line) {
        double[] colour = null;
        for (TextChunk chunk : line.getTextChunks()) {
            if (chunk.isWhiteSpaceChunk()) {
                continue;
            }
            double[] current = chunk.getFontColor();
            if (current == null || colour != null && !sameColour(colour, current)) {
                return null;
            }
            colour = current;
        }
        return colour;
    }

    private static boolean sameColour(double[] first, double[] second) {
        // [0] and [0, 0, 0] are both black, in different colour spaces: no evidence.
        if (first.length != second.length) {
            return true;
        }
        for (int i = 0; i < first.length; i++) {
            if (Math.abs(first[i] - second[i]) > 0.02) {
                return false;
            }
        }
        return true;
    }

    /**
     * Joins a bold label that fills a line of its own ("Advice and warnings:") to the
     * definition that runs on under it in lower case, in plain weight and indented. Read
     * apart, the label came out as a heading.
     */
    private static List<TextBlock> joinRunInLabels(List<TextBlock> blocks, boolean glossary) {
        List<TextBlock> result = new ArrayList<>(blocks.size());
        for (TextBlock block : blocks) {
            TextBlock previous = result.isEmpty() ? null : result.get(result.size() - 1);
            if (previous != null && previous.getLinesNumber() == 1 && isRunInLabel(previous.getLastLine(), block.getFirstLine(), glossary)) {
                previous.add(block.getLines());
                previous.setTextAlignment(TextAlignment.LEFT);
                previous.setHasStartLine(true);
            } else {
                result.add(block);
            }
        }
        return result;
    }

    /**
     * Joins the end of a bold term that wrapped to a line of its own ("... searching and
     * <b>close</b>" / "<b>reading</b>.") to its sentence. The line is all in bold, unlike the
     * sentence, which had set it apart as a heading.
     */
    private static List<TextBlock> joinBoldTails(List<TextBlock> blocks) {
        List<TextBlock> result = new ArrayList<>(blocks.size());
        for (TextBlock block : blocks) {
            TextBlock previous = result.isEmpty() ? null : result.get(result.size() - 1);
            if (previous != null && block.getLinesNumber() == 1 && isBoldTail(previous.getLastLine(), block.getFirstLine())) {
                previous.add(block.getLines());
            } else {
                result.add(block);
            }
        }
        return result;
    }

    private static boolean isBoldTail(TextLine line, TextLine next) {
        String text = line.getValue().trim();
        String nextText = next.getValue().trim();
        TextChunk last = line.getLastTextChunk();
        double pitch = linePitch(line, next);
        return !text.isEmpty() && !nextText.isEmpty() && Character.isLowerCase(nextText.codePointAt(0))
            && Character.isLetter(text.codePointBefore(text.length())) && boldShare(line) < 1
            && last != null && last.getFontWeight() >= BOLD_WEIGHT && startsBold(next)
            && !Double.isNaN(pitch) && pitch <= PARAGRAPH_GAP_RATIO * line.getFontSize()
            && Math.abs(next.getLeftX() - line.getLeftX()) <= 1 && line.isHiddenText() == next.isHiddenText();
    }

    /** Whether several definitions of the page run on in lower case; one of them may start with a capital. */
    private static boolean isGlossary(List<TextBlock> blocks) {
        int labels = 0;
        for (int i = 1; i < blocks.size(); i++) {
            labels += isRunInLabel(blocks.get(i - 1).getLastLine(), blocks.get(i).getFirstLine(), false) ? 1 : 0;
        }
        return labels >= MIN_GLOSSARY_LABELS;
    }

    private static final int MIN_GLOSSARY_LABELS = 3;

    private static boolean isRunInLabel(TextLine line, TextLine next, boolean glossary) {
        String text = line.getValue().trim();
        String nextText = next.getValue().trim();
        double pitch = linePitch(line, next);
        return text.endsWith(":") && !nextText.isEmpty() && (Character.isLowerCase(nextText.codePointAt(0))
            || glossary && next.getLeftX() - line.getLeftX() >= line.getFontSize())
            && averageWeight(line) >= averageWeight(next) + MIN_HEADING_WEIGHT_STEP
            && !Double.isNaN(pitch) && pitch <= PARAGRAPH_GAP_RATIO * line.getFontSize()
            && next.getLeftX() >= line.getLeftX() - 1
            && next.getLeftX() - line.getLeftX() <= 3 * line.getFontSize()
            && line.isHiddenText() == next.isHiddenText();
    }

    private static List<IObject> getContentsWithDetectedParagraphs(List<IObject> contents, List<TextBlock> blocks) {
        List<IObject> newContents = new ArrayList<>();
        Iterator<TextBlock> iterator = blocks.iterator();
        TextBlock currentBlock = iterator.hasNext() ? iterator.next() : null;
        Integer currentIndex = currentBlock != null ? currentBlock.getFirstLine().getIndex() : null;
        for (int index = 0; index < contents.size(); index++) {
            IObject content = contents.get(index);
            if (!(content instanceof TextLine)) {
                newContents.add(content);
            } else if (Objects.equals(currentIndex, index)) {
                newContents.add(createParagraphFromTextBlock(currentBlock));
                currentBlock = iterator.hasNext() ? iterator.next() : null;
                currentIndex = currentBlock != null ? currentBlock.getFirstLine().getIndex() : null;
            }
        }
        return newContents;
    }

    private static List<TextBlock> detectParagraphsWithJustifyAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                TextAlignment textAlignment = ChunksMergeUtils.getAlignment(previousBlock.getLastLine(), nextBlock.getFirstLine());
                double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
                if (textAlignment == TextAlignment.JUSTIFY && probability > DIFFERENT_LINES_PROBABILITY &&
                    areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.JUSTIFY);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static List<TextBlock> detectParagraphsWithCenterAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (areLinesOfParagraphsWithCenterAlignments(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.CENTER);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static boolean areLinesOfParagraphsWithCenterAlignments(TextBlock previousBlock, TextBlock nextBlock) {
        TextAlignment textAlignment = ChunksMergeUtils.getAlignment(previousBlock.getLastLine(), nextBlock.getFirstLine());
        if (textAlignment != TextAlignment.CENTER) {
            return false;
        }
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, true, false);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        return true;
    }

    private static List<TextBlock> detectFirstAndLastLinesOfParagraphsWithJustifyAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                TextAlignment textAlignment = ChunksMergeUtils.getAlignment(previousBlock.getLastLine(), nextBlock.getFirstLine());
                double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
                if (isFirstLineOfBlock(previousBlock, nextBlock, textAlignment, probability)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.JUSTIFY);
                    previousBlock.setHasStartLine(true);
                    previousBlock.setHasEndLine(nextBlock.isHasEndLine());
                } else if (isLastLineOfBlock(previousBlock, nextBlock, textAlignment, probability)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setHasEndLine(true);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static List<TextBlock> detectParagraphsWithLeftAlignments(List<TextBlock> textBlocks, boolean checkStyle) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (areLinesOfParagraphsWithLeftAlignments(previousBlock, nextBlock, checkStyle)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.LEFT);
                    previousBlock.setHasEndLine(false);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static boolean areLinesOfParagraphsWithRightAlignments(TextBlock previousBlock, TextBlock nextBlock) {
        TextAlignment textAlignment = ChunksMergeUtils.getAlignment(previousBlock.getLastLine(), nextBlock.getFirstLine());
        if (textAlignment != TextAlignment.RIGHT) {
            return false;
        }
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (previousBlock.getLinesNumber() != 1 && previousBlock.getTextAlignment() != TextAlignment.RIGHT) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (nextBlock.getLinesNumber() != 1 && nextBlock.getTextAlignment() != TextAlignment.RIGHT) {
            return false;
        }
        return true;
    }

    private static boolean areLinesOfParagraphsWithLeftAlignments(TextBlock previousBlock, TextBlock nextBlock, boolean checkStyle) {
        TextAlignment textAlignment = ChunksMergeUtils.getAlignment(previousBlock.getLastLine(), nextBlock.getFirstLine());
        if (textAlignment != TextAlignment.LEFT) {
            return false;
        }
        boolean haveSameStyle = TextChunkUtils.areTextChunksHaveSameStyle(previousBlock.getLastLine().getFirstTextChunk(),
            nextBlock.getFirstLine().getFirstTextChunk());
        if (checkStyle && !haveSameStyle) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (BulletedParagraphUtils.isLabeledLine(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (isStyledApart(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        boolean areShouldBeCloseLines = false;
        if (previousBlock.getLinesNumber() != 1) {
            if (previousBlock.getTextAlignment() == TextAlignment.JUSTIFY) {
                if (!haveSameStyle) {
                    return false;
                }
                areShouldBeCloseLines = true;
            } else if (previousBlock.getTextAlignment() != TextAlignment.LEFT) {
                return false;
            }
        }
        if (nextBlock.getLinesNumber() != 1) {
            if (nextBlock.getTextAlignment() == TextAlignment.JUSTIFY) {
                if (!haveSameStyle) {
                    return false;
                }
                areShouldBeCloseLines = true;
            } else if (nextBlock.getTextAlignment() != TextAlignment.LEFT) {
                return false;
            }
        }
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, true, areShouldBeCloseLines);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        return true;
    }

    private static List<TextBlock> detectFirstLinesOfParagraphWithLeftAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (isFirstLineOfParagraphWithLeftAlignment(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.LEFT);
                    previousBlock.setHasStartLine(true);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static boolean isFirstLineOfParagraphWithLeftAlignment(TextBlock previousBlock, TextBlock nextBlock) {
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
        if (previousBlock.getLinesNumber() != 1) {
            return false;
        }
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (BulletedParagraphUtils.isLabeledLine(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (nextBlock.isHasStartLine()) {
            return false;
        }
        if (nextBlock.getTextAlignment() != TextAlignment.LEFT) {
            return false;
        }
        if (!CaptionUtils.areOverlapping(previousBlock.getLastLine(), nextBlock.getFirstLine().getBoundingBox())) {
            return false;
        }
        if (isStyledApart(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        return true;
    }

    /**
     * Whether a line is set apart from the line below it as a heading is: bolder over
     * most of its characters, or with its largest glyphs clearly larger. Small capitals
     * share the body's size in their lower-case letters, so size looks at the largest
     * glyphs; weight is averaged by character, so a bold word inside a body line does not
     * count. A next line starting in lower case continues the sentence and is never apart.
     */
    static boolean isStyledApart(TextLine line, TextLine nextLine) {
        String next = nextLine.getValue().trim();
        if (!next.isEmpty() && Character.isLowerCase(next.codePointAt(0))) {
            // the sentence goes on: a bold lead-in wrapping onto the next line
            return false;
        }
        return averageWeight(line) >= averageWeight(nextLine) + MIN_HEADING_WEIGHT_STEP
            || largestSize(line) >= largestSize(nextLine) * MIN_HEADING_SIZE_RATIO;
    }

    private static double averageWeight(TextLine line) {
        double total = 0;
        int characters = 0;
        for (TextChunk chunk : line.getTextChunks()) {
            if (!chunk.isWhiteSpaceChunk()) {
                int length = chunk.getValue().length();
                total += chunk.getFontWeight() * length;
                characters += length;
            }
        }
        return characters == 0 ? 0 : total / characters;
    }

    private static double largestSize(TextLine line) {
        double size = 0;
        for (TextChunk chunk : line.getTextChunks()) {
            if (!chunk.isWhiteSpaceChunk()) {
                size = Math.max(size, chunk.getFontSize());
            }
        }
        return size;
    }

    private static List<TextBlock> detectTwoLinesParagraphs(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (isTwoLinesParagraph(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.LEFT);
                    previousBlock.setHasStartLine(true);
                    previousBlock.setHasEndLine(true);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static boolean isTwoLinesParagraph(TextBlock previousBlock, TextBlock nextBlock) {
        if (previousBlock.getLinesNumber() != 1 || nextBlock.getLinesNumber() != 1) {
            return false;
        }
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (BulletedParagraphUtils.isLabeledLine(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (previousBlock.getLastLine().getLeftX() < nextBlock.getFirstLine().getLeftX() ||
            previousBlock.getLastLine().getRightX() < nextBlock.getFirstLine().getRightX()) {
            return false;
        }
        if (isStyledApart(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        return true;
    }

    private static boolean isFirstLineOfBulletedParagraphWithLeftAlignment(TextBlock previousBlock, TextBlock nextBlock) {
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (previousBlock.getLinesNumber() != 1) {
            return false;
        }
        if (nextBlock.isHasStartLine()) {
            return false;
        }
        if (BulletedParagraphUtils.isLabeledLine(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (!BulletedParagraphUtils.isLabeledLine(previousBlock.getFirstLine())) {
            return false;
        }
        if (previousBlock.getLastLine().getLeftX() > nextBlock.getFirstLine().getLeftX()) {
            return false;
        }
        if (nextBlock.getTextAlignment() != TextAlignment.LEFT && nextBlock.getLinesNumber() != 1) {
            return false;
        }
        if (!CaptionUtils.areOverlapping(previousBlock.getLastLine(), nextBlock.getFirstLine().getBoundingBox())) {
            return false;
        }
        return true;
    }

    private static List<TextBlock> detectParagraphsWithRightAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (areLinesOfParagraphsWithRightAlignments(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.RIGHT);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static List<TextBlock> detectBulletedParagraphsWithLeftAlignments(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (isFirstLineOfBulletedParagraphWithLeftAlignment(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                    previousBlock.setTextAlignment(TextAlignment.LEFT);
                    previousBlock.setHasStartLine(true);
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static List<TextBlock> processOtherLines(List<TextBlock> textBlocks) {
        List<TextBlock> newBlocks = new ArrayList<>();
        if (!textBlocks.isEmpty()) {
            newBlocks.add(textBlocks.get(0));
        }
        if (textBlocks.size() > 1) {
            for (int i = 1; i < textBlocks.size(); i++) {
                TextBlock previousBlock = newBlocks.get(newBlocks.size() - 1);
                TextBlock nextBlock = textBlocks.get(i);
                if (isOneParagraph(previousBlock, nextBlock)) {
                    previousBlock.add(nextBlock.getLines());
                } else {
                    newBlocks.add(nextBlock);
                }
            }
        }
        return newBlocks;
    }

    private static boolean isOneParagraph(TextBlock previousBlock, TextBlock nextBlock) {
        if (!areCloseStyle(previousBlock, nextBlock)) {
            return false;
        }
        double probability = getDifferentLinesProbability(previousBlock, nextBlock, false, false);
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (BulletedParagraphUtils.isLabeledLine(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (!CaptionUtils.areOverlapping(previousBlock.getLastLine(), nextBlock.getFirstLine().getBoundingBox())) {
            return false;
        }
        if (previousBlock.getLinesNumber() != 1 && previousBlock.getTextAlignment() != null) {
            return false;
        }
        if (nextBlock.getLinesNumber() != 1 && nextBlock.getTextAlignment() != null) {
            return false;
        }
        return true;
    }

    private static boolean isFirstLineOfBlock(TextBlock previousBlock, TextBlock nextBlock, TextAlignment textAlignment,
                                              double probability) {
        if (previousBlock.getLinesNumber() != 1) {
            return false;
        }
        if (textAlignment != TextAlignment.RIGHT) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (nextBlock.getTextAlignment() != TextAlignment.JUSTIFY) {
            return false;
        }
        if (nextBlock.isHasStartLine()) {
            return false;
        }
        if (isStyledApart(previousBlock.getLastLine(), nextBlock.getFirstLine())) {
            return false;
        }
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        return true;
    }

    private static boolean isLastLineOfBlock(TextBlock previousBlock, TextBlock nextBlock, TextAlignment textAlignment,
                                             double probability) {
        if (nextBlock.getLinesNumber() != 1) {
            return false;
        }
        if (textAlignment != TextAlignment.LEFT) {
            return false;
        }
        if (!areTextBlocksHaveSameTextSize(previousBlock, nextBlock)) {
            return false;
        }
        if (previousBlock.getTextAlignment() != TextAlignment.JUSTIFY) {
            return false;
        }
        if (previousBlock.isHasEndLine()) {
            return false;
        }
        if (probability < DIFFERENT_LINES_PROBABILITY) {
            return false;
        }
        return true;
    }

    public static SemanticParagraph createParagraphFromTextBlock(TextBlock textBlock) {
        SemanticParagraph textParagraph = new SemanticParagraph();
        textParagraph.getColumns().add(new TextColumn());
        textParagraph.getLastColumn().getBlocks().add(textBlock);
        textParagraph.setBoundingBox(textBlock.getBoundingBox());
        textParagraph.setCorrectSemanticScore(1.0);
        textParagraph.setHiddenText(textBlock.isHiddenText());
        return textParagraph;
    }

    private static double getDifferentLinesProbability(TextBlock previousBlock, TextBlock nextBlock,
                                                       boolean areSupportNotSingleLines, boolean areShouldBeCloseLines) {
        if (previousBlock.isHiddenText() != nextBlock.isHiddenText()) {
            return 0;
        }
        if (previousBlock.getLinesNumber() == 1 && nextBlock.getLinesNumber() == 1) {
            return ChunksMergeUtils.mergeLeadingProbability(previousBlock.getLastLine(), nextBlock.getFirstLine());
        }
        if (previousBlock.getLinesNumber() == 1) {
            return ChunksMergeUtils.mergeLeadingProbability(previousBlock.getLastLine(), nextBlock, areShouldBeCloseLines);
        }
        if (nextBlock.getLinesNumber() == 1) {
            return ChunksMergeUtils.mergeLeadingProbability(previousBlock, nextBlock.getFirstLine(), areShouldBeCloseLines);
        }
        if (areSupportNotSingleLines) {
            return ChunksMergeUtils.mergeLeadingProbability(previousBlock, nextBlock);
        }
        return 0;
    }

    private static boolean areCloseStyle(TextBlock previousBlock, TextBlock nextBlock) {
        return NodeUtils.areCloseNumbers(previousBlock.getFontSize(), nextBlock.getFontSize(), 1e-1) &&
            NodeUtils.areCloseNumbers(previousBlock.getFirstLine().getFirstTextChunk().getFontWeight(),
                nextBlock.getFirstLine().getFirstTextChunk().getFontWeight(), 1e-1);
    }

    private static boolean areTextBlocksHaveSameTextSize(TextBlock firstBlock, TextBlock secondBlock) {
        for (Double textSize1 : firstBlock.getTextSizes()) {
            for (Double textSize2 : secondBlock.getTextSizes()) {
                if (NodeUtils.areCloseNumbers(textSize1, textSize2)) {
                    return true;
                }
            }
        }
        return false;
    }
}
