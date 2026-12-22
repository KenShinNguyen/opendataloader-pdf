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
import org.opendataloader.pdf.utils.TextNodeStatistics;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class HeadingProcessorTest {

    @Test
    public void testProcessHeadings() {
        StaticContainers.setIsDataLoader(true);
        StaticLayoutContainers.setHeadings(new ArrayList<>());
        List<IObject> contents = new ArrayList<>();
        SemanticParagraph paragraph1 = new SemanticParagraph();
        contents.add(paragraph1);
        paragraph1.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "HEADING", "Font1", 20, 700, 0, 30.0, new double[]{0.0},
            null, 0)));
        SemanticParagraph paragraph2 = new SemanticParagraph();
        contents.add(paragraph2);
        paragraph2.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "Paragraph", "Font1", 10, 700, 0, 20.0, new double[]{0.5},
            null, 0)));
        HeadingProcessor.processHeadings(contents, false);
        Assertions.assertEquals(2, contents.size());
        Assertions.assertTrue(contents.get(0) instanceof SemanticHeading);
    }

    /**
     * A drop cap scores exactly like a real heading on font size and weight alone - that
     * is the entire point of a drop cap - so isBodyText's size comparison cannot veto it.
     * "“D" (a paragraph opening with quoted dialogue, its drop-capped first letter
     * split into its own node) at heading-sized font, followed by "efine your terms!" at
     * body size, must stay a plain paragraph: concatenating the two spells "define", a
     * real word, which is exactly what tells this apart from an actual heading. Found in
     * real output from "Read, Reason, Write" as a spurious "# “D" heading.
     */
    @Test
    public void aDropCapIsNotMistakenForAHeading() {
        StaticContainers.setIsDataLoader(true);
        StaticLayoutContainers.setHeadings(new ArrayList<>());
        List<IObject> contents = new ArrayList<>();
        SemanticParagraph dropCap = new SemanticParagraph();
        contents.add(dropCap);
        dropCap.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "“D", "Font1", 20, 700, 0, 30.0, new double[]{0.0},
            null, 0)));
        SemanticParagraph rest = new SemanticParagraph();
        contents.add(rest);
        rest.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "efine your terms!", "Font1", 10, 700, 0, 20.0, new double[]{0.5},
            null, 0)));

        HeadingProcessor.processHeadings(contents, false);

        assertThat(contents.get(0)).isNotInstanceOf(SemanticHeading.class);
    }

    /**
     * A drop-capped letter that is already a complete one-letter word on its own - "I" -
     * is the same bug in a different shape: the next node starts an unrelated word
     * ("really"), so "I" + "really" concatenating into "ireally" is never going to be a
     * real word, unlike "D" + "efine". Checking whether the bare letter is already a word
     * catches this case too. Found in real output as a spurious "# “I" heading opening a
     * paragraph of quoted dialogue ("I really love Spencer's Camaro...").
     */
    @Test
    public void aDropCapThatIsAlreadyAOneLetterWordOnItsOwnIsNotMistakenForAHeading() {
        StaticContainers.setIsDataLoader(true);
        StaticLayoutContainers.setHeadings(new ArrayList<>());
        List<IObject> contents = new ArrayList<>();
        SemanticParagraph dropCap = new SemanticParagraph();
        contents.add(dropCap);
        dropCap.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "“I", "Font1", 20, 700, 0, 30.0, new double[]{0.0},
            null, 0)));
        SemanticParagraph rest = new SemanticParagraph();
        contents.add(rest);
        rest.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "really love Spencer’s Camaro", "Font1", 10, 700, 0, 20.0, new double[]{0.5},
            null, 0)));

        HeadingProcessor.processHeadings(contents, false);

        assertThat(contents.get(0)).isNotInstanceOf(SemanticHeading.class);
    }

    @Test
    void introductionBeforeLargerPartStartsAtRoot() {
        SemanticHeading intro = new SemanticHeading();
        SemanticHeading section = new SemanticHeading();
        SemanticHeading part = new SemanticHeading();
        SemanticHeading chapter = new SemanticHeading();
        intro.setHeadingLevel(2);
        section.setHeadingLevel(5);
        part.setHeadingLevel(1);
        chapter.setHeadingLevel(2);
        HeadingStructureProcessor.relevelHeadings(List.of(List.of(intro, section), List.of(part, chapter)));
        Assertions.assertEquals(1, intro.getHeadingLevel());
        Assertions.assertEquals(2, section.getHeadingLevel());
        Assertions.assertEquals(1, part.getHeadingLevel());
        Assertions.assertEquals(2, chapter.getHeadingLevel());
    }

    @Test
    public void testDetectHeadingsLevels() {
        StaticContainers.setIsDataLoader(true);
        List<SemanticHeading> headings = new ArrayList<>();
        StaticLayoutContainers.setHeadings(headings);
        SemanticHeading heading1 = new SemanticHeading();
        headings.add(heading1);
        heading1.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            "HEADING", "Font1", 20, 700, 0, 30.0, new double[]{0.0},
            null, 0)));
        SemanticHeading heading2 = new SemanticHeading();
        headings.add(heading2);
        heading2.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            "Paragraph", "Font1", 10, 700, 0, 20.0, new double[]{0.5},
            null, 0)));
        HeadingProcessor.detectHeadingsLevels();
        Assertions.assertEquals(2, headings.size());
        Assertions.assertEquals(1, headings.get(0).getHeadingLevel());
        Assertions.assertEquals(2, headings.get(1).getHeadingLevel());
    }

    private static SemanticParagraph textNodeOfSize(String text, double fontSize) {
        SemanticParagraph node = new SemanticParagraph();
        node.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0, 20.0, 40.0),
            text, "Font1", fontSize, 400, 0, fontSize, new double[]{0.0}, null, 0)));
        return node;
    }

    /**
     * Reproduces a page whose only text nodes are the tail of a paragraph broken across
     * a page boundary ("personally could be.") and three footnotes: too few samples for
     * the page's own font-size statistics to mean anything, and the footnotes happen to
     * be smaller, which used to make the candidate look "larger than body" and skip the
     * sentence-shape veto entirely.
     */
    @Test
    public void isBodyTextFallsBackToSentenceShapeWhenThePageHasTooFewSamples() {
        TextNodeStatistics statistics = new TextNodeStatistics();
        statistics.addTextNode(textNodeOfSize("personally could be.", 15.007));
        statistics.addTextNode(textNodeOfSize("footnote one", 11.255));
        statistics.addTextNode(textNodeOfSize("footnote two", 11.255));
        statistics.addTextNode(textNodeOfSize("footnote three", 11.255));

        SemanticTextNode candidate = textNodeOfSize("personally could be.", 15.007);

        assertThat(HeadingProcessor.isBodyText(candidate, statistics)).isTrue();
    }

    /**
     * The same fallback must not fire for a genuine heading just because its page happens
     * to carry few samples - it only ever demotes a candidate the sentence-shape check
     * already flags as prose.
     */
    @Test
    public void isBodyTextStillKeepsARealHeadingOnASparsePage() {
        TextNodeStatistics statistics = new TextNodeStatistics();
        statistics.addTextNode(textNodeOfSize("footnote one", 11.255));

        SemanticTextNode candidate = textNodeOfSize("CONCLUSION", 25.009);

        assertThat(HeadingProcessor.isBodyText(candidate, statistics)).isFalse();
    }

    private static TextNodeStatistics bodyOfSize(double fontSize) {
        TextNodeStatistics statistics = new TextNodeStatistics();
        for (int i = 0; i < 10; i++) {
            statistics.addTextNode(textNodeOfSize("body text line", fontSize));
        }
        return statistics;
    }

    /** A 33pt section title over 10.5pt body text is display type. */
    @Test
    public void isDisplaySizeAcceptsATitleFarLargerThanTheBody() {
        TextNodeStatistics statistics = bodyOfSize(10.5);

        assertThat(HeadingProcessor.isDisplaySize(textNodeOfSize("Regulatory cholesterol", 33.0), statistics)).isTrue();
        assertThat(HeadingProcessor.isDisplaySize(textNodeOfSize("Slightly larger", 12.0), statistics)).isFalse();
    }

    /** A big statistic or page number has no words to be a heading. */
    @Test
    public void isDisplaySizeRejectsBareNumbers() {
        TextNodeStatistics statistics = bodyOfSize(10.5);

        assertThat(HeadingProcessor.isDisplaySize(textNodeOfSize("81%", 33.0), statistics)).isFalse();
    }

    /** Without enough samples the body size is unknown, so nothing is display type. */
    @Test
    public void isDisplaySizeNeedsAReliableBodySize() {
        TextNodeStatistics statistics = new TextNodeStatistics();
        statistics.addTextNode(textNodeOfSize("footnote", 8.0));

        assertThat(HeadingProcessor.isDisplaySize(textNodeOfSize("Big words", 33.0), statistics)).isFalse();
    }

    /** A figure set a little larger on a data page is not a heading; a chapter number set large is. */
    @Test
    public void bareNumbersNeedDisplaySize() {
        TextNodeStatistics statistics = bodyOfSize(5.0);

        assertThat(HeadingProcessor.hasLetters(textNodeOfSize("95.5", 6.0))).isFalse();
        assertThat(HeadingProcessor.isDisplayNumber(textNodeOfSize("95.5", 6.0), statistics)).isFalse();
        assertThat(HeadingProcessor.isDisplayNumber(textNodeOfSize("2", 30.0), statistics)).isTrue();
        assertThat(HeadingProcessor.hasLetters(textNodeOfSize("Chapter 2", 6.0))).isTrue();
    }

    @Test
    public void contentsTitleIsRecognisedByItsWording() {
        assertThat(HeadingProcessor.isContentsTitle(textNodeOfSize("Table of Contents", 12.0))).isTrue();
        assertThat(HeadingProcessor.isContentsTitle(textNodeOfSize("CONTENTS", 12.0))).isTrue();
        assertThat(HeadingProcessor.isContentsTitle(textNodeOfSize("Mục lục", 12.0))).isTrue();
        assertThat(HeadingProcessor.isContentsTitle(textNodeOfSize("The contents of the box", 12.0))).isFalse();
    }

    /** A borderless table row merged into one line has gaps of several font sizes. */
    @Test
    public void tableRowIsNotAHeading() {
        SemanticParagraph row = new SemanticParagraph();
        TextLine line = new TextLine();
        line.add(new TextChunk(new BoundingBox(0, 10.0, 30.0, 60.0, 37.0), "Service Stage", 7, 30.0));
        TextChunk gap = new TextChunk(new BoundingBox(0, 60.0, 30.0, 120.0, 37.0), " ", 7, 30.0);
        gap.setTextStart(60.0);
        gap.setTextEnd(120.0);
        line.add(gap);
        line.add(new TextChunk(new BoundingBox(0, 120.0, 30.0, 170.0, 37.0), "Function Name", 7, 30.0));
        row.add(line);

        assertThat(HeadingProcessor.isTableRow(row)).isTrue();
        assertThat(HeadingProcessor.isTableRow(textNodeOfSize("Key Functions by Main Service Flow", 17.0))).isFalse();
    }

    private static TextLine bodyLine(String text, double top) {
        return new TextLine(new TextChunk(new BoundingBox(0, 54.0, top - 11.5, 558.0, top),
            text, "Montserrat-Regular", 11.5, 400, 0, top - 9.0, new double[]{0.0}, null, 0));
    }

    /** A page opening with a one-line title in the body style, well above a paragraph (doc 107). */
    private static List<IObject> pageWithTitle(String title, double paragraphTop) {
        StaticContainers.setKeepLineBreaks(false);
        List<IObject> contents = new ArrayList<>();
        SemanticParagraph heading = new SemanticParagraph();
        heading.add(bodyLine(title, 724.0));
        contents.add(heading);
        SemanticParagraph paragraph = new SemanticParagraph();
        paragraph.add(bodyLine("Why do some researchers abhor digital and favor print, or vice-versa? The classic print",
            paragraphTop));
        paragraph.add(bodyLine("vs. digital debate was necessary for us to understand readers' preferences.",
            paragraphTop - 17.0));
        contents.add(paragraph);
        return contents;
    }

    @Test
    public void aBodyStyledTitleAboveAParagraphIsAHeading() {
        StaticContainers.setIsDataLoader(true);
        StaticLayoutContainers.setHeadings(new ArrayList<>());
        List<IObject> contents = pageWithTitle("Print vs. Digital", 692.0);

        HeadingProcessor.processHeadings(contents, false);

        assertThat(contents.get(0)).isInstanceOf(SemanticHeading.class);
    }

    @Test
    public void aBodyStyledLineCloseToTheParagraphIsNotAHeading() {
        StaticContainers.setIsDataLoader(true);
        StaticLayoutContainers.setHeadings(new ArrayList<>());
        List<IObject> contents = pageWithTitle("Print vs. Digital", 707.0);

        HeadingProcessor.processHeadings(contents, false);

        assertThat(contents.get(0)).isNotInstanceOf(SemanticHeading.class);
    }

    @Test
    public void isTitleCaseNeedsCapitalisedWordsAndNoClosingPunctuation() {
        assertThat(HeadingProcessor.isTitleCase("Print vs. Digital")).isTrue();
        assertThat(HeadingProcessor.isTitleCase("Results of the Survey")).isTrue();
        assertThat(HeadingProcessor.isTitleCase("Print versus digital")).isFalse();
        assertThat(HeadingProcessor.isTitleCase("See Figure 3")).isFalse();
        assertThat(HeadingProcessor.isTitleCase("Notes:")).isFalse();
        assertThat(HeadingProcessor.isTitleCase("This Line Has Far Too Many Words To Be A Title")).isFalse();
    }

    @Test
    public void smallPrintIsNotAHeading() {
        TextNodeStatistics statistics = bodyOfSize(11.0);

        assertThat(HeadingProcessor.isSmallPrint(textNodeOfSize("Source: National Bureau of Statistics", 8.0), statistics)).isTrue();
        assertThat(HeadingProcessor.isSmallPrint(textNodeOfSize("15 https://www.example.org/content/5524", 8.0), statistics)).isTrue();
        assertThat(HeadingProcessor.isSmallPrint(textNodeOfSize("146 | Soil Erosion and Conservation", 8.0), statistics)).isTrue();
        assertThat(HeadingProcessor.isSmallPrint(textNodeOfSize("Methods", 11.0), statistics)).isFalse();
    }

    @Test
    public void aLongPlainNoteIsNotAHeading() {
        TextNodeStatistics statistics = bodyOfSize(10.0);
        SemanticParagraph note = textNodeOfSize("2. Content in this section is adapted from an encyclopedia entry about", 12.0);
        for (int i = 1; i < 4; i++) {
            note.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 30.0 - 14 * i, 20.0, 40.0 - 14 * i),
                "checking the facts that writers use, and it is used under a free licence that names them.",
                "Font1", 12.0, 400, 0, 30.0 - 14 * i, new double[]{0.0}, null, 0)));
        }

        assertThat(HeadingProcessor.isLongPlainText(note, statistics)).isTrue();
        assertThat(HeadingProcessor.isLongPlainText(textNodeOfSize("Checking Facts", 12.0), statistics)).isFalse();
    }
}
