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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MarkdownEmphasisTest {

    private static String mark(String text, int prefix, boolean heading, boolean cell, String... fontsAndTexts) {
        TextLine line = new TextLine();
        for (int i = 0; i < fontsAndTexts.length; i += 2) {
            line.add(new TextChunk(new BoundingBox(0, 50 * i, 0, 50 * i + 90, 10), fontsAndTexts[i + 1],
                fontsAndTexts[i], 10, 400, 0, 2, new double[]{0.0}, null, 0));
        }
        return MarkdownEmphasis.mark(text, List.of(line), prefix, heading, cell);
    }

    @ParameterizedTest
    @CsvSource({
        "ABCDEF+MyriadPro-BoldIt, ***term***", "TimesNewRomanPS-BoldMT, **term**", "MinionPro-It, *term*",
        "ABCDEF+NimbusRomNo9L-Medi, **term**", "ABCDEF+NimbusRomNo9L-ReguItal, *term*",
        "ABCDEF+NimbusRomNo9L-MediItal, ***term***", "ABCDEF+CMBX10, **term**", "CMTI10, *term*", "SFTI1000, *term*",
        "HelveticaNeue-Medium, term", "ABCDEF+NimbusRomNo9L-Regu, term", "ABCDEF+CMMI10, term", "Digital, term",
    })
    void readsWeightAndSlantFromTheFontName(String font, String expected) {
        assertEquals("A " + expected + " here",
            MarkdownEmphasis.resolve(mark("A term here", 0, false, false, "Serif", "A ", font, "term", "Serif", " here"), false));
    }

    @Test
    void labelsHeadingsAndHeaderCellsStayPlain() {
        assertEquals("a. *why*", MarkdownEmphasis.resolve(
            mark("a. why", 3, false, false, "Serif-Bold", "a. ", "Serif-Italic", "why"), false));
        assertEquals("Title", mark("Title", 0, true, false, "Serif-Bold", "Title"));
        assertEquals("Total", mark("Total", 0, false, true, "Serif-Bold", "Total"));
        assertEquals("Exercise 3.1 109", mark("Exercise 3.1 109", 0, false, false, "Serif-Bold", "Exercise 3.1 109"));
    }

    @Test
    void htmlTablesGetTags() {
        assertEquals("the <strong>first</strong> part", MarkdownEmphasis.resolve(
            mark("the first part", 0, false, true, "Serif", "the ", "Serif-Bold", "first", "Serif", " part"), true));
    }

    @Test
    void textThatDoesNotFollowItsGlyphsIsLeftAlone() {
        assertEquals("other words", mark("other words", 0, false, false, "Serif-Bold", "nothing alike"));
        assertEquals("2*3 = six", mark("2*3 = six", 0, false, false, "Serif", "2*3 = ", "Serif-Bold", "six"));
    }
}
