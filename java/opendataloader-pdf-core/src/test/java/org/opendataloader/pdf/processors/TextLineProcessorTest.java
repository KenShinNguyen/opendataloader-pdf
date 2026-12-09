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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

public class TextLineProcessorTest {

    @Test
    public void testProcessTextLines() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        contents.add(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "test", 10, 30.0));
        contents.add(new TextChunk(new BoundingBox(0, 20.0, 30.0, 30.0, 40.0),
            "test", 10, 30.0));
        contents.add(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "test", 10, 20.0));
        contents = TextLineProcessor.processTextLines(contents);
        Assertions.assertEquals(2, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof TextLine);
        Assertions.assertEquals("testtest", ((TextLine) contents.get(0)).getValue());
        Assertions.assertTrue(contents.get(1) instanceof TextLine);
        Assertions.assertEquals("test", ((TextLine) contents.get(1)).getValue());
    }

    /**
     * Regression test for issue #150: text chunks on the same line should be sorted by leftX.
     *
     * When PDF streams render text in non-sequential order (e.g., "A:" content appears
     * after "Q:" content in the stream but should appear before it visually),
     * TextLineProcessor should sort chunks by leftX to produce correct reading order.
     */
    @Test
    public void testProcessTextLinesSortsChunksByLeftX() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();

        // Simulate chunks arriving in wrong stream order but on the same line.
        // In the PDF stream, "content" appears first, then "Q:" appears second,
        // but "Q:" is physically to the left of "content".
        TextChunk contentChunk = new TextChunk(new BoundingBox(0, 100.0, 300.0, 200.0, 310.0),
            "content", 10, 300.0);
        TextChunk labelChunk = new TextChunk(new BoundingBox(0, 10.0, 300.0, 40.0, 310.0),
            "Q:", 10, 300.0);

        // Add in wrong order (as they might appear in PDF stream)
        contents.add(contentChunk);
        contents.add(labelChunk);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals(1, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof TextLine);

        TextLine textLine = (TextLine) contents.get(0);
        // After sorting by leftX, "Q:" (at x=10) should come before "content" (at x=100)
        Assertions.assertTrue(textLine.getValue().startsWith("Q:"),
            "Text line should start with 'Q:' (leftmost chunk), but got: " + textLine.getValue());
    }

    /**
     * Regression test for issue #358: when a whitespace chunk exists between two text chunks
     * but the physical gap is smaller than the threshold, a space should still be inserted
     * because the PDF explicitly contains a space character at that position.
     */
    @Test
    public void testProcessTextLinesPreservesSpaceFromWhitespaceChunk() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();

        // "Evolution" at x=46..85.5, font size 9.5 (threshold = 9.5*0.17 = 1.615)
        TextChunk chunk1 = new TextChunk(new BoundingBox(0, 46.0, 300.0, 85.5, 310.0),
            "Evolution", 9.5, 300.0);
        // Whitespace chunk at x=85.5..87.9 — will be dropped by isWhiteSpaceChunk()
        TextChunk spaceChunk = new TextChunk(new BoundingBox(0, 85.5, 300.0, 87.9, 310.0),
            " ", 9.5, 300.0);
        // "Of" at x=86.0..94.4 — gap from chunk1 = 0.5 < threshold 1.615, so no gap-based space
        TextChunk chunk2 = new TextChunk(new BoundingBox(0, 86.0, 300.0, 94.4, 310.0),
            "Of", 9.5, 300.0);

        contents.add(chunk1);
        contents.add(spaceChunk);
        contents.add(chunk2);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals(1, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof TextLine);

        TextLine textLine = (TextLine) contents.get(0);
        // Space must be preserved even though the physical gap is below threshold
        Assertions.assertEquals("Evolution Of", textLine.getValue(),
            "Space from whitespace chunk should be preserved, but got: " + textLine.getValue());
    }

    /**
     * Regression test for issue #150: spaces should be inserted between sorted chunks
     * when there is a physical gap between them.
     */
    @Test
    public void testProcessTextLinesAddsSpacesBetweenDistantChunks() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();

        // Two chunks on the same line with a significant gap between them
        TextChunk chunk1 = new TextChunk(new BoundingBox(0, 10.0, 300.0, 30.0, 310.0),
            "A:", 10, 300.0);
        TextChunk chunk2 = new TextChunk(new BoundingBox(0, 50.0, 300.0, 150.0, 310.0),
            "answer text", 10, 300.0);

        contents.add(chunk1);
        contents.add(chunk2);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals(1, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof TextLine);

        TextLine textLine = (TextLine) contents.get(0);
        // There should be a space between "A:" and "answer text" due to the gap
        Assertions.assertTrue(textLine.getValue().contains("A:") && textLine.getValue().contains("answer text"),
            "Both chunks should be present in the text line: " + textLine.getValue());
        Assertions.assertNotEquals("A:answer text", textLine.getValue(),
            "There should be a space between chunks when there is a physical gap");
    }


    /** The line as output renders it: every chunk boundary without a space becomes one. */
    private static String plainText(IObject line) {
        return org.opendataloader.pdf.utils.GeneratorUtils.getTextFromLines(
            java.util.List.of((TextLine) line), org.opendataloader.pdf.utils.OutputType.TXT);
    }

    private static void addLetters(List<IObject> contents, String letters, double start, double width,
                                   double gap, double fontSize) {
        double x = start;
        for (char letter : letters.toCharArray()) {
            // a space is a real space character, as letter-spaced poster text carries between words
            TextChunk chunk = new TextChunk(new BoundingBox(0, x, 300.0, x + width, 300.0 + fontSize),
                String.valueOf(letter), fontSize, 300.0);
            chunk.adjustSymbolEndsToBoundingBox(null);
            contents.add(chunk);
            x += width + gap;
        }
    }

    /**
     * A poster heading set letter by letter with wide tracking ("H O W  C A N"): the
     * PDF marks word breaks with real spaces, and the even gaps between letters are
     * tracking, not word breaks.
     */
    @Test
    public void testLetterSpacedWordsKeepOnlyRealWordBreaks() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        // 25pt letters 4.7pt apart: above the 0.17em gap threshold (4.25)
        addLetters(contents, "HOW CAN", 50.0, 18.0, 4.7, 25.0);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals(1, contents.size());
        Assertions.assertEquals("HOW CAN", plainText(contents.get(0)));
    }

    /** Letters set as separate chunks with a small gap form one word. */
    @Test
    public void testLetterChunksWithoutGapJoinIntoOneWord() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        addLetters(contents, "YOU", 50.0, 6.0, 1.0, 10.0);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals("YOU", plainText(contents.get(0)));
    }

    /** Without real spaces to mark word breaks, wide gaps still separate words. */
    @Test
    public void testWideGapsStillSeparateWordsWithoutMarkedBreaks() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        contents.add(new TextChunk(new BoundingBox(0, 50.0, 300.0, 80.0, 310.0), "Name", 10, 300.0));
        contents.add(new TextChunk(new BoundingBox(0, 90.0, 300.0, 120.0, 310.0), "Date", 10, 300.0));
        contents.add(new TextChunk(new BoundingBox(0, 130.0, 300.0, 160.0, 310.0), "Place", 10, 300.0));

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals("Name Date Place", plainText(contents.get(0)));
    }

    /** A lone digit after a word keeps its word break even with no gap between them. */
    @Test
    public void testLoneDigitAfterWordIsNotJoined() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        TextChunk word = new TextChunk(new BoundingBox(0, 50.0, 300.0, 70.0, 310.0), "Line", 10, 300.0);
        word.adjustSymbolEndsToBoundingBox(null);
        TextChunk digit = new TextChunk(new BoundingBox(0, 71.0, 300.0, 76.0, 310.0), "9", 10, 300.0);
        digit.adjustSymbolEndsToBoundingBox(null);
        contents.add(word);
        contents.add(digit);

        contents = TextLineProcessor.processTextLines(contents);

        Assertions.assertEquals("Line 9", plainText(contents.get(0)));
    }

    private static TextChunk capsChunk(String text, double left, double right, double fontSize) {
        TextChunk chunk = new TextChunk(new BoundingBox(0, left, 700.0, right, 700.0 + fontSize),
            text, "Font1", fontSize, 400, 0, 702.0, new double[]{0.0}, null, 0);
        chunk.adjustSymbolEndsToBoundingBox(null);
        return chunk;
    }

    @Test
    public void joinsTheCapitalOfASmallCapsWord() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<TextChunk> chunks = new ArrayList<>();
        chunks.add(capsChunk("R", 100, 109, 14));
        chunks.add(capsChunk("ECOLLECTION", 109, 180, 11.2));

        List<TextChunk> joined = TextLineProcessor.joinSmallCaps(chunks);

        Assertions.assertEquals(1, joined.size());
        Assertions.assertEquals("RECOLLECTION", joined.get(0).getValue());
    }

    @Test
    public void keepsALargeInitialBeforeAWordOfTheSameSize() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<TextChunk> chunks = new ArrayList<>();
        chunks.add(capsChunk("A", 100, 109, 14));
        chunks.add(capsChunk("NOTE", 112, 150, 14));

        Assertions.assertEquals(2, TextLineProcessor.joinSmallCaps(chunks).size());
    }
}
