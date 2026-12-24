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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlainListProcessorTest {

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
    }

    private static TextLine line(String value, double left, double baseline) {
        TextChunk chunk = new TextChunk(new BoundingBox(0, left, baseline - 2, left + value.length() * 5, baseline + 8),
            value, "Font1", 10, 400, 0, baseline, new double[]{0.0}, null, 0);
        chunk.adjustSymbolEndsToBoundingBox(null);
        return new TextLine(chunk);
    }

    private static List<IObject> lines(Object... valuesAndLefts) {
        List<IObject> lines = new ArrayList<>();
        for (int i = 0; i < valuesAndLefts.length; i += 2) {
            lines.add(line((String) valuesAndLefts[i], ((Number) valuesAndLefts[i + 1]).doubleValue(), 700 - 7 * i));
        }
        return lines;
    }

    private static String outline(PDFList list) {
        return list.getListItems().stream().map(PlainListProcessorTest::outline).collect(Collectors.joining(", "));
    }

    private static String outline(ListItem item) {
        String text = item.getLines().stream().map(TextLine::getValue).collect(Collectors.joining(" "));
        return item.getContents().isEmpty() ? text : text + " (" + outline((PDFList) item.getContents().get(0)) + ")";
    }

    @Test
    void contentsAreNestedByTheirSectionNumbers() {
        List<IObject> result = PlainListProcessor.processContentsEntries(lines(
            "Contents", 72,
            "2.4 Techniques 92", 100, "Exercise 2.4 97", 126,
            "3 Fallacies 107", 98,
            "3.1 “Cause” in General 107", 100, "Exercise 3.1 109", 126,
            "3.2 Presumption, Ambiguity,", 100, "and Transference 141", 126,
            "Glossary 615", 98));

        assertEquals(2, result.size());
        assertEquals("2.4 Techniques 92 (Exercise 2.4 97), 3 Fallacies 107 (3.1 “Cause” in General 107 (Exercise 3.1 109), "
            + "3.2 Presumption, Ambiguity, and Transference 141), Glossary 615", outline((PDFList) result.get(1)));
        assertTrue(PlainListProcessor.isContentsList((PDFList) PlainListProcessor.processContentsEntries(lines(
            "1 One 1", 98, "1.1 First 1", 100, "1.2 Second 4", 100, "2 Two 9", 98)).get(0)));
    }

    @Test
    void numberedLinesWithoutRisingPageNumbersAreNoContents() {
        List<IObject> rows = lines("1.1 Revenue 900", 100, "1.2 Costs 400", 100, "1.3 Margin 500", 100, "2 Total 80", 100);
        assertEquals(rows, PlainListProcessor.processContentsEntries(rows));
    }

    @Test
    void termColumnsNeedPlainLowerCaseTerms() {
        List<IObject> amounts = lines("The amounts are", 72);
        for (int row = 0; row < 4; row++) {
            amounts.add(line("item", 72, 680 - 12 * row));
            amounts.add(line("" + row, 110, 680 - 12 * row));
        }
        assertEquals(amounts, PlainListProcessor.processTermColumns(amounts));
    }

    @Test
    void referencesInACellAreOneItemEach() {
        List<IObject> result = PlainListProcessor.processReferenceCell(lines(
            "Chapter 3", 100, "Sections", 100, "7.1–7.4", 100, "Section 6.6", 100, "Truth Trees", 100, "supplement", 100));
        assertEquals("Chapter 3, Sections 7.1–7.4, Section 6.6, Truth Trees supplement", outline((PDFList) result.get(0)));

        List<IObject> prose = lines("Chapter 3", 100, "The book goes on", 100, "with more text", 100);
        assertSame(prose, PlainListProcessor.processReferenceCell(prose));
    }
}
