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

import org.opendataloader.pdf.utils.BulletedParagraphUtils;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.verapdf.as.ASAtom;
import org.verapdf.wcag.algorithms.entities.INode;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.*;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.enums.TextAlignment;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListInterval;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.lists.TextListInterval;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemInfo;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemTextInfo;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ChunksMergeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ListLabelsUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ListUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ListProcessor {

    private static final Logger LOGGER = Logger.getLogger(ListProcessor.class.getCanonicalName());

    private static final double LIST_ITEM_PROBABILITY = 0.7;
    private static final double LIST_ITEM_BASELINE_DIFFERENCE = 1.2;
    private static final double LIST_ITEM_X_INTERVAL_RATIO = 0.3;
    private static final double HEADING_FONT_SIZE_RATIO = 0.05;
    private static final Pattern ATTACHMENTS_PATTERN = Pattern.compile("^붙\\s*임\\s*(?=.)");
    private static final Pattern DOUBLE_PATTERN = Pattern.compile("\\d+\\.\\d+");

    /**
     * Maximum number of intervals to scan backward when matching a TextLine to an existing list.
     * Prevents O(n²) scaling on large documents. A higher value is safer but slower.
     */
    private static final int MAX_LIST_INTERVAL_LOOKBACK = 500;

    private static final Map<String, ASAtom> numberingStyleToListNumbering = new HashMap<>();
    private static final Map<ASAtom, String> listNumberingToNumberingStyle = new HashMap<>();

    static {
        numberingStyleToListNumbering.put(NumberingStyleNames.ENGLISH_LETTERS, ASAtom.ORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.ENGLISH_LETTERS_UPPER_CASE, ASAtom.UPPER_ALPHA);
        numberingStyleToListNumbering.put(NumberingStyleNames.ENGLISH_LETTERS_LOWER_CASE, ASAtom.LOWER_ALPHA);
        numberingStyleToListNumbering.put(NumberingStyleNames.ROMAN_NUMBERS_LOWER_CASE, ASAtom.LOWER_ROMAN);
        numberingStyleToListNumbering.put(NumberingStyleNames.ROMAN_NUMBERS, ASAtom.ORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.ROMAN_NUMBERS_UPPER_CASE, ASAtom.UPPER_ROMAN);
        numberingStyleToListNumbering.put(NumberingStyleNames.KOREAN_LETTERS, ASAtom.ORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.ARABIC_NUMBERS, ASAtom.DECIMAL);
        numberingStyleToListNumbering.put(NumberingStyleNames.CIRCLED_ARABIC_NUMBERS, ASAtom.ORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.UNORDERED,ASAtom.UNORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.UNKNOWN, ASAtom.NONE);
        numberingStyleToListNumbering.put(NumberingStyleNames.ORDERED, ASAtom.ORDERED);
        numberingStyleToListNumbering.put(NumberingStyleNames.DESCRIPTION, ASAtom.DESCRIPTION);

        listNumberingToNumberingStyle.put(ASAtom.UPPER_ALPHA, NumberingStyleNames.ENGLISH_LETTERS_UPPER_CASE);
        listNumberingToNumberingStyle.put(ASAtom.LOWER_ALPHA,  NumberingStyleNames.ENGLISH_LETTERS_LOWER_CASE);
        listNumberingToNumberingStyle.put(ASAtom.UPPER_ROMAN, NumberingStyleNames.ROMAN_NUMBERS_UPPER_CASE);
        listNumberingToNumberingStyle.put(ASAtom.LOWER_ROMAN, NumberingStyleNames.ROMAN_NUMBERS_LOWER_CASE);
        listNumberingToNumberingStyle.put(ASAtom.DECIMAL, NumberingStyleNames.ARABIC_NUMBERS);
        listNumberingToNumberingStyle.put(ASAtom.CIRCLE, NumberingStyleNames.UNORDERED);
        listNumberingToNumberingStyle.put(ASAtom.DISC, NumberingStyleNames.UNORDERED);
        listNumberingToNumberingStyle.put(ASAtom.SQUARE, NumberingStyleNames.UNORDERED);
        listNumberingToNumberingStyle.put(ASAtom.UNORDERED, NumberingStyleNames.UNORDERED);
        listNumberingToNumberingStyle.put(ASAtom.ORDERED, NumberingStyleNames.ORDERED);
        listNumberingToNumberingStyle.put(ASAtom.NONE, NumberingStyleNames.UNKNOWN);
        listNumberingToNumberingStyle.put(ASAtom.DESCRIPTION, NumberingStyleNames.DESCRIPTION);
    }

    public static ASAtom getListNumbering(String numberingStyle) {
        return numberingStyleToListNumbering.get(numberingStyle);
    }

    public static String getNumberingStyle(ASAtom listNumbering) {
        return listNumberingToNumberingStyle.get(listNumbering);
    }

    public static void processLists(List<List<IObject>> contents, boolean isTableCell) {
        List<TextListInterval> intervalsList = getTextLabelListIntervals(contents);
        for (TextListInterval interval : intervalsList) {
            if (isProseSeries(interval)) {
                continue;
            }
            for (ListItemTextInfo info : interval.getListItemsInfos()) {
                info.getListItemValue().setListLine(true);
            }
        }
        for (TextListInterval interval : intervalsList) {
//            if (interval.getNumberOfColumns() > 1/*== interval.getNumberOfListItems()*/) {//to fix bounding box for multi-column lists
//                continue;
//            }
            if (!isCorrectList(interval)) {//todo move to arabic number list recognition
                continue;
            }
            Integer currentPageNumber = interval.getListItemsInfos().get(0).getPageNumber();
            int index = 0;
            PDFList previousList = null;
            interval.setCommonSuffixLengthToAllInfos();
            for (int i = 0; i < interval.getNumberOfListItems(); i++) {
                ListItemInfo currentInfo = interval.getListItemsInfos().get(i);
                if (!Objects.equals(currentInfo.getPageNumber(), currentPageNumber)) {
                    PDFList list = calculateList(interval, index, i - 1, contents.get(isTableCell ? 0 : currentPageNumber));
                    for (ListItem listItem : list.getListItems()) {
                        listItem.setContents(processListItemContent(listItem.getContents()));
                    }
                    if (previousList != null) {
                        PDFList.setListConnected(previousList, list);
                    }
                    currentPageNumber = currentInfo.getPageNumber();
                    index = i;
                    previousList = list;
                }
            }
            PDFList list = calculateList(interval, index, interval.getNumberOfListItems() - 1, contents.get(isTableCell ? 0 : currentPageNumber));
            for (ListItem listItem : list.getListItems()) {
                listItem.setContents(processListItemContent(listItem.getContents()));
            }
            if (previousList != null) {
                PDFList.setListConnected(previousList, list);
            }
        }
        contents.replaceAll(DocumentProcessor::removeNullObjectsFromList);
    }

    private static List<IObject> processListItemContent(List<IObject> contents) {
        List<IObject> newContents = ParagraphProcessor.processParagraphs(contents);
        newContents = ListProcessor.processListsFromTextNodes(newContents);
        DocumentProcessor.setIDs(newContents);
        List<List<IObject>> contentsList = new ArrayList<>(1);
        contentsList.add(newContents);
        ListProcessor.checkNeighborLists(contentsList);
        newContents = contentsList.get(0);
        return newContents;
    }

    private static void processTextNodeListItemContent(List<IObject> contents) {
        DocumentProcessor.setIDs(contents);
    }

    private static List<TextListInterval> getTextLabelListIntervals(List<List<IObject>> contents) {
        List<TextListInterval> listIntervals = new ArrayList<>();
        TextLine previousLine = null;
        for (List<IObject> pageContents : contents) {
            for (int i = 0; i < pageContents.size(); i++) {
                IObject content = pageContents.get(i);
                if (!(content instanceof TextLine)) {
                    continue;
                }
                TextLine line = (TextLine) content;
                String value = line.getValue();
                if (value.isEmpty() || line.isHiddenText()) {
                    continue;
                }
                boolean isReference = BulletedParagraphUtils.startsWithReferenceNumber(previousLine, line);
                previousLine = line;
                if (isReference) {
                    continue;
                }
                ListItemTextInfo listItemTextInfo = createListItemTextInfo(i, line, value);
                processListItem(listIntervals, listItemTextInfo);
            }
        }
        LinkedHashSet<TextListInterval> intervalsList = new LinkedHashSet<>();
        for (TextListInterval interval : listIntervals) {
            if (interval != null && interval.getListItemsInfos().size() > 1) {
                intervalsList.add(interval);
            }
        }
        List<TextListInterval> result = new ArrayList<>(intervalsList);
        Collections.reverse(result);
        return result;
    }

    private static void processListItem(List<TextListInterval> listIntervals, ListItemTextInfo listItemTextInfo) {
        double maxXGap = getMaxXGap(listItemTextInfo.getListItemValue().getFontSize());
        boolean isSingle = true;
        boolean shouldHaveSameLeft = false;
        boolean shouldHaveSameLeftDifference = false;
        boolean isUnordered = true;
        Double previousLeftDifference = null;
        int minIndex = Math.max(0, listIntervals.size() - MAX_LIST_INTERVAL_LOOKBACK);
        for (int index = listIntervals.size() - 1; index >= minIndex; index--) {
            TextListInterval interval = listIntervals.get(index);
            ListItemTextInfo preivousListItemTextInfo = interval.getLastListItemInfo();
            if (Objects.equals(listItemTextInfo.getPageNumber(), preivousListItemTextInfo.getPageNumber()) &&
                listItemTextInfo.getListItemValue().getTopY() > preivousListItemTextInfo.getListItemValue().getTopY()) {
                break;
            }
            double leftDifference = listItemTextInfo.getListItemValue().getLeftX() -
                    preivousListItemTextInfo.getListItemValue().getLeftX();
            boolean haveSameLeft = NodeUtils.areCloseNumbers(leftDifference, 0, maxXGap);
            try {
                if (NodeUtils.areCloseNumbers(leftDifference, 0, 4 * maxXGap) &&
                        ListLabelsUtils.isTwoListItemsOfOneList(interval, listItemTextInfo,
                                !haveSameLeft, isUnordered)) {
                    listIntervals.add(interval);
                    isSingle = false;
                    break;
                }
            } catch (StringIndexOutOfBoundsException e) {
                // Malformed label cannot be matched; treat as new list (isSingle remains true)
                LOGGER.log(Level.WARNING, "Malformed list label, starting new list: " + listItemTextInfo.getListItemValue().getValue());
                break;
            }
            if (shouldHaveSameLeftDifference && !NodeUtils.areCloseNumbers(previousLeftDifference, leftDifference)) {
                break;
            }
            if (leftDifference > maxXGap) {
                isUnordered = false;
                shouldHaveSameLeftDifference = true;
            }
            previousLeftDifference = leftDifference;
            if (haveSameLeft) {
                shouldHaveSameLeft = true;
            } else if (shouldHaveSameLeft) {
                isUnordered = false;
//                break;
            }
            if (interval.getListItemsInfos().size() > 1 && haveSameLeft &&
                    !NumberingStyleNames.UNORDERED.equals(interval.getNumberingStyle())) {
                isUnordered = false;
            }
        }
        if (isSingle) {
            TextListInterval listInterval = new TextListInterval();
            listInterval.getListItemsInfos().add(listItemTextInfo);
            listIntervals.add(listInterval);
        }
    }

    private static ListItemTextInfo createListItemTextInfo(int i, TextLine line, String value) {
        Matcher matcher = ATTACHMENTS_PATTERN.matcher(value);
        if (matcher.find()) {
            int length = matcher.group().length();
            line = new TextLine(line);
            line.getBoundingBox().setLeftX(line.getSymbolStartCoordinate(length));
            value = value.substring(length);
        }
        return new ListItemTextInfo(i, SemanticType.PARAGRAPH,
                line, value, true);
    }

    private static PDFList calculateList(TextListInterval interval, int startIndex, int endIndex, List<IObject> pageContents) {
        PDFList list = new PDFList();
        list.setNumberingStyle(interval.getNumberingStyle());
        list.setCommonPrefix(interval.getCommonPrefix());
        boolean isListSet = false;
        for (int index = startIndex; index <= endIndex; index++) {
            ListItemTextInfo currentInfo = interval.getListItemsInfos().get(index);
            int nextIndex = index != endIndex ? interval.getListItemsInfos().get(index + 1).getIndex() : pageContents.size();
            ListItem listItem = new ListItem(new BoundingBox(), null);
            IObject object = pageContents.get(currentInfo.getIndex());
            if (object == null || object instanceof PDFList) {
                LOGGER.log(Level.INFO, "List item is connected with different lists");
                continue;
            }
            pageContents.set(currentInfo.getIndex(), isListSet ? null : list);
            isListSet = true;
            if (object instanceof SemanticTextNode) {
                SemanticTextNode textNode = (SemanticTextNode) object;
                for (TextLine textLine : textNode.getFirstColumn().getLines()) {
                    listItem.add(textLine);
                }
            } else {
                TextLine textLine = (TextLine) object;
                listItem.add(textLine);
            }
            if (index != endIndex) {
                addContentToListItem(nextIndex, currentInfo, pageContents, listItem);
            } else {
                addContentToLastPageListItem(nextIndex, currentInfo, pageContents, listItem);
            }
            listItem.setLabelLength(currentInfo.getLabelLength());
            list.add(listItem);
        }
        if (list.getListItems().isEmpty()) {
            LOGGER.log(Level.WARNING, "List is not added to contents");
        }
        return list;
    }

    private static void addContentToListItem(int nextIndex, ListItemInfo currentInfo, List<IObject> pageContents,
                                             ListItem listItem) {
        boolean isListItem = true;
        TextLine previousTextLine = null;
        for (int index = currentInfo.getIndex() + 1; index < nextIndex; index++) {
            IObject content = pageContents.get(index);
            if (content instanceof TextLine) {
                TextLine currentTextLine = (TextLine) content;
                if (previousTextLine != null) {
                    if (isListItem && isListItemLine(listItem, previousTextLine, currentTextLine)) {
                        listItem.add(previousTextLine);
                    } else {
                        isListItem = false;
                        listItem.getContents().add(previousTextLine);
                    }
                }
                previousTextLine = currentTextLine;
            } else if (content != null) {
                if (previousTextLine != null) {
                    if (isListItem && isListItemLine(listItem, previousTextLine, null)) {
                        listItem.add(previousTextLine);
                    } else {
                        isListItem = false;
                        listItem.getContents().add(previousTextLine);
                    }
                    previousTextLine = null;
                }
                listItem.getContents().add(content);
            }
            pageContents.set(index, null);
        }
        if (previousTextLine != null) {
            if (isListItem && isListItemLine(listItem, previousTextLine, null)) {
                listItem.add(previousTextLine);
            } else {
                listItem.getContents().add(previousTextLine);
            }
        }
    }

    private static void addContentToLastPageListItem(int nextIndex, ListItemInfo currentInfo, List<IObject> pageContents,
                                                     ListItem listItem) {
        TextLine previousTextLine = null;
        Integer previousIndex = null;
        for (int index = currentInfo.getIndex() + 1; index < nextIndex; index++) {
            IObject content = pageContents.get(index);
            if (!(content instanceof TextLine)) {
                continue;
            }
            TextLine nextLine = (TextLine) content;
            if (previousTextLine != null) {
                if (isListItemLine(listItem, previousTextLine, nextLine)) {
                    listItem.add(previousTextLine);
                    pageContents.set(previousIndex, null);
                } else {
                    previousTextLine = null;
                    break;
                }
            }
            previousTextLine = nextLine;
            previousIndex = index;
        }
        if (previousTextLine != null) {
            if (isListItemLine(listItem, previousTextLine, null)) {
                listItem.add(previousTextLine);
                pageContents.set(previousIndex, null);
            }
        }
    }

    private static final Pattern NUMBERED_STEP = Pattern.compile("^\\s*\\p{Lu}\\p{L}+\\s?\\d{1,2}:");
    private static final Pattern STEP = Pattern.compile("^\\s*\\p{Lu}\\p{L}+(?:\\s?\\d{1,2})?:\\s");

    private static boolean isListItemLine(ListItem listItem, TextLine currentLine, TextLine nextLine) {
        TextLine listLine = listItem.getLastLine();
        if (ChunksMergeUtils.mergeLeadingProbability(listLine, currentLine) < LIST_ITEM_PROBABILITY) {
            return false;
        }
        if (nextLine != null) {
            if (Math.abs(listLine.getBaseLine() - currentLine.getBaseLine()) >
                    LIST_ITEM_BASELINE_DIFFERENCE * Math.abs(currentLine.getBaseLine() - nextLine.getBaseLine())) {
                return false;
            }
        }
        if (listItem.getLinesNumber() > 1) {
            TextAlignment alignment = ChunksMergeUtils.getAlignment(listLine, currentLine);
            if (alignment != TextAlignment.JUSTIFY && alignment != TextAlignment.LEFT) {
                return false;
            }
        } else {
            if (listLine.getFontSize() > currentLine.getFontSize() * (1 + HEADING_FONT_SIZE_RATIO)) {
                // A one-line item set larger than the line below it is a lettered or
                // numbered heading ("A Contributions") over its first body line, not an
                // item wrapping onto a second line.
                return false;
            }
            double maxXGap = getMaxXGap(listLine.getFontSize());
            if (currentLine.getLeftX() < listLine.getLeftX() - maxXGap) {
                return false;
            }
        }
        if (BulletedParagraphUtils.isLabeledLine(listLine, currentLine)) {
            return false;
        }
        if (currentLine.isListLine()) {
            return false;
        }
        // "Conclusion: ..." under "Premise 2: ..." is the next step, not more of this one.
        return !(NUMBERED_STEP.matcher(listItem.getFirstLine().getValue()).find()
                && STEP.matcher(currentLine.getValue()).find());
    }

    private static double getMaxXGap(double fontSize) {
        return fontSize * LIST_ITEM_X_INTERVAL_RATIO;
    }

    public static List<IObject> processListsFromTextNodes(List<IObject> contents) {
        List<SemanticTextNode> textNodes = new ArrayList<>();
        List<Integer> textNodesIndexes = new ArrayList<>();
        for (int index = 0; index < contents.size(); index++) {
            IObject content = contents.get(index);
            if (content instanceof SemanticTextNode) {
                textNodes.add((SemanticTextNode) content);
                textNodesIndexes.add(index);
            }
        }
        List<ListItemTextInfo> textChildrenInfo = calculateTextChildrenInfo(textNodes);
        List<INode> nodes = new LinkedList<>(textNodes);
        Set<ListInterval> intervals = ListUtils.getChildrenListIntervals(ListLabelsUtils.getListItemsIntervals(textChildrenInfo), nodes);
        for (ListInterval interval : intervals) {
            updateListInterval(interval, textNodesIndexes);
            TextListInterval textListInterval = new TextListInterval(interval);
            if (!isCorrectList(textListInterval)) {
                continue;
            }
            textListInterval.setCommonSuffixLengthToAllInfos();
            PDFList list = calculateList(textListInterval, 0, interval.getNumberOfListItems() - 1, contents);
            for (ListItem listItem : list.getListItems()) {
                processTextNodeListItemContent(listItem.getContents());
            }
        }
        return DocumentProcessor.removeNullObjectsFromList(contents);
    }

    private static List<ListItemTextInfo> calculateTextChildrenInfo(List<SemanticTextNode> textNodes) {
        List<ListItemTextInfo> textChildrenInfo = new ArrayList<>(textNodes.size());
        TextLine previousLine = null;
        for (int i = 0; i < textNodes.size(); i++) {
            SemanticTextNode textNode = textNodes.get(i);
            if (textNode.isSpaceNode() || textNode.isEmpty()) {
                continue;
            }
            TextLine line = textNode.getFirstNonSpaceLine();
            boolean isReference = BulletedParagraphUtils.startsWithReferenceNumber(previousLine, line);
            previousLine = textNode.getLastLine();
            if (isReference) {
                continue;
            }
            TextLine secondLine = textNode.getNonSpaceLine(1);
            textChildrenInfo.add(new ListItemTextInfo(i, textNode.getSemanticType(),
                    line, line.getValue(), secondLine == null));
        }
        return textChildrenInfo;
    }

    private static void updateListInterval(ListInterval interval, List<Integer> textNodesIndexes) {
        for (ListItemInfo itemInfo : interval.getListItemsInfos()) {
            itemInfo.setIndex(textNodesIndexes.get(itemInfo.getIndex()));
        }
    }

    private static boolean isCorrectList(TextListInterval interval) {//move inside arabic numeration detection
        return !isDoubles(interval) && !isTitleSeries(interval) && !isProseSeries(interval);
    }

    /** A box or chapter title that ends in its number: "Smart Study 0.2", "CHAPTER 9". */
    private static final Pattern NUMBERED_TITLE = Pattern.compile("\\p{Lu}\\p{L}+(?: \\p{L}+){0,3} \\d{1,3}(?:\\.\\d{1,3})?");

    /**
     * Whether the items are the numbered titles of boxes or chapters spread over the book,
     * at most one to a page on average, rather than the items of a list. The text in
     * between is the text of each box, not of a list item.
     */
    private static boolean isTitleSeries(TextListInterval interval) {
        Set<Integer> pages = new HashSet<>();
        for (ListItemTextInfo info : interval.getListItemsInfos()) {
            if (info == null || !NUMBERED_TITLE.matcher(info.getListItemValue().getValue().trim()).matches()) {
                return false;
            }
            pages.add(info.getPageNumber());
        }
        return pages.size() > 1 && 2 * pages.size() > interval.getNumberOfListItems();
    }

    /** "as", "at": two words that would also be the 45th and 46th letter label. */
    private static final Pattern WORD_LABEL = Pattern.compile("(\\p{L}{2,})\\s+\\S.*", Pattern.DOTALL);
    /** "Example (1) is a case of ...", "Statement (1) – that I should ...": prose about a numbered example. */
    private static final Pattern NUMBERED_SUBJECT = Pattern.compile(
        "\\p{Lu}\\p{Ll}+ \\(\\d{1,2}\\) (?:[–—-] )?\\p{Ll}.*", Pattern.DOTALL);

    /**
     * Whether the labels are the first words of ordinary sentences. Such lines can be pages
     * apart, and each one cut the paragraph it stands in.
     */
    private static boolean isProseSeries(TextListInterval interval) {
        if (isNumberedTitleSeries(interval)) {
            return true;
        }
        Set<String> words = new HashSet<>();
        int numbered = 0;
        for (ListItemTextInfo info : interval.getListItemsInfos()) {
            String value = info.getListItemValue().getValue().trim();
            Matcher word = WORD_LABEL.matcher(value);
            boolean isWord = NumberingStyleNames.ENGLISH_LETTERS.equals(interval.getNumberingStyle())
                && word.matches() && GeneratorUtils.isEnglishWord(word.group(1).toLowerCase(Locale.ROOT));
            if (NUMBERED_SUBJECT.matcher(value).matches() || isBoldNumberedTerm(info.getListItemValue(), value)) {
                numbered++;
            } else if (isWord) {
                words.add(word.group(1).toLowerCase(Locale.ROOT));
            } else {
                return false;
            }
        }
        // "Company A", "Company B" repeat the word and count with the letter after it.
        return numbered > 0 || words.size() == interval.getNumberOfListItems();
    }

    private static final Pattern NUMBER_IN_BRACKETS = Pattern.compile("^\\s*\\(\\d{1,2}\\)\\s");

    /** "<b>(1) Dig the bed:</b> first ...": passages with a numbered title, which a bullet would only double. */
    private static boolean isNumberedTitleSeries(TextListInterval interval) {
        int titles = 0;
        for (ListItemTextInfo info : interval.getListItemsInfos()) {
            if (!NUMBER_IN_BRACKETS.matcher(info.getListItemValue().getValue()).find()) {
                return false;
            }
            titles += ParagraphProcessor.startsWithBoldLabel(info.getListItemValue()) ? 1 : 0;
        }
        // The title can fill its first line, or its number can be set in plain weight.
        return titles > 0 && 2 * titles >= interval.getNumberOfListItems();
    }

    /** "<b>Premise 1:</b> all fish ...": its own bold label, which a bullet would only double. */
    private static boolean isBoldNumberedTerm(TextLine line, String value) {
        return NUMBERED_STEP.matcher(value).find() && ParagraphProcessor.startsBold(line);
    }

    private static boolean isDoubles(TextListInterval interval) {
        for (ListItemTextInfo listItemTextInfo : interval.getListItemsInfos()) {
            if (listItemTextInfo != null) {
                if (!DOUBLE_PATTERN.matcher(listItemTextInfo.getListItemValue().getValue()).matches()) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    public static void checkNeighborLists(List<List<IObject>> contents) {
        PDFList previousList = null;
        SemanticTextNode middleContent = null;
        for (List<IObject> pageContents : contents) {
            DocumentProcessor.setIndexesForContentsList(pageContents);
            for (IObject content : pageContents) {
                if (content instanceof PDFList) {
                    PDFList currentList = (PDFList) content;
                    if (previousList != null) {
                        if (previousList.getNextList() == null && currentList.getPreviousList() == null) {
                            if (isNeighborLists(previousList, currentList, middleContent)) {
                                if (middleContent != null) {
                                    addMiddleContentToList(previousList, currentList, middleContent, pageContents);
                                }
                                if (Objects.equals(previousList.getPageNumber(), currentList.getPageNumber()) &&
                                        BoundingBox.areHorizontalOverlapping(previousList.getBoundingBox(), currentList.getBoundingBox())) {
                                    previousList.add(currentList);
                                    pageContents.set(currentList.getIndex(), null);
                                    currentList = null;
                                } else {
                                    PDFList.setListConnected(previousList, currentList);
                                }
                            }
                        } else if (Objects.equals(previousList.getNextListId(), currentList.getRecognizedStructureId())) {
                            if (middleContent != null && isMiddleContentPartOfList(previousList, middleContent, currentList)) {
                                addMiddleContentToList(previousList, currentList, middleContent, pageContents);
                            }
                        }
                    }
                    if (currentList != null) {
                        previousList = currentList;
                    }
                    middleContent = null;
                } else {
                    if (!HeaderFooterProcessor.isHeaderOrFooter(content) &&
                            !(content instanceof LineChunk) && !(content instanceof LineArtChunk) &&
                            !(content instanceof ImageChunk)) {
                        if (middleContent == null && content instanceof SemanticTextNode) {
                            middleContent = (SemanticTextNode) content;
                        } else {
                            middleContent = null;
                            previousList = null;
                        }
                    }
                }
            }
        }
        contents.replaceAll(DocumentProcessor::removeNullObjectsFromList);
    }

    private static void addMiddleContentToList(PDFList previousList, PDFList currentList, SemanticTextNode middleContent, List<IObject> pageContents) {
        ListItem lastListItem = previousList.getLastListItem();
        if (Objects.equals(lastListItem.getPageNumber(), middleContent.getPageNumber()) &&
                BoundingBox.areHorizontalOverlapping(lastListItem.getBoundingBox(), middleContent.getBoundingBox())) {
            for (TextColumn textColumn : middleContent.getColumns()) {
                lastListItem.add(textColumn.getLines());
            }
            previousList.getBoundingBox().union(middleContent.getBoundingBox());
            pageContents.set(middleContent.getIndex(), null);
        } else {
            if (middleContent.getTopY() > currentList.getTopY()) {
                addFirstLBodyToList(currentList, middleContent);
                pageContents.set(middleContent.getIndex(), null);
            }
        }
    }

    private static void addFirstLBodyToList(PDFList currentList, SemanticTextNode middleContent) {
        ListItem listItem = new ListItem(new BoundingBox(), middleContent.getRecognizedStructureId());
        for (TextColumn textColumn : middleContent.getColumns()) {
            listItem.add(textColumn.getLines());
        }
        currentList.add(0, listItem);
    }

    public static boolean isNeighborLists(PDFList previousList, PDFList currentList, SemanticTextNode middleContent) {
        List<ListItemTextInfo> textChildrenInfo = getTextChildrenInfosForNeighborLists(previousList, currentList);
        Set<ListInterval> listIntervals = ListLabelsUtils.getListItemsIntervals(textChildrenInfo);
        if (listIntervals.size() != 1) {
            return false;
        }
        ListInterval interval = listIntervals.iterator().next();
        if (interval.getNumberOfListItems() != textChildrenInfo.size()) {
            return false;
        }
        if (middleContent != null && !isMiddleContentPartOfList(previousList, middleContent, currentList)) {
            return false;
        }
        return true;
    }

    private static boolean isMiddleContentPartOfList(PDFList previousList, SemanticTextNode middleContent, PDFList currentList) {
        if (middleContent instanceof SemanticHeading) {
            // The title of the next group of endnotes, above a list numbered on from the last one.
            return false;
        }
        if (middleContent.getLeftX() < currentList.getLeftX()) {
            return false;
        }
        if (!Objects.equals(middleContent.getPageNumber(), currentList.getPageNumber())) {
            return false;
        }
        for (ListItem listItem : currentList.getListItems()) {
            if (listItem.getLinesNumber() > 1) {
                double xInterval = getMaxXGap(Math.max(listItem.getFontSize(), middleContent.getFontSize()));
                if (!NodeUtils.areCloseNumbers(listItem.getSecondLine().getLeftX(), middleContent.getLeftX(), xInterval)) {
                    return false;
                }
                break;
            }
        }
        return true;
    }

    private static List<ListItemTextInfo> getTextChildrenInfosForNeighborLists(PDFList previousList, PDFList currentList) {
        List<ListItemTextInfo> textChildrenInfo = new ArrayList<>(4);
        if (previousList.getNumberOfListItems() > 1) {
            textChildrenInfo.add(createListItemTextInfoFromListItem(0, previousList.getPenultListItem()));
        }
        textChildrenInfo.add(createListItemTextInfoFromListItem(1, previousList.getLastListItem()));
        textChildrenInfo.add(createListItemTextInfoFromListItem(2, currentList.getFirstListItem()));
        if (currentList.getNumberOfListItems() > 1) {
            textChildrenInfo.add(createListItemTextInfoFromListItem(3, currentList.getSecondListItem()));
        }
        return textChildrenInfo;
    }

    private static ListItemTextInfo createListItemTextInfoFromListItem(int index, ListItem listItem) {
        TextLine line = listItem.getFirstLine();
        return new ListItemTextInfo(index, SemanticType.LIST_ITEM, line, line.getValue(), listItem.getLinesNumber() == 1);
    }
}
