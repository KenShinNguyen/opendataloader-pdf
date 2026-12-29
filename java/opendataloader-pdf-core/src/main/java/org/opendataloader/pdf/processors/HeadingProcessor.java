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
import org.opendataloader.pdf.utils.BulletedParagraphUtils;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.HeadingHeuristics;
import org.opendataloader.pdf.utils.TextNodeStatistics;
import org.opendataloader.pdf.utils.TextNodeUtils;
import org.verapdf.wcag.algorithms.entities.INode;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.entities.text.TextStyle;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;

import java.util.*;

/**
 * Processor for detecting and classifying headings in PDF content.
 * Uses font size, weight, and position to identify potential headings.
 */
public class HeadingProcessor {
    private static final double HEADING_PROBABILITY = 0.75;
    private static final double BULLETED_HEADING_PROBABILITY = 0.1;

    /**
     * Font size and weight are floating point, and a heading set one notch larger than
     * the body is still clearly larger, so the comparison against the dominant style
     * only needs to absorb rounding noise.
     */
    private static final double FONT_SIZE_TOLERANCE = 0.05;
    private static final double FONT_WEIGHT_TOLERANCE = 1.0;

    /**
     * Fewest font-size samples a page needs before its dominant size is trusted for the
     * "styled like body text" comparison. Below this, the page's own statistics are as
     * likely to be a handful of footnotes as they are the body, so the comparison is
     * skipped and the sentence-shape check alone decides.
     */
    private static final long MIN_RELIABLE_FONT_SIZE_SAMPLES = 5;

    /** How many times the body size a node must be to count as display type. */
    private static final double DISPLAY_FONT_SIZE_RATIO = 1.5;
    private static final long MIN_DISPLAY_LETTERS = 2;
    /** A body-style page title stands at least this many font sizes above the text below it. */
    private static final double PAGE_TITLE_GAP_RATIO = 1.5;
    private static final double PAGE_TITLE_ALIGN_TOLERANCE = 2.0;
    private static final int PAGE_TITLE_MAX_WORDS = 8;
    /** Words this long or longer must be capitalised in a title ("vs.", "of" need not). */
    private static final int PAGE_TITLE_MIN_CAPITALIZED_LENGTH = 4;

    /** A gap between words wider than this many font sizes separates table cells. */
    private static final double TABLE_CELL_GAP_RATIO = 3.0;

    /**
     * Processes content to identify and mark headings.
     *
     * @param contents the list of content objects to process
     * @param isTableCell whether the content is inside a table cell
     */
    public static void processHeadings(List<IObject> contents, boolean isTableCell) {
        TextNodeStatistics textNodeStatistics = new TextNodeStatistics();
        List<SemanticTextNode> textNodes = new LinkedList<>();
        Map<SemanticTextNode, PDFList> textNodeToListMap = new HashMap<>();
        // the nodes that follow a table, by position in textNodes: their neighbour above
        // is the table, not the text node before it
        Map<Integer, TableBorder> afterTable = new HashMap<>();
        for (IObject content : contents) {
            if (content instanceof TableBorder && !((TableBorder) content).isTextBlock()) {
                afterTable.put(textNodes.size(), (TableBorder) content);
            }
            processContent(textNodes, content, textNodeStatistics, textNodeToListMap);
        }
        if (!isTableCell && textNodeStatistics.getFontSizeSampleCount() < MIN_RELIABLE_FONT_SIZE_SAMPLES) {
            addTableText(contents, textNodeStatistics);
            addListText(contents, textNodeStatistics);
        }

        int textNodesCount = textNodes.size();
        if (isTableCell && textNodesCount < 2) {
            return;
        }
        for (int index = 0; index < textNodesCount; index++) {
            SemanticTextNode textNode = textNodes.get(index);
            if (textNode.getSemanticType() == SemanticType.HEADING) {
                continue;
            }
            SemanticTextNode prevNode = index != 0 && !isBelowTable(textNode, afterTable.get(index))
                ? textNodes.get(index - 1) : null;
            SemanticTextNode nextNode = index + 1 < textNodesCount ? textNodes.get(index + 1) : null;
            // A table can dominate the page's font statistics. A long paragraph
            // below it is then scored as display text simply for being larger.
            if (isBelowTable(textNode, afterTable.get(index)) && textNode.getLinesNumber() >= 4
                    && textNode.getValue().trim().endsWith(".")) {
                continue;
            }
            double probability = NodeUtils.headingProbability(textNode, prevNode, nextNode, textNode);

            probability += textNodeStatistics.fontSizeRarityBoost(textNode);
            probability += textNodeStatistics.fontWeightRarityBoost(textNode);

            if (BulletedParagraphUtils.isBulletedParagraph(textNode)) {
                probability += BULLETED_HEADING_PROBABILITY;
            }
            if ((probability > HEADING_PROBABILITY || isDisplaySize(textNode, textNodeStatistics)
                    || isContentsTitle(textNode) || (index == 0 && isPageTitle(textNode, nextNode, textNodeStatistics)))
                && textNode.getSemanticType() != SemanticType.LIST
                && !isBodyText(textNode, textNodeStatistics) && !isSmallPrint(textNode, textNodeStatistics)
                && !isLongPlainText(textNode, textNodeStatistics) && !isDropCap(textNode, nextNode)
                && (hasLetters(textNode) || isDisplayNumber(textNode, textNodeStatistics))
                && !isTableRow(textNode) && !isFormField(textNode)
                && !(nextNode == null && isRunInTerm(textNode, textNodeStatistics))
                && !isLabelledLine(textNode, textNodes, textNodeStatistics)
                && !isPartlyBoldSentence(textNode, textNodeStatistics)
                && !isEndOfIndentedBlock(textNode, prevNode, nextNode, textNodeStatistics)) {
                textNode.setSemanticType(SemanticType.HEADING);
            }
            if (textNode.getSemanticType() == SemanticType.HEADING && textNode.getInitialSemanticType() == SemanticType.LIST) {
                PDFList list = textNodeToListMap.get(textNode);
                if (isNotHeadings(list)) {
                    continue;
                }
                int listIndex = contents.indexOf(list);
                contents.remove(listIndex);
                contents.addAll(listIndex, disassemblePDFList(list));
            }
        }
        setHeadings(contents);
    }

    /**
     * Whether the first node of a page is a title set in the body style: a single
     * title-case line, standing apart above a paragraph that starts at its left edge.
     * Without size or weight to go by, the page position, the wording and the gap
     * below are what make it a heading ("Print vs. Digital" above the section text).
     */
    static boolean isPageTitle(SemanticTextNode textNode, SemanticTextNode nextNode, TextNodeStatistics statistics) {
        if (nextNode == null || textNode.getLinesNumber() != 1 || nextNode.getLinesNumber() < 2
            || nextNode.getSemanticType() == SemanticType.HEADING) {
            return false;
        }
        double fontSize = textNode.getFontSize();
        double dominantFontSize = statistics.getDominantFontSize();
        if (fontSize <= 0.0 || fontSize + FONT_SIZE_TOLERANCE < dominantFontSize
            || fontSize + FONT_SIZE_TOLERANCE < nextNode.getFontSize()) {
            return false;
        }
        double gap = textNode.getBottomY() - nextNode.getTopY();
        if (gap < PAGE_TITLE_GAP_RATIO * fontSize
            || Math.abs(textNode.getLeftX() - nextNode.getLeftX()) > PAGE_TITLE_ALIGN_TOLERANCE) {
            return false;
        }
        return isTitleCase(textNode.getValue());
    }

    /** A short phrase whose longer words all start with a capital, ending without punctuation. */
    static boolean isTitleCase(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || !Character.isUpperCase(trimmed.codePointAt(0))
            || ".,;:!?".indexOf(trimmed.charAt(trimmed.length() - 1)) >= 0) {
            return false;
        }
        String[] words = trimmed.split("\\s+");
        if (words.length > PAGE_TITLE_MAX_WORDS) {
            return false;
        }
        int capitalized = 0;
        for (String word : words) {
            if (word.chars().anyMatch(Character::isDigit)) {
                return false;
            }
            if (word.length() >= PAGE_TITLE_MIN_CAPITALIZED_LENGTH) {
                if (!Character.isUpperCase(word.codePointAt(0))) {
                    return false;
                }
                capitalized++;
            }
        }
        return capitalized > 0;
    }

    /**
     * Whether a node stands clearly below the table before it (by at least its own font
     * size), so that the table, not the text before the table, is its neighbour above.
     * A label set over the table's bottom edge (a chart's category under its axis) is not.
     */
    private static boolean isBelowTable(SemanticTextNode textNode, TableBorder table) {
        return table != null && table.getBottomY() - textNode.getTopY() >= textNode.getFontSize();
    }

    /**
     * Whether a node is set so much larger than the body that it reads as a title
     * whatever the neighbourhood score says - the score leans on spacing to the nodes
     * around it, which on a poster-like page says little. Bare numbers (big statistics,
     * page numbers) carry no words and are left to the score.
     */
    static boolean isDisplaySize(SemanticTextNode textNode, TextNodeStatistics statistics) {
        if (statistics.getFontSizeSampleCount() < MIN_RELIABLE_FONT_SIZE_SAMPLES) {
            return false;
        }
        double dominantFontSize = statistics.getDominantFontSize();
        if (dominantFontSize <= 0.0 || textNode.getFontSize() < DISPLAY_FONT_SIZE_RATIO * dominantFontSize) {
            return false;
        }
        String value = textNode.getValue();
        return value != null && value.codePoints().filter(Character::isLetter).count() >= MIN_DISPLAY_LETTERS;
    }

    private static final java.util.regex.Pattern CONTENTS_TITLE = java.util.regex.Pattern.compile(
        "(?iu)\\s*(table\\s+of\\s+contents|contents|m\u1ee5c\\s+l\u1ee5c)\\s*:?\\s*");

    /**
     * Whether the node is the title of a table of contents. On a contents page the title
     * is often set in the same style as the entries below it, so style alone does not
     * set it apart; its wording does.
     */
    static boolean isContentsTitle(SemanticTextNode textNode) {
        String value = textNode.getValue();
        return value != null && CONTENTS_TITLE.matcher(value).matches();
    }

    /**
     * Whether the node has any letter. A heading names something; a bare figure
     * ("95.5", "11") set a little larger on a data page is a value, not a heading.
     */
    static boolean hasLetters(SemanticTextNode textNode) {
        String value = textNode.getValue();
        return value != null && value.codePoints().anyMatch(Character::isLetter);
    }

    /**
     * Whether a node without letters is a chapter number ("2") set as display type,
     * far larger than the body, rather than a figure in a chart or table.
     */
    static boolean isDisplayNumber(SemanticTextNode textNode, TextNodeStatistics statistics) {
        if (statistics.getFontSizeSampleCount() < MIN_RELIABLE_FONT_SIZE_SAMPLES) {
            return false;
        }
        double dominantFontSize = statistics.getDominantFontSize();
        return dominantFontSize > 0.0 && textNode.getFontSize() >= DISPLAY_FONT_SIZE_RATIO * dominantFontSize;
    }

    /**
     * Whether a line of the node has a gap of several font sizes between two words:
     * the cells of a borderless table row ("Service Stage    Function Name    Benefit"),
     * which the layout merged into one line. A heading is a run of words.
     */
    static boolean isTableRow(SemanticTextNode textNode) {
        for (org.verapdf.wcag.algorithms.entities.content.TextColumn column : textNode.getColumns()) {
            for (TextLine line : column.getLines()) {
                for (org.verapdf.wcag.algorithms.entities.content.TextChunk chunk : line.getTextChunks()) {
                    if (" ".equals(chunk.getValue())
                        && chunk.getTextEnd() - chunk.getTextStart() > TABLE_CELL_GAP_RATIO * line.getFontSize()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Whether a node scored as a heading is really a paragraph.
     *
     * <p>The veto needs both halves to agree. Text styled no larger and no bolder than
     * the body is not visually set apart on the page, and text shaped like a sentence is
     * not a label; either on its own is common in a real heading - a run-in heading is
     * body sized, and a heading can end in a full stop - but together they describe body
     * text that the score happened to like. A heading that is genuinely larger or bolder
     * than the body is never touched, whatever its wording.
     */
    static boolean isBodyText(SemanticTextNode textNode, TextNodeStatistics statistics) {
        if (statistics.getFontSizeSampleCount() < MIN_RELIABLE_FONT_SIZE_SAMPLES) {
            // Too few samples on this page to know what "styled like body text" even
            // means here; let the sentence-shape check decide on its own instead of
            // comparing against a size that is likely just a few footnotes.
            return HeadingHeuristics.looksLikeSentence(textNode.getValue());
        }
        double dominantFontSize = statistics.getDominantFontSize();
        if (dominantFontSize <= 0.0) {
            // Nothing to compare against: leave the score alone.
            return false;
        }
        if (textNode.getFontSize() > dominantFontSize + FONT_SIZE_TOLERANCE) {
            return false;
        }
        if (isBolderThanBody(textNode, statistics)) {
            return false;
        }
        return HeadingHeuristics.looksLikeSentence(textNode.getValue());
    }

    /** Text below this share of the body size is small print: notes, credits, captions, running feet. */
    private static final double SMALL_PRINT_RATIO = 0.92;
    /** A numbered note that is only a link, or a running foot such as "146 | Soil Erosion". */
    private static final java.util.regex.Pattern NOTE_OR_RUNNING_FOOT = java.util.regex.Pattern.compile(
        "\\s*\\d{1,4}\\s*(?:https?://|\\|\\s).*", java.util.regex.Pattern.DOTALL);
    private static final java.util.regex.Pattern CAPTION_LABEL = java.util.regex.Pattern.compile(
        "(?iu)\\s*(?:fig|figure|table|h\u00ecnh|b\u1ea3ng)\\.?\\s*\\d.*", java.util.regex.Pattern.DOTALL);

    /**
     * Whether the node is set smaller than the body and has nothing else that makes it a
     * heading: a foot-of-page note, a photo credit, the "Source:" line under a table. Such a
     * line stands alone, which the score takes for a title. A small line in a heavier weight
     * can be the title of a sidebar and is kept, except when it is the label of a figure.
     */
    static boolean isSmallPrint(SemanticTextNode textNode, TextNodeStatistics statistics) {
        String value = textNode.getValue();
        double dominantFontSize = statistics.getDominantFontSize();
        if (value == null || dominantFontSize <= 0.0
            || textNode.getFontSize() >= SMALL_PRINT_RATIO * dominantFontSize) {
            return false;
        }
        if (NOTE_OR_RUNNING_FOOT.matcher(value).matches()) {
            return true;
        }
        return statistics.getFontSizeSampleCount() >= MIN_RELIABLE_FONT_SIZE_SAMPLES
            && (!isBolderThanBody(textNode, statistics) || CAPTION_LABEL.matcher(value).matches());
    }

    /**
     * Whether the node is a paragraph of several lines that ends as a sentence, in the body
     * weight. Some books set the notes at the foot of the page larger than the body, so size
     * alone does not make such a paragraph a heading.
     */
    static boolean isLongPlainText(SemanticTextNode textNode, TextNodeStatistics statistics) {
        return textNode.getLinesNumber() >= LONG_TEXT_MIN_LINES && !isBolderThanBody(textNode, statistics)
            && HeadingHeuristics.isLongSentence(textNode.getValue());
    }

    private static final int LONG_TEXT_MIN_LINES = 3;

    private static final java.util.regex.Pattern SENTENCE = java.util.regex.Pattern.compile(
        "(?s).*(?:[.?!][\u201d\u2019\"')]*\\s*|\\p{Ll}[\u201d\u2019\"')]*\\. \\p{Lu}.*)");
    private static final double MIN_PLAIN_SHARE = 0.3;

    /**
     * Whether the node is a sentence no larger than the body with only some words in bold
     * ("We <b>overlook the significance</b> of those things ..."). A heading of that size
     * is bold throughout.
     */
    static boolean isPartlyBoldSentence(SemanticTextNode textNode, TextNodeStatistics statistics) {
        if (textNode.getValue() == null || textNode.getFontSize() > statistics.getDominantFontSize() + FONT_SIZE_TOLERANCE
            || !SENTENCE.matcher(textNode.getValue()).matches()) {
            return false;
        }
        double bold = 0;
        int lines = 0;
        for (org.verapdf.wcag.algorithms.entities.content.TextColumn column : textNode.getColumns()) {
            for (TextLine line : column.getLines()) {
                bold += ParagraphProcessor.boldShare(line);
                lines++;
            }
        }
        return bold > 0 && bold <= (1 - MIN_PLAIN_SHARE) * lines;
    }

    /**
     * Whether the node is the last sentence of a block set in from the text ("All As are
     * B." / "C is B." / "<b>Thus, C is also A.</b>"): it lines up with the sentence above and
     * the text below starts further left. A heading does not stand further in than its text.
     */
    static boolean isEndOfIndentedBlock(SemanticTextNode textNode, SemanticTextNode previous, SemanticTextNode next,
                                        TextNodeStatistics statistics) {
        return previous != null && next != null && textNode.getValue() != null && previous.getValue() != null
            && textNode.getFontSize() <= statistics.getDominantFontSize() + FONT_SIZE_TOLERANCE
            && textNode.getValue().trim().endsWith(".") && previous.getValue().trim().endsWith(".")
            && Math.abs(textNode.getLeftX() - previous.getLeftX()) <= 1
            && next.getLeftX() < textNode.getLeftX() - textNode.getFontSize();
    }

    /** A line to fill in ("Total score:_______ /50"). */
    static boolean isFormField(SemanticTextNode textNode) {
        String value = textNode.getValue();
        return value != null && value.contains("___");
    }

    /**
     * Whether the last text of a page is a term up to its colon ("Heuristic:"), no larger
     * than the body: the definition runs on overleaf. A heading is not left at the foot of
     * a page without the text it introduces.
     */
    private static boolean isRunInTerm(SemanticTextNode textNode, TextNodeStatistics statistics) {
        return textNode.getValue() != null && textNode.getValue().trim().endsWith(":")
            && textNode.getFontSize() <= statistics.getDominantFontSize() + FONT_SIZE_TOLERANCE;
    }

    /** "Conclusion: Therefore, B.", "Conclusion 2: We need to set off now. [WRONG!]". */
    private static final java.util.regex.Pattern LABELLED_SENTENCE = java.util.regex.Pattern.compile(
        "\\s*\\p{Lu}\\p{L}+(?:\\s?\\d{1,2})?:\\s.*\\p{L}.*[.?!][\u201d\u2019\"')]*(?:\\s*(?:\\[[^\\]]*]|\\([^)]*\\)))?\\s*",
        java.util.regex.Pattern.DOTALL);
    private static final java.util.regex.Pattern NUMBERED_LABEL = java.util.regex.Pattern.compile(
        "\\s*(\\p{Lu}\\p{L}+)\\s?\\d{1,2}:\\s.*", java.util.regex.Pattern.DOTALL);

    /**
     * Whether a bold line no larger than the body is one of the labelled steps of an
     * argument or a procedure: a label, a colon and a whole sentence ("Conclusion: ..."),
     * on a page where other labels of the kind ("Premise 1: ...") are set as plain text.
     */
    static boolean isLabelledLine(SemanticTextNode textNode, List<SemanticTextNode> textNodes,
                                  TextNodeStatistics statistics) {
        String value = textNode.getValue();
        if (value == null || textNode.getFontSize() > statistics.getDominantFontSize() + FONT_SIZE_TOLERANCE
            || !LABELLED_SENTENCE.matcher(value).matches()) {
            return false;
        }
        for (SemanticTextNode other : textNodes) {
            if (other != textNode && other.getValue() != null && NUMBERED_LABEL.matcher(other.getValue()).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBolderThanBody(SemanticTextNode textNode, TextNodeStatistics statistics) {
        double dominantFontWeight = statistics.getDominantFontWeight();
        return dominantFontWeight > 0.0
            && textNode.getFontWeight() > dominantFontWeight + FONT_WEIGHT_TOLERANCE;
    }

    /**
     * Whether {@code textNode} is really a drop cap - a single oversized letter opening a
     * paragraph - rather than a genuine heading the score above mistook it for.
     *
     * <p>{@link #isBodyText} cannot catch this case: it vetoes a heading score by
     * comparing font size against the page's dominant size, but a drop cap is
     * *supposed* to be dramatically larger than body text - that is the entire point of
     * one - so it reads exactly like a real heading on size and weight alone, the two
     * signals that veto relies on.
     *
     * <p>What actually tells them apart is what a drop cap is a letter *of*: it is
     * literally the paragraph's own first letter, rendered oversized and separated into
     * its own node by the layout. Most of the time the rest of that same word continues
     * in the very next node at ordinary size ("D" then "efine your terms!" - the
     * paragraph reads "Define your terms!", split across the two), and concatenating the
     * two spells a real word purely because that is what actually happened on the page; a
     * genuine heading's text does not coincidentally continue into the next paragraph's
     * opening letters this way. But a drop-capped letter can also already be a complete
     * one-letter word on its own - English has exactly two, "I" and "a" - with the next
     * node starting an unrelated word of its own ("I" then "really love Spencer's
     * Camaro...", not "I" + "really" concatenating into anything): that case is checked
     * for on its own too, since concatenation would wrongly fail it. Restricted to a
     * single-letter candidate (a real heading is essentially never reducible to one bare
     * letter) so this never second-guesses an ordinary short heading like "FAQ" or
     * "Part I".
     */
    private static boolean isDropCap(SemanticTextNode textNode, SemanticTextNode nextNode) {
        String letter = onlyLetters(textNode.getValue());
        if (letter.length() != 1) {
            return false;
        }
        if (GeneratorUtils.isEnglishWord(letter)) {
            return true;
        }
        if (nextNode == null) {
            return false;
        }
        String nextLetters = leadingLetters(nextNode.getValue());
        if (nextLetters.isEmpty()) {
            return false;
        }
        return GeneratorUtils.isEnglishWord(letter + nextLetters);
    }

    /** Every letter in {@code text}, punctuation and whitespace dropped - a drop cap's own quote marks included. */
    private static String onlyLetters(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder letters = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                letters.append(c);
            }
        }
        return letters.toString();
    }

    /** The run of letters starting {@code text}. */
    private static String leadingLetters(String text) {
        if (text == null) {
            return "";
        }
        int end = 0;
        while (end < text.length() && Character.isLetter(text.charAt(end))) {
            end++;
        }
        return text.substring(0, end);
    }

    private static List<IObject> disassemblePDFList(PDFList list) {
        List<IObject> contents = new LinkedList<>();
        for (ListItem item : list.getListItems()) {
            SemanticTextNode node = convertListItemToSemanticTextNode(item);
            node.setSemanticType(SemanticType.HEADING);
            contents.add(node);
            contents.addAll(item.getContents());
        }
        return contents;
    }

    private static SemanticTextNode convertListItemToSemanticTextNode(TextBlock textBlock) {
        SemanticTextNode semanticTextNode = new SemanticTextNode(SemanticType.LIST);
        for (TextLine line : textBlock.getLines()) {
            semanticTextNode.add(line);
        }
        return semanticTextNode;
    }

    private static List<SemanticTextNode> getTextNodesFromContents(List<IObject> contents) {
        List<SemanticTextNode> textNodes = new LinkedList<>();
        for (IObject content : contents) {
            if (content instanceof SemanticTextNode) {
                textNodes.add((SemanticTextNode) content);
            }
        }
        return textNodes;
    }

    /**
     * Adds the text of the page's tables to its statistics. Table text is never a page
     * heading, but on a page that is mostly a table (a slide: a title and a grid) it is
     * the body style; without it the title's own size is the most common one and the
     * title no longer stands out. Only used when the text outside tables is too little
     * to tell the body style on its own: elsewhere, small table text would make the
     * body paragraphs look large.
     */
    private static void addTableText(List<IObject> contents, TextNodeStatistics textNodeStatistics) {
        for (IObject content : contents) {
            if (!(content instanceof TableBorder) || ((TableBorder) content).isTextBlock()) {
                continue;
            }
            Set<TableBorderCell> seen = new HashSet<>();
            for (TableBorderRow row : ((TableBorder) content).getRows()) {
                for (TableBorderCell cell : row.getCells()) {
                    if (cell == null || !seen.add(cell)) {
                        continue;
                    }
                    for (SemanticTextNode cellTextNode : getTextNodesFromContents(cell.getContents())) {
                        if (!cellTextNode.isSpaceNode()) {
                            textNodeStatistics.addTextNode(cellTextNode);
                        }
                    }
                }
            }
        }
    }

    /**
     * Adds the list items after the first to the statistics, for the same reason: on a page
     * of endnotes, a title and one long list, the items are the body text.
     */
    private static void addListText(List<IObject> contents, TextNodeStatistics textNodeStatistics) {
        for (IObject content : contents) {
            if (content instanceof PDFList && !PlainListProcessor.isContentsList((PDFList) content)) {
                List<ListItem> items = ((PDFList) content).getListItems();
                for (ListItem item : items.subList(Math.min(1, items.size()), items.size())) {
                    if (item.getLinesNumber() > 0) {
                        textNodeStatistics.addTextNode(convertListItemToSemanticTextNode(item));
                    }
                }
            }
        }
    }

    private static void processContent(List<SemanticTextNode> textNodes, IObject content, TextNodeStatistics textNodeStatistics,
                                       Map<SemanticTextNode, PDFList> possibleHeadingsInList) {
        if (content instanceof SemanticTextNode) {
            SemanticTextNode textNode = (SemanticTextNode) content;
            if (!textNode.isSpaceNode()) {
                textNodes.add(textNode);
                textNodeStatistics.addTextNode(textNode);
            }
        } else if (content instanceof TableBorder && ((TableBorder) content).isTextBlock()) {
            TableBorder textBlock = (TableBorder) content;
            TableBorderCell cell = textBlock.getCell(0, 0);
            List<SemanticTextNode> cellTextNodes = getTextNodesFromContents(cell.getContents());
            if (cellTextNodes.size() == 1) {
                processContent(textNodes, cellTextNodes.get(0), textNodeStatistics, possibleHeadingsInList);
            }
        } else if (content instanceof PDFList) {
            PDFList list = (PDFList) content;
            if (PlainListProcessor.isContentsList(list)) {
                return;
            }
            ListItem listItem = list.getFirstListItem();
            SemanticTextNode textNode = convertListItemToSemanticTextNode(listItem);
            textNodes.add(textNode);
            textNodeStatistics.addTextNode(textNode);
            possibleHeadingsInList.put(textNode, list);
        }
    }

    private static boolean isNotHeadings(PDFList list) {
        for (int i = 0; i < list.getListItems().size() - 1; i++) {
            boolean onlyLineArtChunks = true;
            List<ListItem> listItems = list.getListItems();
            if (listItems.get(i).getContents().isEmpty()) {
                return true;
            }
            for (IObject item : listItems.get(i).getContents()) {
                if (!(item instanceof LineArtChunk)) {
                    onlyLineArtChunks = false;
                    break;
                }
            }
            if (onlyLineArtChunks) {
                return true;
            }
        }
        return false;
    }

    private static void setHeadings(List<IObject> contents) {
        for (int index = 0; index < contents.size(); index++) {
            IObject content = contents.get(index);
            if (content instanceof SemanticTextNode && ((INode) content).getSemanticType() == SemanticType.HEADING && !(content instanceof SemanticHeading)) {
                SemanticHeading heading = new SemanticHeading((SemanticTextNode) content);
                contents.set(index, heading);
                StaticLayoutContainers.getHeadings().add(heading);
            }
            if (content instanceof TableBorder) {
                TableBorder table = (TableBorder) content;
                if (table.isTextBlock()) {
                    List<IObject> textBlockContents = table.getCell(0, 0).getContents();
                    setHeadings(textBlockContents);
                }
            }
        }
    }

    /**
     * Detects and assigns heading levels based on text style.
     * Groups headings by text style and assigns levels from 1 upwards.
     */
    public static void detectHeadingsLevels() {
        detectHeadingsLevels(List.of());
    }

    /**
     * Same, with the pages at hand: pages printed at another scale are compared at the
     * scale of the rest of the book, and styles that differ only in colour are told apart
     * where their use on the page shows which one ranks higher. See {@link HeadingStyles}.
     */
    public static void detectHeadingsLevels(List<List<IObject>> contents) {
        SortedMap<TextStyle, Set<SemanticHeading>> map = new TreeMap<>();
        List<SemanticHeading> headings = StaticLayoutContainers.getHeadings();
        List<SemanticHeading> colorlessHeadings = new ArrayList<>();
        Map<Integer, Double> pageScales = HeadingStyles.pageScales(contents, headings);
        for (SemanticHeading heading : headings) {
            if (TextNodeUtils.getTextColorOrNull(heading) == null) {
                colorlessHeadings.add(heading);
                continue;
            }
            TextStyle textStyle = TextStyle.getTextStyle(heading);
            // TextStyle compares max sizes exactly. PDF transforms can
            // produce 11.9995 and 12.0002 for the same nominal 12 pt font.
            double scale = pageScales.getOrDefault(heading.getPageNumber(), 1.0);
            textStyle.setMaxFontSize(Math.round(textStyle.getMaxFontSize() / scale * 10) / 10.0);
            map.computeIfAbsent(textStyle, k -> new LinkedHashSet<>()).add(heading);
        }
        Set<IObject> pageOpeners = HeadingStyles.pageOpeners(contents);
        int level = 1;
        TextStyle previousTextStyle = null;
        for (Map.Entry<TextStyle, Set<SemanticHeading>> entry : map.entrySet()) {
            if (previousTextStyle != null && previousTextStyle.compareTo(entry.getKey()) != 0) {
                level++;
            }
            previousTextStyle = entry.getKey();
            List<Set<SemanticHeading>> ranks = HeadingStyles.rankByColour(entry.getValue(), pageOpeners);
            for (int rank = 0; rank < ranks.size(); rank++) {
                if (rank > 0) {
                    level++;
                }
                for (SemanticHeading heading : ranks.get(rank)) {
                    heading.setHeadingLevel(level);
                }
            }
        }
        // Headings without color info get level based on font size relative to existing levels
        for (SemanticHeading heading : colorlessHeadings) {
            heading.setHeadingLevel(findClosestLevel(heading, map));
        }
    }

    private static int findClosestLevel(SemanticHeading heading, SortedMap<TextStyle, Set<SemanticHeading>> map) {
        if (map.isEmpty()) {
            return 1;
        }
        double fontSize = heading.getFontSize();
        int bestLevel = 1;
        double bestDiff = Double.MAX_VALUE;
        int level = 1;
        TextStyle previousStyle = null;
        for (Map.Entry<TextStyle, Set<SemanticHeading>> entry : map.entrySet()) {
            if (previousStyle != null && previousStyle.compareTo(entry.getKey()) != 0) {
                level++;
            }
            previousStyle = entry.getKey();
            SemanticHeading representative = entry.getValue().iterator().next();
            double diff = Math.abs(representative.getFontSize() - fontSize);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestLevel = level;
            }
        }
        return bestLevel;
    }
}
