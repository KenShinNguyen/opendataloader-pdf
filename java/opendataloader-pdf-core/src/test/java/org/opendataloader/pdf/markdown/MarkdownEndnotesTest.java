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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownEndnotesTest {

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
    }

    private static TextLine line(int page, String text) {
        return new TextLine(new TextChunk(new BoundingBox(page, 10, 100, 200, 110), text, 10, 100));
    }

    private static SemanticParagraph paragraph(int page, String... lines) {
        SemanticParagraph paragraph = new SemanticParagraph();
        for (String text : lines) {
            paragraph.add(line(page, text));
        }
        return paragraph;
    }

    private static SemanticParagraph reference(String number) {
        TextLine line = line(0, "A claim.");
        line.add(new TextChunk(new BoundingBox(0, 200, 105, 205, 111), number, 6, 105));
        SemanticParagraph paragraph = new SemanticParagraph();
        paragraph.add(line);
        return paragraph;
    }

    private static PDFList list(int page, String... items) {
        PDFList list = new PDFList();
        for (String text : items) {
            ListItem item = new ListItem(new BoundingBox(), null);
            item.add(line(page, text));
            list.add(item);
        }
        return list;
    }

    private static List<String> written(Map<IObject, List<MarkdownEndnotes.Segment>> notes, IObject object) {
        return notes.get(object).stream().map(segment -> segment.getLabel() + "|" + segment.lines.stream()
            .map(TextLine::getValue).collect(Collectors.joining("/"))).collect(Collectors.toList());
    }

    private static List<IObject> book(IObject... section) {
        List<IObject> flat = new ArrayList<>(List.of(reference("1"), reference("2"), reference("3"), paragraph(5, "ENDNOTES")));
        flat.addAll(List.of(section));
        return flat;
    }

    @Test
    void aNoteRunsToTheNextNumberAcrossBrokenListsAndPages() {
        PDFList first = list(5, "1 Wasik, J. (2012) Hacked.", "2 Slovic, P. and Johnson, S.M.");
        SemanticParagraph rest = paragraph(6, "(2000) The affect heuristic.");
        PDFList second = list(6, "3 Ross, M. (1979) Biases.");
        Map<IObject, List<MarkdownEndnotes.Segment>> notes = MarkdownEndnotes.find(book(first, rest, second), true);
        assertThat(written(notes, first)).containsExactly("1|1 Wasik, J. (2012) Hacked.",
            "2|2 Slovic, P. and Johnson, S.M./(2000) The affect heuristic.");
        assertThat(notes.get(rest)).isEmpty();
        assertThat(written(notes, second)).containsExactly("3|3 Ross, M. (1979) Biases.");
    }

    @Test
    void pageByPageOutputKeepsLinesOnTheirPage() {
        PDFList first = list(5, "1 One.", "2 Two starts", "3 Three starts");
        SemanticParagraph rest = paragraph(6, "and ends here.");
        Map<IObject, List<MarkdownEndnotes.Segment>> notes = MarkdownEndnotes.find(book(first, rest), false);
        assertThat(written(notes, first)).hasSize(3);
        assertThat(notes).doesNotContainKey(rest);
    }

    @Test
    void aNoteNothingRefersToStaysVisible() {
        PDFList section = list(5, "1 One.", "2 Two.", "3 Three.", "4 Its mark is inside an image.");
        assertThat(written(MarkdownEndnotes.find(book(section), true), section))
            .containsExactly("1|1 One.", "2|2 Two.", "3|3 Three.", "null|4 Its mark is inside an image.");
    }

    @Test
    void notesThatDoNotMatchTheReferencesStayAList() {
        List<IObject> flat = new ArrayList<>(List.of(reference("7"), reference("8"), paragraph(5, "Notes"),
            list(5, "1 Bring a pen.", "2 Be on time.", "3 Ask questions.")));
        assertThat(MarkdownEndnotes.find(flat, true)).isEmpty();
    }

    @Test
    void theIndexAfterTheNotesIsLeftAlone() {
        SemanticHeading index = new SemanticHeading(paragraph(9, "INDEX"));
        SemanticParagraph entries = paragraph(9, "argument 18, 27", "bias 13");
        Map<IObject, List<MarkdownEndnotes.Segment>> notes = MarkdownEndnotes.find(
            book(list(5, "1 One.", "2 Two.", "3 Three."), index, entries), true);
        assertThat(notes).hasSize(1).doesNotContainKeys(index, entries);
    }
}
