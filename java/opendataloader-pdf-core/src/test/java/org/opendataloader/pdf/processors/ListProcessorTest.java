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
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.maps.AccumulatedNodeMapper;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

public class ListProcessorTest {

    @Test
    public void testProcessLists() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> pageContents = new ArrayList<>();
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(pageContents);
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "1. test", 10, 30.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "2. test", 10, 20.0)));
        ListProcessor.processLists(contents, false);
        Assertions.assertEquals(1, contents.get(0).size());
        Assertions.assertTrue(contents.get(0).get(0) instanceof PDFList);
    }

    @Test
    public void testProcessListsFromTextNodes() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setAccumulatedNodeMapper(new AccumulatedNodeMapper());
        List<IObject> contents = new ArrayList<>();
        SemanticParagraph paragraph1 = new SemanticParagraph();
        contents.add(paragraph1);
        paragraph1.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "1. test", 10, 30.0)));
        SemanticParagraph paragraph2 = new SemanticParagraph();
        contents.add(paragraph2);
        paragraph2.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "2. test", 10, 20.0)));
        contents = ListProcessor.processListsFromTextNodes(contents);
        Assertions.assertEquals(1, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof PDFList);
    }

    @Test
    public void testCheckNeighborLists() {
        StaticContainers.setIsDataLoader(true);
        List<IObject> pageContents = new ArrayList<>();
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(pageContents);
        PDFList list1 = new PDFList();
        PDFList list2 = new PDFList();
        pageContents.add(list1);
        pageContents.add(list2);
        ListItem listItem1 = new ListItem(new BoundingBox(), 1l);
        listItem1.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 50.0, 20.0, 60.0),
            "1. test", 10, 50.0)));
        list1.add(listItem1);
        ListItem listItem2 = new ListItem(new BoundingBox(), 2l);
        listItem2.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 40.0, 20.0, 50.0),
            "2. test", 10, 40.0)));
        list1.add(listItem2);
        ListItem listItem3 = new ListItem(new BoundingBox(), 3l);
        listItem3.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "3. test", 10, 30.0)));
        list2.add(listItem3);
        ListItem listItem4 = new ListItem(new BoundingBox(), 4l);
        listItem4.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "4. test", 10, 20.0)));
        list2.add(listItem4);
        ListProcessor.checkNeighborLists(contents);
        contents.set(0, DocumentProcessor.removeNullObjectsFromList(contents.get(0)));
        Assertions.assertEquals(1, contents.size());
        Assertions.assertEquals(1, contents.get(0).size());
        Assertions.assertTrue(contents.get(0).get(0) instanceof PDFList);
        Assertions.assertEquals(4, ((PDFList) contents.get(0).get(0)).getNumberOfListItems());
    }

    @Test
    public void testProcessListsWithSingleCharacterLabels() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> pageContents = new ArrayList<>();
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(pageContents);
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 50.0, 20.0, 60.0),
            "1", 10, 50.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 40.0, 20.0, 50.0),
            "가. 첫 번째 항목", 10, 40.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "나. 두 번째 항목", 10, 30.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            ")", 10, 20.0)));
        int originalSize = pageContents.size();
        ListProcessor.processLists(contents, false);
        Assertions.assertFalse(contents.get(0).isEmpty(),
            "Content should not be empty after processing");
        Assertions.assertTrue(contents.get(0).size() <= originalSize,
            "Content size should not exceed original size");
    }

    @Test
    public void testProcessListsWithEdgeCaseLabels() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> pageContents = new ArrayList<>();
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(pageContents);
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 50.0, 20.0, 60.0),
            "a", 10, 50.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 40.0, 20.0, 50.0),
            "b", 10, 40.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "1)", 10, 30.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "2)", 10, 20.0)));
        int originalSize = pageContents.size();
        ListProcessor.processLists(contents, false);
        Assertions.assertFalse(contents.get(0).isEmpty(),
            "Content should not be empty after processing");
        Assertions.assertTrue(contents.get(0).size() <= originalSize,
            "Content size should not exceed original size");
    }

    /**
     * Lettered appendix headings ("A Contributions", "B Related Works") set larger than
     * the body: the body line under each heading is not the heading item wrapping onto a
     * second line.
     */
    @Test
    public void testLargerOneLineItemDoesNotAbsorbSmallerLineBelow() {
        StaticLayoutContainers.setCurrentContentId(1L);
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        List<IObject> pageContents = new ArrayList<>();
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(pageContents);
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 100.0, 120.0, 112.0),
            "1. Contributions", 12, 100.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 86.0, 200.0, 96.0),
            "The contributions of this study are as follows", 10, 86.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 60.0, 120.0, 72.0),
            "2. Related Works", 12, 60.0)));
        pageContents.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 46.0, 200.0, 56.0),
            "Following the advent of language models we study", 10, 46.0)));
        ListProcessor.processLists(contents, false);
        PDFList list = (PDFList) contents.get(0).stream().filter(o -> o instanceof PDFList).findFirst().orElseThrow();
        Assertions.assertEquals(1, list.getListItems().get(0).getLinesNumber());
    }

    private static TextLine line(double left, double right, int row, String text) {
        double bottom = 700 - 12.0 * row;
        return new TextLine(new TextChunk(new BoundingBox(0, left, bottom, right, bottom + 10), text, 10, bottom));
    }

    private static List<IObject> process(TextLine... lines) {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setAccumulatedNodeMapper(new AccumulatedNodeMapper());
        StaticLayoutContainers.setCurrentContentId(1);
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(new ArrayList<>(List.of(lines)));
        ListProcessor.processLists(contents, false);
        return ListProcessor.processListsFromTextNodes(ParagraphProcessor.processParagraphs(contents.get(0)));
    }

    @Test
    public void testReferenceNumbersAtLineStartAreNotListItems() {
        // "2" and "3" used to pair up as the two items of one list.
        List<IObject> contents = process(
            line(10, 250, 0, "The rest of the paper is as follows. Section"),
            line(10, 250, 1, "2 reviews related work on scene text, and the"),
            line(10, 250, 2, "distortion will be complicated. As shown in Fig."),
            line(10, 250, 3, "3, the characters in the image become slanted."));
        Assertions.assertEquals(1, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof SemanticParagraph);
        Assertions.assertEquals(4, ((SemanticParagraph) contents.get(0)).getLinesNumber());
    }

    @Test
    public void testReferenceNumberClosingSentenceStaysInParagraph() {
        List<IObject> contents = process(
            line(10, 250, 0, "The offsets of every part are given in Table"),
            line(10, 250, 1, "2. The kernel sizes are given in the last row of"),
            line(10, 250, 2, "the table, and the steps are given in Section"),
            line(10, 250, 3, "3. They are the same for all of the other parts."));
        Assertions.assertEquals(1, contents.size());
        Assertions.assertEquals(4, ((SemanticParagraph) contents.get(0)).getLinesNumber());
    }

    @Test
    public void testItemsEndingInReferenceWordStayAList() {
        List<IObject> contents = process(
            line(10, 250, 0, "1. Read the introduction and the next Section"),
            line(10, 250, 1, "2. Answer all of the questions on the first page"),
            line(10, 250, 2, "3. Compare the answers with those of your group"));
        Assertions.assertEquals(1, contents.size());
        Assertions.assertEquals(3, ((PDFList) contents.get(0)).getNumberOfListItems());
    }
}
