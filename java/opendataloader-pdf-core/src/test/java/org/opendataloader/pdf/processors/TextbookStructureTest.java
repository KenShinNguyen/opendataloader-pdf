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
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.utils.TextNodeStatistics;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.maps.AccumulatedNodeMapper;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Layout of a textbook with short definitions, boxes, and titles told apart by colour. */
class TextbookStructureTest {

    private static final double[] BLACK = {0, 0, 0};
    private static final double[] PURPLE = {0.5, 0, 0.5};
    private static final double[] DARK = {0.28, 0.07, 0.38};
    private static final double[] BLUE = {0.07, 0.3, 0.53};
    private static final String BODY = "Plain running text that says enough about the size of the body. ".repeat(5);

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setKeepLineBreaks(false);
        StaticContainers.setAccumulatedNodeMapper(new AccumulatedNodeMapper());
        StaticLayoutContainers.setHeadings(new ArrayList<>());
    }

    private static TextChunk chunk(int page, double left, double width, double y, String text, double size,
                                   double weight, double[] colour) {
        return new TextChunk(new BoundingBox(page, left, y, left + width, y + size), text, "F" + weight,
            size, weight, 0, y, colour, null, 0);
    }

    private static TextLine line(double left, double width, double y, String text) {
        return new TextLine(chunk(0, left, width, y, text, 10, 400, BLACK));
    }

    /** A line opening with a bold term. */
    private static TextLine definition(double width, double y, String term, String text) {
        TextLine line = new TextLine(chunk(0, 10, 50, y, term, 10, 700, BLACK));
        line.add(chunk(0, 60, width - 50, y, text, 10, 400, BLACK));
        return line;
    }

    private static List<String> paragraphs(TextLine... lines) {
        return ParagraphProcessor.processParagraphs(new ArrayList<>(List.of(lines))).stream()
            .map(object -> ((SemanticTextNode) object).getValue().replaceAll("\\s+", " ").trim())
            .collect(Collectors.toList());
    }

    @Test
    void aBlankSpaceEndsAShortDefinitionWithoutAFullStop() {
        assertThat(paragraphs(
            definition(400, 200, "Bias:", "a one-sided way that creates a distorted account"),
            line(10, 60, 190, "actually are"),
            line(10, 400, 170, "If, for example, I am madly in love with you, I may"),
            line(10, 390, 160, "be biased in my assessment of your skills"))).hasSize(2);
    }

    @Test
    void aBoldTermUnderABlankSpaceStartsAParagraph() {
        assertThat(paragraphs(
            definition(400, 200, "Theory:", "a general explanation of the nature of a phenomenon"),
            definition(400, 180, "Hypothesis:", "a precise, testable prediction"))).hasSize(2);
    }

    @Test
    void doubleSpacedLinesAndSentencesAcrossAGapStayTogether() {
        assertThat(paragraphs(
            line(10, 400, 200, "Every line of this paragraph is set"),
            line(10, 400, 180, "with a blank line below it, all the"),
            line(10, 400, 160, "way down to the end of the page"))).hasSize(1);
        assertThat(ParagraphProcessor.processParagraphs(new ArrayList<>(List.of(
            line(10, 400, 200, "where the value of the fraction"),
            line(10, 400, 190, "is found by dividing the sum"),
            line(10, 400, 174, "of all terms by their number")))).size())
            .isLessThanOrEqualTo(2);
    }

    @Test
    void aLabelOnItsOwnLineRunsIntoItsDefinition() {
        List<IObject> result = ParagraphProcessor.processParagraphs(new ArrayList<>(List.of(
            new TextLine(chunk(0, 10, 100, 200, "Advice and warnings:", 10, 700, BLACK)),
            line(30, 300, 190, "opinions about what someone should do"))));
        assertThat(result).hasSize(1);
    }

    @Test
    void boxTitlesSpreadOverPagesAreNotAList() {
        List<List<IObject>> pages = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            pages.add(new ArrayList<>(List.of(new TextLine(
                chunk(page, 10, 80, 200, "Smart Study 0." + (page + 1), 11, 400, BLACK)))));
        }
        ListProcessor.processLists(pages, false);
        assertThat(pages).allSatisfy(page -> assertThat(page.get(0)).isNotInstanceOf(PDFList.class));
    }

    @Test
    void conclusionsUnderPlainPremisesAreNotHeadings() {
        SemanticParagraph premise = paragraph(0, 200, "Premise 1: The crossing is open until 6pm.", 10, 400, BLACK);
        SemanticParagraph conclusion = paragraph(0, 180, "Conclusion 2: We must set off now. [WRONG!]", 10, 700, BLACK);
        SemanticParagraph title = paragraph(0, 160, "Step 1: Preparing", 10, 700, BLACK);
        TextNodeStatistics statistics = new TextNodeStatistics();
        List<SemanticTextNode> nodes = List.of(premise, conclusion, title);
        nodes.forEach(statistics::addTextNode);
        assertThat(HeadingProcessor.isLabelledLine(conclusion, nodes, statistics)).isTrue();
        assertThat(HeadingProcessor.isLabelledLine(title, nodes, statistics)).isFalse();
        assertThat(HeadingProcessor.isLabelledLine(conclusion, List.of(conclusion, title), statistics)).isTrue();
        assertThat(HeadingProcessor.isLabelledLine(conclusion, List.of(conclusion), statistics)).isFalse();
    }

    private static SemanticParagraph paragraph(int page, double y, String text, double size, double weight, double[] colour) {
        SemanticParagraph paragraph = new SemanticParagraph();
        paragraph.add(new TextLine(chunk(page, 10, 300, y, text, size, weight, colour)));
        return paragraph;
    }

    private static SemanticHeading heading(int page, String text, double size, double[] colour) {
        // Headings at one place on a page are equal, whatever their text.
        double y = 500 - 20.0 * StaticLayoutContainers.getHeadings().size();
        SemanticHeading heading = new SemanticHeading(paragraph(page, y, text, size, 700, colour));
        StaticLayoutContainers.getHeadings().add(heading);
        return heading;
    }

    @Test
    void coloursOfOneSizeAreRankedByTheirUse() {
        List<List<IObject>> pages = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            pages.add(new ArrayList<>(List.of(
                heading(page, "CHAPTER TITLE", 14, PURPLE), paragraph(page, 400, BODY, 10, 400, BLACK),
                heading(page, "SECTION TITLE", 14, DARK), heading(page, "A subsection", 14, BLUE))));
        }
        HeadingProcessor.detectHeadingsLevels(pages);
        assertThat(pages).allSatisfy(page -> assertThat(levels(page)).containsExactly(1, 2, 3));
    }

    @Test
    void aColourForEachChapterSaysNothingAboutRank() {
        List<List<IObject>> pages = new ArrayList<>();
        double[][] colours = {PURPLE, BLUE};
        for (int page = 0; page < 2; page++) {
            List<IObject> contents = new ArrayList<>(List.of(paragraph(page, 600, BODY, 10, 400, BLACK)));
            for (int i = 0; i < 3; i++) {
                contents.add(heading(page, "Section " + i, 14, colours[page]));
            }
            pages.add(contents);
        }
        HeadingProcessor.detectHeadingsLevels(pages);
        assertThat(pages).allSatisfy(page -> assertThat(levels(page)).containsOnly(1));
    }

    @Test
    void pagesPrintedLargerKeepTheLevelsOfTheOthers() {
        List<List<IObject>> pages = new ArrayList<>();
        for (int page = 0; page < 5; page++) {
            double scale = page < 3 ? 1 : 1.5;
            pages.add(new ArrayList<>(List.of(
                paragraph(page, 600, BODY, 10 * scale, 400, BLACK),
                heading(page, "Section", 14 * scale, DARK), heading(page, "Box", 12 * scale, DARK))));
        }
        HeadingProcessor.detectHeadingsLevels(pages);
        assertThat(pages).allSatisfy(page -> assertThat(levels(page)).containsExactly(1, 2));
    }

    @Test
    void largerPagesWithSizesOfTheirOwnAreNotScaled() {
        List<List<IObject>> pages = new ArrayList<>();
        for (int page = 0; page < 5; page++) {
            boolean larger = page >= 3;
            pages.add(new ArrayList<>(List.of(
                paragraph(page, 600, BODY, larger ? 15 : 10, 400, BLACK),
                heading(page, "Section", larger ? 18 : 14, DARK), heading(page, "Box", 14, DARK))));
        }
        assertThat(HeadingStyles.pageScales(pages, StaticLayoutContainers.getHeadings())).isEmpty();
    }

    private static List<Integer> levels(List<IObject> page) {
        return page.stream().filter(object -> object instanceof SemanticHeading)
            .map(object -> ((SemanticHeading) object).getHeadingLevel()).collect(Collectors.toList());
    }
}
