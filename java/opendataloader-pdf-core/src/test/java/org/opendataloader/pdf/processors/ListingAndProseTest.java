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
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.opendataloader.pdf.utils.TextNodeStatistics;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.maps.AccumulatedNodeMapper;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Contents and index pages, and ordinary sentences that look like list items or headings. */
class ListingAndProseTest {

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setKeepLineBreaks(false);
        StaticContainers.setAccumulatedNodeMapper(new AccumulatedNodeMapper());
        StaticLayoutContainers.setHeadings(new ArrayList<>());
    }

    private static TextChunk chunk(int page, double left, double right, double y, String text, double size, double weight) {
        return new TextChunk(new BoundingBox(page, left, y, right, y + size), text, "F" + weight,
            size, weight, 0, y, new double[]{0, 0, 0}, null, 0);
    }

    private static TextLine line(double left, double right, double y, String text) {
        return new TextLine(chunk(0, left, right, y, text, 10, 400));
    }

    private static TextLine bold(double left, double right, double y, String text) {
        return new TextLine(chunk(0, left, right, y, text, 10, 700));
    }

    private static TextLine mixed(double left, double middle, double right, double y, String first, double weight,
                                  String second, double secondWeight) {
        TextLine line = new TextLine(chunk(0, left, middle, y, first, 10, weight));
        line.add(chunk(0, middle, right, y, second, 10, secondWeight));
        return line;
    }

    private static List<String> paragraphs(TextLine... lines) {
        return ParagraphProcessor.processParagraphs(new ArrayList<>(List.of(lines))).stream()
            .map(object -> ((SemanticTextNode) object).getValue().replaceAll("\\s+", " ").trim())
            .collect(Collectors.toList());
    }

    private static SemanticParagraph paragraph(TextLine... lines) {
        SemanticParagraph paragraph = new SemanticParagraph();
        for (TextLine line : lines) {
            paragraph.add(line);
        }
        return paragraph;
    }

    private static TextNodeStatistics body() {
        TextNodeStatistics statistics = new TextNodeStatistics();
        statistics.addTextNode(paragraph(line(10, 400, 700,
            "Plain running text that says enough about the size of the body. ".repeat(5))));
        return statistics;
    }

    /** Lines of a listing under its title, each given as {@code left}, {@code pitch above}, text. */
    private static List<IObject> listing(String title, Object... lines) {
        List<IObject> page = new ArrayList<>();
        double y = 700;
        page.add(new TextLine(chunk(0, 50, 150, y, title, 16, 700)));
        for (int i = 0; i < lines.length; i += 3) {
            y -= (int) lines[i + 1];
            page.add(line((int) lines[i], (int) lines[i] + 200, y, (String) lines[i + 2]));
        }
        return page;
    }

    private static List<String> items(PDFList list, String indent) {
        List<String> result = new ArrayList<>();
        for (ListItem item : list.getListItems()) {
            result.add(indent + item.getLines().stream().map(TextLine::getValue).collect(Collectors.joining(" ")));
            for (IObject content : item.getContents()) {
                if (content instanceof PDFList) {
                    result.addAll(items((PDFList) content, indent + "-"));
                }
            }
        }
        return result;
    }

    @Test
    void contentsWithoutPageNumbersBecomeANestedList() {
        List<IObject> page = listing("CONTENTS",
            50, 30, "Preface", 50, 10, "Part I Growing vegetables", 70, 10, "1 Soil", 90, 10, "What is soil?",
            90, 10, "Testing soil and", 90, 10, "improving it", 90, 10, "Summary", 70, 10, "2 Water",
            90, 10, "Rain", 90, 10, "Summary");
        TitledListingProcessor.process(List.of(page));
        assertThat(page).hasSize(2);
        assertThat(items((PDFList) page.get(1), "")).containsExactly("Preface", "Part I Growing vegetables", "-1 Soil",
            "--What is soil?", "--Testing soil and improving it", "--Summary", "-2 Water", "--Rain", "--Summary");
    }

    @Test
    void anIndexKeepsItsSubEntriesAndWrappedPages() {
        List<IObject> page = listing("Index",
            50, 30, "Page numbers in italics refer to figures.", 50, 20, "apples 12-13, 154", 50, 20, "beans",
            70, 20, "climbing 14", 70, 20, "dwarf 15, 19", 50, 20, "carrots, orange and purple varieties of",
            50, 10, "162-163", 50, 20, "courgettes see marrows", 50, 20, "dill 7", 50, 20, "endive 9");
        TitledListingProcessor.process(List.of(page));
        assertThat(page).hasSize(3);
        assertThat(items((PDFList) page.get(2), "")).containsExactly("apples 12-13, 154", "beans", "-climbing 14",
            "-dwarf 15, 19", "carrots, orange and purple varieties of 162-163", "courgettes see marrows", "dill 7", "endive 9");
    }

    @Test
    void textUnderAnIndexTitleIsNotAListing() {
        List<Object> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            lines.addAll(List.of(50, 10, "The index of prices measures how much a basket of goods costs"));
        }
        List<IObject> page = listing("Index", lines.toArray());
        TitledListingProcessor.process(List.of(page));
        assertThat(page).hasSize(11);
    }

    @Test
    void numberedContentsKeepTheirNumbers() {
        List<Object> lines = new ArrayList<>();
        for (int i = 1; i < 10; i++) {
            lines.addAll(List.of(50, 10, i + ". Chapter about something " + 10 * i));
        }
        List<IObject> page = listing("Contents", lines.toArray());
        TitledListingProcessor.process(List.of(page));
        assertThat(page).hasSize(10);
    }

    @Test
    void sentencesThatStartWithSimilarWordsAreNotAList() {
        List<List<IObject>> pages = new ArrayList<>(List.of(
            new ArrayList<>(List.of(line(10, 400, 200, "as they have done for many years in this valley"))),
            new ArrayList<>(List.of(line(10, 400, 200, "at the end of the season, when it is cold")))));
        ListProcessor.processLists(pages, false);
        assertThat(pages).allSatisfy(page -> assertThat(page.get(0)).isInstanceOf(TextLine.class));

        pages = new ArrayList<>(List.of(new ArrayList<>(List.of(line(10, 400, 200, "Example (1) is a case of poor drainage"),
            line(10, 400, 160, "Example (2) is a case of too much sun")))));
        ListProcessor.processLists(pages, false);
        assertThat(pages.get(0)).allSatisfy(object -> assertThat(object).isInstanceOf(TextLine.class));
    }

    @Test
    void aBoldConclusionUnderABlankSpaceIsAParagraph() {
        assertThat(paragraphs(
            mixed(10, 60, 400, 200, "Premise 2:", 700, " it has not rained this week.", 400),
            bold(10, 200, 180, "Conclusion: the soil is dry."))).hasSize(2);
        assertThat(paragraphs(
            mixed(10, 100, 400, 200, "Linked premises:", 700, " only work when taken together", 400),
            mixed(10, 100, 400, 180, "Independent premises", 700, " each work without the others", 400))).hasSize(2);
    }

    @Test
    void aWideSpaceDividesParagraphsAfterAFullLine() {
        assertThat(paragraphs(
            line(10, 400, 200, "Gardeners disagree about this and there is"),
            line(10, 400, 190, "no end to what they say about watering"),
            line(10, 400, 170, "Imagine a dry summer in which nobody may"),
            line(10, 400, 160, "use a hose for several weeks"))).hasSize(2);
    }

    @Test
    void theEndOfABoldTermStaysInItsSentence() {
        assertThat(paragraphs(
            line(10, 400, 210, "Use different techniques in order to get the most from"),
            mixed(10, 300, 400, 200, "your garden: from digging and", 400, " deep", 700),
            bold(10, 60, 190, "watering."))).hasSize(1);
    }

    @Test
    void sentencesInTheTextAreNotHeadings() {
        SemanticParagraph partly = paragraph(mixed(10, 30, 300, 200, "We ", 400, "often overlook the weather.", 700));
        assertThat(HeadingProcessor.isPartlyBoldSentence(partly, body())).isFalse();
        partly = paragraph(mixed(10, 150, 300, 200, "We often overlook ", 400, "the weather.", 700));
        assertThat(HeadingProcessor.isPartlyBoldSentence(partly, body())).isTrue();

        SemanticParagraph above = paragraph(line(40, 200, 220, "It rains in June."));
        SemanticParagraph last = paragraph(bold(40, 200, 200, "So the soil is wet."));
        assertThat(HeadingProcessor.isEndOfIndentedBlock(last, above, paragraph(line(10, 400, 180, "This is wrong.")), body()))
            .isTrue();
        assertThat(HeadingProcessor.isEndOfIndentedBlock(last, above, paragraph(line(40, 400, 180, "This is wrong.")), body()))
            .isFalse();
    }

    @Test
    void aParagraphFromThePreviousPageIsNotACaption() {
        assertThat(CaptionProcessor.isCutProse(paragraph(line(10, 400, 200, "between one and ten, with five in the middle, as"),
            line(10, 200, 190, "the picture shows:")))).isTrue();
        assertThat(CaptionProcessor.isCutProse(paragraph(line(10, 200, 200, "a watering can")))).isFalse();
        assertThat(CaptionProcessor.isCutProse(paragraph(line(10, 400, 200, "Figure 2 shows the garden"),
            line(10, 200, 190, "in the summer.")))).isFalse();
    }

    @Test
    void theLowerEdgeOfALineFromThePreviousPageIsRemoved() {
        List<IObject> page = new ArrayList<>(List.of(line(10, 200, 700, "y g g g y g y"), line(10, 200, 680, "p q (y)")));
        TextLineProcessor.removeClippedDescenders(page);
        assertThat(page).hasSize(1);
        page = new ArrayList<>(List.of(line(10, 200, 700, "p, q"), line(10, 200, 680, "Text")));
        TextLineProcessor.removeClippedDescenders(page);
        assertThat(page).hasSize(2);
    }

    private static LineArtChunk shape(double left, double bottom, double right, double top) {
        return new LineArtChunk(new BoundingBox(0, left, bottom, right, top));
    }

    /** A page of one-line items 20 apart, each with a dot left of it. */
    private static List<IObject> bulleted(String... items) {
        List<IObject> page = new ArrayList<>();
        double y = 700;
        for (String item : items) {
            page.add(shape(40, y + 3, 44, y + 7));
            page.add(line(50, 250, y, item));
            y -= 20;
        }
        return page;
    }

    private static PDFList drawnList(List<IObject> page) {
        return page.stream().filter(PDFList.class::isInstance).map(PDFList.class::cast).findFirst().orElse(null);
    }

    @Test
    void drawnBulletsMakeAList() {
        List<IObject> page = bulleted("prepare the soil", "sow the seeds in", "water them");
        page.add(4, line(50, 120, 670, "straight rows"));
        page.add(shape(60, 643, 64, 647));
        page.add(line(70, 250, 640, "twice a day"));
        page.add(line(30, 400, 610, "Then wait for the first leaves to show."));
        List<List<IObject>> pages = new ArrayList<>(List.of(page));
        DrawnBulletProcessor.process(pages);
        assertThat(pages.get(0)).hasSize(2);
        assertThat(items(drawnList(pages.get(0)), "")).containsExactly("prepare the soil", "sow the seeds in straight rows",
            "water them", "-twice a day");
    }

    @Test
    void aFewShapesBesideTextAreNotBullets() {
        List<List<IObject>> pages = new ArrayList<>(List.of(bulleted("One line", "Another line")));
        DrawnBulletProcessor.process(pages);
        assertThat(pages.get(0)).hasSize(4);
        // ticks as high as the text, and rules
        List<IObject> page = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            page.add(shape(38, 700 - 20 * i, 48, 710 - 20 * i));
            page.add(shape(20, 704 - 20 * i, 48, 705 - 20 * i));
            page.add(line(50, 250, 700 - 20 * i, "Line " + i));
        }
        pages = new ArrayList<>(List.of(page));
        DrawnBulletProcessor.process(pages);
        assertThat(pages.get(0)).hasSize(12);
    }

    @Test
    void theFirstItemOfAPageCanLoseItsBullet() {
        List<IObject> first = bulleted("Dig.", "Sow.", "Water.");
        List<IObject> second = bulleted("Weed.", "Harvest.");
        second.remove(0);
        List<IObject> third = new ArrayList<>(List.of(line(50, 250, 700, "Rest."), line(30, 400, 660, "That is all.")));
        List<List<IObject>> pages = new ArrayList<>(List.of(first, second, third));
        DrawnBulletProcessor.process(pages);
        assertThat(items(drawnList(pages.get(1)), "")).containsExactly("Weed.", "Harvest.");
        assertThat(items(drawnList(pages.get(2)), "")).containsExactly("Rest.");
        assertThat(pages.get(2)).hasSize(2);
    }

    @Test
    void theEndOfAnItemOnTheNextPageIsNotAnItem() {
        List<IObject> first = bulleted("Dig.", "Sow.", "Water the bed in the morning or");
        List<IObject> second = bulleted("in the evening.", "Harvest.");
        second.remove(0);
        List<List<IObject>> pages = new ArrayList<>(List.of(first, second));
        DrawnBulletProcessor.process(pages);
        assertThat(items(drawnList(pages.get(1)), "")).containsExactly("Harvest.");
    }

    @Test
    void aBulletJoinedToAnUnderlineStillCounts() {
        List<IObject> page = bulleted("Dig.", "Sow.", "Water.");
        page.add(shape(40, 641, 80, 647));
        page.add(line(50, 250, 640, "Compost: food for plants."));
        List<List<IObject>> pages = new ArrayList<>(List.of(page));
        DrawnBulletProcessor.process(pages);
        assertThat(items(drawnList(pages.get(0)), "")).hasSize(4);
    }

    @Test
    void boldNumberedTermsStayParagraphs() {
        List<List<IObject>> pages = new ArrayList<>(List.of(new ArrayList<>(List.of(
            mixed(10, 60, 400, 200, "Premise 1:", 700, " it has not rained.", 400),
            mixed(10, 60, 400, 180, "Premise 2:", 700, " nobody watered the beds.", 400)))));
        ListProcessor.processLists(pages, false);
        assertThat(pages.get(0)).allSatisfy(object -> assertThat(object).isInstanceOf(TextLine.class));
    }

    @Test
    void numberedTitlesOfPassagesAreNotAList() {
        List<List<IObject>> pages = new ArrayList<>(List.of(new ArrayList<>(List.of(
            mixed(10, 90, 400, 200, "(1) Dig the bed:", 700, " roots need loose soil and air.", 400),
            mixed(10, 90, 400, 160, "(2) Sow the seeds:", 700, " a finger deep is enough.", 400)))));
        ListProcessor.processLists(pages, false);
        assertThat(pages.get(0)).allSatisfy(object -> assertThat(object).isInstanceOf(TextLine.class));
        pages = new ArrayList<>(List.of(new ArrayList<>(List.of(
            line(10, 400, 200, "(1) dig the bed"), line(10, 400, 190, "(2) sow the seeds")))));
        ListProcessor.processLists(pages, false);
        assertThat(pages.get(0).get(0)).isInstanceOf(PDFList.class);
    }

    @Test
    void aSpaceInsideAWebAddressIsClosed() {
        assertThat(GeneratorUtils.joinWebAddresses("at http://example.org/the-garden-ma nual. The term"))
            .isEqualTo("at http://example.org/the-garden-manual. The term");
        for (String text : List.of("see http://example.org/the-garden too.", "see www.example.org/a-garden, and", "a ma nual.")) {
            assertThat(GeneratorUtils.joinWebAddresses(text)).isEqualTo(text);
        }
    }

    @Test
    void aBoldConclusionStartsAParagraph() {
        assertThat(paragraphs(
            mixed(10, 60, 400, 200, "Premise 2:", 700, " there is no rain left (not B)", 400),
            mixed(10, 380, 400, 180, "Conclusion: the garden cannot grow this summer", 700, ".", 400))).hasSize(2);
    }

    @Test
    void labelsOfOneSeriesAreAllHeadings() {
        SemanticHeading heading = new SemanticHeading(paragraph(line(10, 90, 200, "Garden Tip 1.1")));
        StaticLayoutContainers.getHeadings().add(heading);
        List<IObject> page = new ArrayList<>(List.of(heading, paragraph(line(10, 90, 150, "Garden Tip 1.2")),
            paragraph(line(10, 90, 100, "Table 1.2")), paragraph(line(10, 400, 80, "Garden Tip 1.2 says to wait"))));
        HeadingStructureProcessor.promoteLabelSeries(List.of(page));
        assertThat(page.stream().map(SemanticHeading.class::isInstance)).containsExactly(true, true, false, false);
        assertThat(StaticLayoutContainers.getHeadings()).hasSize(2);
    }

    @Test
    void aWebAddressCutByALineBreakIsJoined() {
        assertThat(joined("online at www.example.org/papers/theory.p", "df; and in print")).endsWith("theory.pdf; and in print");
        assertThat(joined("see http://example.org/a_1974", ".pdf; and")).contains("a_1974.pdf;");
        assertThat(joined("see http://example.org/garden", "for more")).contains("garden for more");
        assertThat(joined("see http://example.org/garden", "today.")).contains("garden today.");
    }

    private static String joined(String line, String next) {
        return GeneratorUtils.getTextFromLines(List.of(line(10, 400, 200, line), line(10, 400, 190, next)), OutputType.TXT);
    }
}
