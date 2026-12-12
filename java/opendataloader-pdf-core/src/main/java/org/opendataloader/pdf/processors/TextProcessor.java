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
import org.verapdf.gf.model.factory.chunks.ChunkParser;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ChunksMergeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public class TextProcessor {

    private static final double MIN_TEXT_INTERSECTION_PERCENT = 0.5;
    private static final double MAX_TOP_DECORATION_IMAGE_EPSILON = 0.3;
    private static final double MAX_BOTTOM_DECORATION_IMAGE_EPSILON = 0.1;
    private static final double MAX_LEFT_DECORATION_IMAGE_EPSILON = 0.1;
    private static final double MAX_RIGHT_DECORATION_IMAGE_EPSILON = 1.5;
    private static final double NEIGHBORS_TEXT_CHUNKS_EPSILON = 0.1;
    private static final double TEXT_MIN_HEIGHT = 1;

    /**
     * The double-f ligatures observed to reach {@link #replaceUndefinedCharacters} as an
     * unmapped glyph in practice: a subsetted font (seen from a "Microsoft: Print To PDF"
     * file) whose {@code /ToUnicode} CMap maps the single-letter-adjacent ligatures "fi"
     * (U+FB01) and "fl" (U+FB02) correctly but never defines an entry at all - not a wrong
     * one, an absent one - for the glyph code used to render "ff", "ffi", or "ffl". Each is
     * one glyph, so one unmapped code becomes exactly one {@link
     * ChunkParser#REPLACEMENT_CHARACTER_STRING} placeholder standing in for two or three
     * letters at once ("su" + [glyph] + "cient" -> "sufficient", the "ffi" ligature).
     * Checked in this order only as a last tie-break; see {@code
     * LigatureSlot}, which picks by dictionary match and glyph-width evidence, so
     * this list is really just the closed, evidence-based set of candidates - narrow on
     * purpose, the same as {@link GeneratorUtils}' own dictionary-resolved hyphen join: add
     * a ligature here only once it is actually found dropped this way, not preemptively.
     */
    private static final String[] DROPPED_LIGATURE_CANDIDATES = {"ff", "ffi", "ffl"};

    public static void replaceUndefinedCharacters(List<IObject> contents, String replacementCharacterString) {
        List<TextChunk> chunks = new ArrayList<>();
        for (IObject object : contents) {
            if (object instanceof TextChunk
                    && ((TextChunk) object).getValue().contains(ChunkParser.REPLACEMENT_CHARACTER_STRING)) {
                chunks.add((TextChunk) object);
            }
        }
        replaceUndefinedCharactersInChunks(chunks, replacementCharacterString);
    }

    /**
     * Document-wide variant of {@link #replaceUndefinedCharacters(List, String)}: the
     * glyph-width evidence that recovers a dropped ligature is pooled across every page, so
     * a name that occurs once ("Lako" + [glyph]) is resolved from the dozens of ordinary
     * words ("di" + [glyph] + "erent") the same unmapped glyph spells elsewhere in the book.
     */
    public static void replaceUndefinedCharactersInDocument(List<List<IObject>> contents,
                                                             String replacementCharacterString) {
        List<TextChunk> chunks = new ArrayList<>();
        for (List<IObject> pageContents : contents) {
            if (pageContents == null) {
                continue;
            }
            for (IObject object : pageContents) {
                if (object instanceof TextChunk
                        && ((TextChunk) object).getValue().contains(ChunkParser.REPLACEMENT_CHARACTER_STRING)) {
                    chunks.add((TextChunk) object);
                }
            }
        }
        replaceUndefinedCharactersInChunks(chunks, replacementCharacterString);
    }

    private static void replaceUndefinedCharactersInChunks(List<TextChunk> chunks, String replacementCharacterString) {
        List<LigatureSlot> slots = new ArrayList<>();
        for (TextChunk chunk : chunks) {
            String value = chunk.getValue();
            int index = value.indexOf(ChunkParser.REPLACEMENT_CHARACTER_STRING);
            while (index >= 0) {
                slots.add(new LigatureSlot(chunk, index));
                index = value.indexOf(ChunkParser.REPLACEMENT_CHARACTER_STRING, index + 1);
            }
        }
        Map<String, Map<String, Integer>> evidence = new HashMap<>();
        for (LigatureSlot slot : slots) {
            if (slot.glyphKey != null && slot.wordCandidates.size() == 1) {
                evidence.computeIfAbsent(slot.glyphKey, key -> new HashMap<>())
                        .merge(slot.wordCandidates.get(0), 1, Integer::sum);
            }
        }
        Map<TextChunk, Map<Integer, String>> replacements = new IdentityHashMap<>();
        for (LigatureSlot slot : slots) {
            String resolved = slot.resolve(slot.glyphKey == null ? null : evidence.get(slot.glyphKey),
                    claimedByOtherGlyphs(evidence, slot.glyphKey));
            if (resolved != null) {
                replacements.computeIfAbsent(slot.chunk, key -> new HashMap<>()).put(slot.index, resolved);
            }
        }
        for (TextChunk chunk : chunks) {
            String value = chunk.getValue();
            Map<Integer, String> chunkReplacements = replacements.getOrDefault(chunk, Map.of());
            StringBuilder result = new StringBuilder(value.length() + 4);
            for (int i = 0; i < value.length(); i++) {
                String replacement = chunkReplacements.get(i);
                if (replacement != null) {
                    result.append(replacement);
                } else if (value.charAt(i) == ChunkParser.REPLACEMENT_CHARACTER_STRING.charAt(0)
                        && !ChunkParser.REPLACEMENT_CHARACTER_STRING.equals(replacementCharacterString)) {
                    result.append(replacementCharacterString);
                } else {
                    result.append(value.charAt(i));
                }
            }
            chunk.setValue(result.toString());
        }
    }

    /**
     * The ligatures that some other glyph of the same font is known to be: each unmapped
     * glyph stands for one ligature, so a candidate already explained by a glyph of a
     * different width cannot be this one.
     */
    private static Set<String> claimedByOtherGlyphs(Map<String, Map<String, Integer>> evidence, String glyphKey) {
        if (glyphKey == null) {
            return Set.of();
        }
        String fontPrefix = glyphKey.substring(0, glyphKey.lastIndexOf('|') + 1);
        Set<String> claimed = new HashSet<>();
        for (Map.Entry<String, Map<String, Integer>> entry : evidence.entrySet()) {
            if (!entry.getKey().equals(glyphKey) && entry.getKey().startsWith(fontPrefix)) {
                claimed.addAll(entry.getValue().keySet());
            }
        }
        return claimed;
    }

    /**
     * Minimum share of the evidence one candidate must hold before it is used for a
     * placeholder that no dictionary word supports on its own (a proper name such as
     * "Ansoff", or a word cut by a line-end hyphen such as "insu[glyph]-").
     */
    private static final double MIN_LIGATURE_EVIDENCE_SHARE = 0.75;

    /**
     * One {@link ChunkParser#REPLACEMENT_CHARACTER_STRING} placeholder: the letters around
     * it, which candidates spell a dictionary word there, and a key naming the unmapped
     * glyph itself - its font and its advance width relative to the font size. The same
     * unmapped glyph always has the same width in the same font, and the three double-f
     * ligatures usually differ in width ("ff" is visibly narrower than "ffi"/"ffl"), so the
     * key lets placeholders the dictionary resolves unambiguously ("di" + [glyph] +
     * "erent") vouch for the ones it cannot ("Lako" + [glyph], "ba" + [glyph] + "ing",
     * which spells both "baffing" and "baffling").
     */
    private static final class LigatureSlot {
        private final TextChunk chunk;
        private final int index;
        private final String left;
        private final String right;
        private final String glyphKey;
        private final List<String> wordCandidates = new ArrayList<>(3);

        private LigatureSlot(TextChunk chunk, int index) {
            this.chunk = chunk;
            this.index = index;
            String value = chunk.getValue();
            this.left = trailingLetters(value, index);
            this.right = leadingLetters(value, index + 1);
            this.glyphKey = glyphKey(chunk, index);
            if (!left.isEmpty()) {
                for (String candidate : DROPPED_LIGATURE_CANDIDATES) {
                    if (GeneratorUtils.isEnglishWord(left + candidate + right)) {
                        wordCandidates.add(candidate);
                    }
                }
            }
        }

        /** The ligature to put back, or null to leave the placeholder to the caller. */
        private String resolve(Map<String, Integer> glyphEvidence, Set<String> claimedByOtherGlyphs) {
            if (left.isEmpty()) {
                return null;
            }
            if (!wordCandidates.isEmpty()) {
                if (glyphEvidence != null) {
                    String best = null;
                    for (String candidate : wordCandidates) {
                        Integer count = glyphEvidence.get(candidate);
                        if (count != null && (best == null || count > glyphEvidence.get(best))) {
                            best = candidate;
                        }
                    }
                    if (best != null) {
                        return best;
                    }
                }
                if (wordCandidates.size() > 1) {
                    List<String> unclaimed = new ArrayList<>(wordCandidates);
                    unclaimed.removeAll(claimedByOtherGlyphs);
                    if (unclaimed.size() == 1) {
                        return unclaimed.get(0);
                    }
                }
                return wordCandidates.get(0);
            }
            if (glyphEvidence == null || glyphEvidence.isEmpty()) {
                return null;
            }
            int total = 0;
            String best = null;
            for (Map.Entry<String, Integer> entry : glyphEvidence.entrySet()) {
                total += entry.getValue();
                if (best == null || entry.getValue() > glyphEvidence.get(best)) {
                    best = entry.getKey();
                }
            }
            return glyphEvidence.get(best) >= MIN_LIGATURE_EVIDENCE_SHARE * total ? best : null;
        }

        private static String glyphKey(TextChunk chunk, int index) {
            List<Double> symbolEnds = chunk.getSymbolEnds();
            double fontSize = chunk.getFontSize();
            if (symbolEnds == null || symbolEnds.size() <= index + 1 || fontSize <= 0
                    || chunk.getFontName() == null) {
                return null;
            }
            Double width = chunk.getSymbolWidth(index);
            if (width == null || width <= 0) {
                return null;
            }
            return chunk.getFontName() + "|" + Math.round(width / fontSize * 20);
        }
    }

    /** The run of letters in {@code text} immediately before index {@code beforeIndex}. */
    private static String trailingLetters(String text, int beforeIndex) {
        int start = beforeIndex;
        while (start > 0 && Character.isLetter(text.charAt(start - 1))) {
            start--;
        }
        return text.substring(start, beforeIndex);
    }

    /** The run of letters in {@code text} starting at index {@code fromIndex}. */
    private static String leadingLetters(String text, int fromIndex) {
        int end = fromIndex;
        while (end < text.length() && Character.isLetter(text.charAt(end))) {
            end++;
        }
        return text.substring(fromIndex, end);
    }

    public static double measureReplacementCharRatio(List<IObject> contents) {
        char replacementChar = ChunkParser.REPLACEMENT_CHARACTER_STRING.charAt(0);
        int totalChars = 0;
        int replacementChars = 0;
        for (IObject object : contents) {
            if (object instanceof TextChunk) {
                String value = ((TextChunk) object).getValue();
                totalChars += value.length();
                for (int i = 0; i < value.length(); i++) {
                    if (value.charAt(i) == replacementChar) {
                        replacementChars++;
                    }
                }
            }
        }
        if (totalChars == 0) {
            return 0.0;
        }
        return (double) replacementChars / totalChars;
    }

    public static void filterTinyText(List<IObject> contents) {
        for (int i = 0; i < contents.size(); i++) {
            IObject object = contents.get(i);
            if (object instanceof TextChunk) {
                TextChunk textChunk = ((TextChunk) object);
                if (textChunk.getBoundingBox().getHeight() <= TEXT_MIN_HEIGHT) {
                    contents.set(i, null);
                }
            }
        }
    }

    public static void trimTextChunksWhiteSpaces(List<IObject> contents) {
        for (int i = 0; i < contents.size(); i++) {
            IObject object = contents.get(i);
            if (object instanceof TextChunk) {
                contents.set(i, ChunksMergeUtils.getTrimTextChunk((TextChunk) object));
            }
        }
    }

    public static void mergeCloseTextChunks(List<IObject> contents) {
        for (int i = 0; i < contents.size() - 1; i++) {
            IObject object = contents.get(i);
            IObject nextObject = contents.get(i + 1);
            if (object instanceof TextChunk && nextObject instanceof TextChunk) {
                TextChunk textChunk = (TextChunk) object;
                TextChunk nextTextChunk = (TextChunk) nextObject;
                if (TextChunkUtils.areTextChunksHaveSameStyle(textChunk, nextTextChunk) &&
                    TextChunkUtils.areTextChunksHaveSameBaseLine(textChunk, nextTextChunk) &&
                    areNeighborsTextChunks(textChunk, nextTextChunk)) {
                    contents.set(i, null);
                    contents.set(i + 1, TextChunkUtils.unionTextChunks(textChunk, nextTextChunk));
                }
            }
        }
    }

    public static void removeSameTextChunks(List<IObject> contents) {
        DocumentProcessor.setIndexesForContentsList(contents);
        List<IObject> sortedTextChunks = contents.stream().filter(c -> c instanceof TextChunk).sorted(
                Comparator.comparing(x -> ((TextChunk) x).getValue())).collect(Collectors.toList());
        TextChunk lastTextChunk = null;
        for (IObject object : sortedTextChunks) {
            if (object instanceof TextChunk) {
                TextChunk currentTextChunk = (TextChunk) object;
                if (lastTextChunk != null && areSameTextChunks(lastTextChunk, currentTextChunk)) {
                    contents.set(lastTextChunk.getIndex(), null);
                }
                lastTextChunk = currentTextChunk;
            }
        }
    }

    public static boolean areSameTextChunks(TextChunk firstTextChunk, TextChunk secondTextChunk) {
        return Objects.equals(firstTextChunk.getValue(), secondTextChunk.getValue()) &&
                NodeUtils.areCloseNumbers(firstTextChunk.getWidth(), secondTextChunk.getWidth()) &&
                NodeUtils.areCloseNumbers(firstTextChunk.getHeight(), secondTextChunk.getHeight()) &&
                firstTextChunk.getBoundingBox().getIntersectionPercent(secondTextChunk.getBoundingBox()) > MIN_TEXT_INTERSECTION_PERCENT;
    }

    public static void removeTextDecorationImages(List<IObject> contents) {
        TextChunk lastTextChunk = null;
        for (int index = 0; index < contents.size(); index++) {
            IObject object = contents.get(index);
            if (object instanceof TextChunk) {
                lastTextChunk = (TextChunk) object;
            } else if (object instanceof ImageChunk && lastTextChunk != null &&
                    isTextChunkDecorationImage((ImageChunk) object, lastTextChunk)) {
                contents.set(index, null);
            }
        }
    }

    public static boolean isTextChunkDecorationImage(ImageChunk imageChunk, TextChunk textChunk) {
        return NodeUtils.areCloseNumbers(imageChunk.getTopY(), textChunk.getTopY(), MAX_TOP_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) &&
                NodeUtils.areCloseNumbers(imageChunk.getBottomY(), textChunk.getBottomY(), MAX_BOTTOM_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) &&
                (NodeUtils.areCloseNumbers(imageChunk.getLeftX(), textChunk.getLeftX(), MAX_LEFT_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) || imageChunk.getLeftX() > textChunk.getLeftX()) &&
                (NodeUtils.areCloseNumbers(imageChunk.getRightX(), textChunk.getRightX(), MAX_RIGHT_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) || imageChunk.getRightX() < textChunk.getRightX());
    }

    private static boolean areNeighborsTextChunks(TextChunk firstTextChunk, TextChunk secondTextChunk) {
        return NodeUtils.areCloseNumbers(firstTextChunk.getTextEnd(), secondTextChunk.getTextStart(),
            NEIGHBORS_TEXT_CHUNKS_EPSILON * firstTextChunk.getBoundingBox().getHeight());
    }
}
