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

import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookLayoutTest {
    private TextChunk run(String text, String font, double size, double width, double x, double y) {
        List<Double> ends = new ArrayList<>();
        for (int i = 0; i <= text.length(); i++) {
            ends.add(x + i * width);
        }
        return new TextChunk(new BoundingBox(0, x, y, x + width * text.length(), y + size),
                text, font, size, 400, 0, y, new double[]{0}, ends, 0);
    }

    @Test
    void recoversOnlyExplicitLatinSmallCapitalNames() {
        assertEquals("A", SmallCapRecovery.smallCap("a.sc"));
        assertEquals("D", SmallCapRecovery.smallCap("D.sc"));
        assertEquals(null, SmallCapRecovery.smallCap(null));
        assertEquals(null, SmallCapRecovery.smallCap("ff.sc"));
        assertEquals(null, SmallCapRecovery.smallCap("a.alt"));
    }

    private TextChunk word(String value) {
        return run(value, "Body", 10, 6, 0, 50);
    }

    @Test
    void usesIndependentDictionaryEvidenceOnlyWithinTheSameFontAndDocument() {
        TextChunk surname = word("Rudo�");
        TextChunk otherFont = run("Rudo�", "Other", 10, 6, 0, 50);
        TextChunk otherWidth = run("Rudo�", "Body", 10, 8.5, 0, 50);
        TextChunk ambiguous = run("ba�ing", "Body", 10, 8.5, 0, 50);
        TextChunk question = word("Really?");
        LigatureEvidence.recover(List.of(List.of(word("di�erent"), word("e�ective"), word("o�er"), word("su�er")),
                List.of(surname, otherFont, otherWidth, ambiguous, question)));
        assertEquals("Rudoff", surname.getValue());
        assertEquals("Rudo�", otherFont.getValue());
        assertEquals("Rudo�", otherWidth.getValue());
        assertEquals("baffling", ambiguous.getValue());
        assertEquals("Really?", question.getValue());
        TextChunk fresh = word("Rudo�");
        LigatureEvidence.recover(List.of(List.of(fresh)));
        assertEquals("Rudo�", fresh.getValue());
    }

    @Test
    void looksBeyondWrapHyphenBeforeAcceptingShortDictionaryPrefix() {
        TextChunk split = word("e�-");
        LigatureEvidence.recover(List.of(List.of(split, word("cient."))));
        assertEquals("effi-", split.getValue());
    }

    private TextLine symbolLine(String font, double y) {
        TextLine line = new TextLine(run("j", font, 7, 5.8, 10, y));
        line.add(run(" ", "Body", 10, 4, 16, y));
        line.add(run("Example", "Body", 10, 6, 20, y));
        return line;
    }

    @Test
    void requiresRepeatedAlignedSymbolsInADifferentFont() {
        TextLine one = symbolLine("Symbols", 50);
        TextLine two = symbolLine("Symbols", 30);
        TextLine ordinary = symbolLine("Body", 10);
        TextLineProcessor.restoreSymbolBullets(List.of(one, ordinary));
        assertEquals("j", one.getFirstTextChunk().getValue());
        TextLineProcessor.restoreSymbolBullets(List.of(one, two, ordinary));
        assertEquals("•", one.getFirstTextChunk().getValue());
        assertEquals("•", two.getFirstTextChunk().getValue());
        assertEquals("j", ordinary.getFirstTextChunk().getValue());
    }

    @Test
    void protectsSmallReferencesAndHangingContinuationsButNotPageNumbers() {
        TextLine note = new TextLine(run("4 Short citation.", "Body", 8, 4, 10, 24));
        TextLine tail = new TextLine(run("Publisher.", "Body", 8, 4, 18, 15));
        assertTrue(HeaderFooterProcessor.isReferenceLine(note, null, 10));
        assertTrue(HeaderFooterProcessor.isReferenceLine(tail, note, 10));
        assertFalse(HeaderFooterProcessor.isReferenceLine(tail, null, 10));
        assertFalse(HeaderFooterProcessor.isReferenceLine(new TextLine(word("33")), null, 12));
    }

    @Test
    void joinsOnlyTouchingStripsWithAFigureCaption() {
        ImageChunk top = new ImageChunk(new BoundingBox(0, 10, 60, 100, 100));
        ImageChunk bottom = new ImageChunk(new BoundingBox(0, 10, 30, 100, 60));
        SemanticParagraph label = new SemanticParagraph();
        label.add(new TextLine(run("Figure 3.4 Test", "Body", 9, 4, 10, 12)));
        List<IObject> items = new ArrayList<>(List.of(top, bottom));
        CaptionProcessor.mergeFigureTiles(items);
        assertEquals(2, items.size());
        items.add(label);
        CaptionProcessor.mergeFigureTiles(items);
        assertEquals(2, items.size());
        assertEquals(70.0, items.get(0).getHeight(), 0.01);
        List<IObject> spaced = new ArrayList<>(List.of(top,
                new ImageChunk(new BoundingBox(0, 10, 30, 100, 57)), label));
        CaptionProcessor.mergeFigureTiles(spaced);
        assertEquals(3, spaced.size());
    }
}
