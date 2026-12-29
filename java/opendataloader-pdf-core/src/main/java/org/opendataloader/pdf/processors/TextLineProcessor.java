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
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ChunksMergeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ListUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.Objects;
import java.util.Set;

public class TextLineProcessor {

    private static final double ONE_LINE_PROBABILITY = 0.75;
    private static final Comparator<TextChunk> TEXT_CHUNK_COMPARATOR =
        Comparator.comparingDouble(o -> o.getBoundingBox().getLeftX());

    public static List<IObject> processTextLines(List<IObject> contents) {
        List<IObject> newContents = new ArrayList<>();
        // Track which TextChunk immediately follows a whitespace chunk in stream order,
        // using reference identity so lookups are immune to TextChunk.equals() semantics.
        // Stream order may differ from visual (leftX) order in rare PDFs, but whitespace
        // chunks originate from the same PDF text operator as their adjacent text chunks,
        // so stream-order adjacency is reliable for this signal.
        Set<TextChunk> chunksAfterWhitespace = Collections.newSetFromMap(new IdentityHashMap<>());
        TextLine previousLine = new TextLine(new TextChunk(""));
        boolean isSeparateLine = false;
        boolean pendingWhitespace = false;
        for (IObject content : contents) {
            if (content instanceof TextChunk) {
                TextChunk textChunk = (TextChunk) content;
                if (textChunk.isWhiteSpaceChunk() || textChunk.isEmpty()) {
                    if (textChunk.isWhiteSpaceChunk()) {
                        pendingWhitespace = true;
                    }
                    continue;
                }
                if (pendingWhitespace) {
                    chunksAfterWhitespace.add(textChunk);
                    pendingWhitespace = false;
                }
                TextLine currentLine = new TextLine(textChunk);
                double oneLineProbability = ChunksMergeUtils.countOneLineProbability(new SemanticTextNode(), previousLine, currentLine);
                isSeparateLine |= (oneLineProbability < ONE_LINE_PROBABILITY) || previousLine.isHiddenText() != currentLine.isHiddenText();
                if (isSeparateLine) {
                    previousLine.setBoundingBox(new BoundingBox(previousLine.getBoundingBox()));
                    previousLine = currentLine;
                    newContents.add(previousLine);
                } else {
                    previousLine.add(currentLine);
                }
                isSeparateLine = false;
            } else {
                if (content instanceof TableBorder) {
                    isSeparateLine = true;
                }
                newContents.add(content);
                pendingWhitespace = false;
            }
        }
        for (int i = 0; i < newContents.size(); i++) {
            IObject content = newContents.get(i);
            if (content instanceof TextLine) {
                TextLine textLine = (TextLine) content;
                TextChunk first = textLine.getFirstTextChunk();
                if (first.isBottomUpVerticalText()) {
                    textLine.getTextChunks().sort(Comparator.comparingDouble(TextChunk::getBottomY));
                } else if (first.isUpBottomVerticalText()) {
                    textLine.getTextChunks().sort(Comparator.comparingDouble(TextChunk::getTopY).reversed());
                } else {
                    textLine.getTextChunks().sort(TEXT_CHUNK_COMPARATOR);
                }
                double threshold = textLine.getFontSize() * StaticContainers.getTextLineSpaceRatio();
                newContents.set(i, getTextLineWithSpaces(textLine, threshold, chunksAfterWhitespace));
            }
        }
        linkTextLinesWithConnectedLineArtBullet(newContents);
        return newContents;
    }

    /** What is left of a line whose upper part was cut off: "y g g g y g y", "q (y ) y". */
    private static final Pattern DESCENDERS = Pattern.compile("[gjpqyQ,;()\\[\\]\\s]+");
    private static final int MIN_DESCENDERS = 3;

    /**
     * Removes the lower edge of the last line of the previous page, which some page
     * splitters print again at the top of the next one. Only the letters that reach
     * below the base line are left of it, each on its own.
     */
    static void removeClippedDescenders(List<IObject> contents) {
        TextLine top = null;
        for (IObject item : contents) {
            if (item instanceof TextLine && !((TextLine) item).isSpaceLine()
                && (top == null || item.getTopY() > top.getTopY())) {
                top = (TextLine) item;
            }
        }
        String value = top == null ? "" : top.getValue().trim();
        if (DESCENDERS.matcher(value).matches() && value.contains(" ")
            && value.chars().filter(Character::isLetter).count() >= MIN_DESCENDERS) {
            contents.remove(top);
        }
    }

    // Some symbol subsets map their square bullet to a lower-case j.
    // Require a separate, smaller, wide glyph and another aligned example.
    static void restoreSymbolBullets(List<IObject> contents) {
        List<TextChunk> candidates = new ArrayList<>();
        for (IObject item : contents) {
            if (!(item instanceof TextLine)) {
                continue;
            }
            TextLine line = (TextLine) item;
            List<TextChunk> chunks = line.getTextChunks();
            if (chunks.size() < 3 || !"j".equals(chunks.get(0).getValue()) || !chunks.get(1).isWhiteSpaceChunk()) {
                continue;
            }
            TextChunk marker = chunks.get(0);
            TextChunk body = chunks.get(2);
            if (marker.getFontSize() < body.getFontSize() * 0.85 && marker.getWidth() > marker.getFontSize() * 0.6
                    && !Objects.equals(marker.getFontName(), body.getFontName())) {
                candidates.add(marker);
            }
        }
        candidates.sort(Comparator.comparing(TextChunk::getFontName, Comparator.nullsLast(String::compareTo))
                .thenComparingDouble(TextChunk::getLeftX));
        for (int i = 1; i < candidates.size(); i++) {
            TextChunk first = candidates.get(i - 1);
            TextChunk second = candidates.get(i);
            if (Math.abs(first.getLeftX() - second.getLeftX()) < 1
                    && Objects.equals(first.getFontName(), second.getFontName())) {
                first.setValue("•");
                second.setValue("•");
            }
        }
    }

    /** Share of a line's gaps that must match the tracking gap to call it letter-spaced. */
    private static final double MIN_TRACKED_GAP_SHARE = 0.8;
    private static final double TRACKED_GAP_TOLERANCE = 0.1;
    private static final int MIN_TRACKED_GAPS = 4;
    /** Fewest single letters in a row read as one word set letter by letter. */
    private static final int MIN_LETTER_RUN = 3;
    private static final int MIN_TRACKED_LETTER_RUN = 2;
    private static final int MIN_SINGLE_LETTERS_IN_LINE = 6;
    private static final double MIN_SINGLE_LETTER_SHARE = 0.6;
    /** Small capitals are set at this share of the full capital's size. */
    private static final double MIN_SMALL_CAPS_RATIO = 0.6;
    private static final double MAX_SMALL_CAPS_RATIO = 0.9;
    private static final double SMALL_CAPS_BASELINE_TOLERANCE = 0.1;

    /**
     * The gap threshold for a letter-spaced line, such as a poster heading set as
     * "H O W  C A N" with every letter its own chunk. When the line's word breaks are
     * already marked by real space characters and the other gaps are all one size,
     * that size is the tracking between letters, not a word break: the threshold is
     * raised above it. Otherwise the given threshold is kept.
     */
    static double letterSpacingThreshold(List<TextChunk> textChunks, double threshold,
                                         Set<TextChunk> chunksAfterWhitespace) {
        List<Double> gaps = new ArrayList<>();
        boolean hasMarkedWordBreak = false;
        for (int i = 1; i < textChunks.size(); i++) {
            TextChunk chunk = textChunks.get(i);
            if (chunksAfterWhitespace.contains(chunk)) {
                hasMarkedWordBreak = true;
            } else {
                gaps.add(chunk.getTextStart() - textChunks.get(i - 1).getTextEnd());
            }
        }
        if (!hasMarkedWordBreak || gaps.size() < MIN_TRACKED_GAPS) {
            return threshold;
        }
        List<Double> sorted = new ArrayList<>(gaps);
        Collections.sort(sorted);
        double tracking = sorted.get(sorted.size() / 2);
        if (tracking <= threshold) {
            return threshold;
        }
        double tolerance = Math.max(TRACKED_GAP_TOLERANCE * tracking, 0.3);
        long matching = gaps.stream().filter(gap -> Math.abs(gap - tracking) <= tolerance).count();
        if (matching < MIN_TRACKED_GAP_SHARE * gaps.size()) {
            return threshold;
        }
        return tracking + tolerance;
    }

    /**
     * Joins runs of single-letter chunks with no word break between them ("Y" "O" "U")
     * into one chunk. Output reads every chunk boundary as a word break, which is right
     * for word chunks but turns a word set letter by letter into "Y O U". A run must be
     * at least {@code minRun} letters long and of one style, so a lone digit after a
     * word ("Line" "9") or a styled letter keeps its boundary.
     */
    static List<TextChunk> joinLetterRuns(List<TextChunk> chunks, int minRun) {
        List<TextChunk> result = new ArrayList<>();
        int index = 0;
        while (index < chunks.size()) {
            int end = index + 1;
            if (isSingleLetter(chunks.get(index))) {
                while (end < chunks.size() && isSingleLetter(chunks.get(end))
                    && TextChunkUtils.areTextChunksHaveSameStyle(chunks.get(end - 1), chunks.get(end))
                    && TextChunkUtils.areTextChunksHaveSameBaseLine(chunks.get(end - 1), chunks.get(end))) {
                    end++;
                }
            }
            if (end - index >= minRun) {
                TextChunk joined = chunks.get(index);
                for (int k = index + 1; k < end; k++) {
                    joined = TextChunkUtils.unionTextChunks(joined, chunks.get(k));
                }
                result.add(joined);
            } else {
                result.addAll(chunks.subList(index, end));
            }
            index = end;
        }
        return result;
    }

    /**
     * Joins the capital of a word set in small capitals to the rest of the word
     * ("R" + "ECOLLECTION"): the capital is a larger chunk of its own, and output would
     * read the boundary as a word break. The rest must follow with no space between,
     * start with a capital itself, and be set smaller on the same baseline.
     */
    static List<TextChunk> joinSmallCaps(List<TextChunk> chunks) {
        List<TextChunk> result = new ArrayList<>();
        for (int index = 0; index < chunks.size(); index++) {
            TextChunk chunk = chunks.get(index);
            if (index + 1 < chunks.size() && isSmallCapsInitial(chunk, chunks.get(index + 1))) {
                result.add(TextChunkUtils.unionTextChunks(chunk, chunks.get(index + 1)));
                index++;
            } else {
                result.add(chunk);
            }
        }
        return result;
    }

    private static boolean isSmallCapsInitial(TextChunk initial, TextChunk rest) {
        if (!isSingleLetter(initial) || !Character.isUpperCase(initial.getValue().codePointAt(0))
            || rest.isWhiteSpaceChunk() || rest.getValue().isEmpty() || rest.getSymbolEnds() == null
            || !Character.isUpperCase(rest.getValue().codePointAt(0))) {
            return false;
        }
        double ratio = rest.getFontSize() / initial.getFontSize();
        return ratio >= MIN_SMALL_CAPS_RATIO && ratio <= MAX_SMALL_CAPS_RATIO
            && Math.abs(rest.getBaseLine() - initial.getBaseLine()) <= SMALL_CAPS_BASELINE_TOLERANCE * initial.getFontSize();
    }

    /** Whether the line is set letter by letter: most of its chunks are single letters. */
    private static boolean isMostlySingleLetters(List<TextChunk> chunks) {
        int letters = 0;
        int words = 0;
        for (TextChunk chunk : chunks) {
            if (chunk.isWhiteSpaceChunk()) {
                continue;
            }
            words++;
            if (isSingleLetter(chunk)) {
                letters++;
            }
        }
        return letters >= MIN_SINGLE_LETTERS_IN_LINE && letters >= MIN_SINGLE_LETTER_SHARE * words;
    }

    private static boolean isSingleLetter(TextChunk chunk) {
        String value = chunk.getValue();
        return chunk.getSymbolEnds() != null && !value.isEmpty()
            && value.codePointCount(0, value.length()) == 1
            && !Character.isWhitespace(value.codePointAt(0));
    }

    private static TextLine getTextLineWithSpaces(TextLine textLine, double threshold,
                                                   Set<TextChunk> chunksAfterWhitespace) {
        List<TextChunk> textChunks = textLine.getTextChunks();
        double baseThreshold = threshold;
        threshold = letterSpacingThreshold(textChunks, threshold, chunksAfterWhitespace);
        int minLetterRun = threshold > baseThreshold || isMostlySingleLetters(textChunks)
            ? MIN_TRACKED_LETTER_RUN : MIN_LETTER_RUN;
        TextChunk currentTextChunk = textChunks.get(0);
        double previousEnd = currentTextChunk.getTextEnd();
        List<TextChunk> lineChunks = new ArrayList<>();
        lineChunks.add(currentTextChunk);
        for (int i = 1; i < textChunks.size(); i++) {
            currentTextChunk = textChunks.get(i);
            double currentStart = currentTextChunk.getTextStart();
            boolean hasGap = currentStart - previousEnd > threshold;
            boolean hadWhitespace = chunksAfterWhitespace.contains(currentTextChunk);
            if (hasGap || hadWhitespace) {
                TextChunk spaceChunk = new TextChunk(new BoundingBox(currentTextChunk.getBoundingBox()), " ", currentTextChunk.getFontName(),
                    currentTextChunk.getFontSize(), currentTextChunk.getFontWeight(), currentTextChunk.getItalicAngle(), currentTextChunk.getBaseLine(),
                    currentTextChunk.getFontColor(), null, currentTextChunk.getSlantDegree());
                spaceChunk.setTextStart(previousEnd);
                spaceChunk.setTextEnd(currentStart);
                spaceChunk.adjustSymbolEndsToBoundingBox(null);
                lineChunks.add(spaceChunk);
                lineChunks.add(currentTextChunk);
            } else {
                lineChunks.add(currentTextChunk);
            }
            previousEnd = currentTextChunk.getTextEnd();
        }
        TextLine newLine = new TextLine();
        for (TextChunk chunk : joinSmallCaps(joinLetterRuns(lineChunks, minLetterRun))) {
            newLine.add(chunk);
        }
        return newLine;
    }

    private static void linkTextLinesWithConnectedLineArtBullet(List<IObject> contents) {
        LineArtChunk lineArtChunk = null;
        for (IObject content : contents) {
            if (content instanceof LineArtChunk) {
                lineArtChunk = (LineArtChunk) content;
                continue;
            }
            if (content instanceof TableBorder) {
                lineArtChunk = null;
            }
            if (content instanceof TextLine && lineArtChunk != null) {
                TextLine textLine = (TextLine) content;
                if (isLineConnectedWithLineArt(textLine, lineArtChunk)) {
                    textLine.setConnectedLineArtLabel(lineArtChunk);
                }
                lineArtChunk = null;
            }
        }
    }

    private static boolean isLineConnectedWithLineArt(TextLine textLine, LineArtChunk lineArt) {
        return lineArt.getRightX() <= textLine.getLeftX() && lineArt.getBoundingBox().getHeight() <
                ListUtils.LIST_LABEL_HEIGHT_EPSILON * textLine.getBoundingBox().getHeight();
    }
}
