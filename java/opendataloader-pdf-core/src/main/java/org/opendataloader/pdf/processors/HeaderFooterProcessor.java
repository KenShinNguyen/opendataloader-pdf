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
import org.verapdf.wcag.algorithms.entities.INode;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListInterval;
import org.verapdf.wcag.algorithms.entities.lists.ListIntervalsCollection;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemInfo;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemTextInfo;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ListLabelsUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.*;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Processor for detecting and extracting headers and footers from PDF documents.
 * Identifies repeating content at the top and bottom of pages.
 */
public class HeaderFooterProcessor {

    /**
     * Processes document contents to detect headers and footers.
     *
     * @param contents the document contents organized by page
     * @param isTagged whether the document is tagged
     */
    public static void processHeadersAndFooters(List<List<IObject>> contents, boolean isTagged) {
        DocumentProcessor.setIndexesForDocumentContents(contents);
        List<List<IObject>> sortedContents = new ArrayList<>();
        for (List<IObject> content : contents) {
            sortedContents.add(DocumentProcessor.sortPageContents(content));
        }
        List<List<IObject>> filteredSortedContents = new ArrayList<>();
        for (List<IObject> content : sortedContents) {
            filteredSortedContents.add(content.stream().filter(c -> !(c instanceof LineChunk) && !(c instanceof LineArtChunk)).collect(Collectors.toList()));
        }
        double bodyFontSize = getBodyFontSize(filteredSortedContents);
        List<SemanticHeaderOrFooter> footers = getHeadersOrFooters(filteredSortedContents, false, bodyFontSize);
        List<SemanticHeaderOrFooter> headers = getHeadersOrFooters(filteredSortedContents, true, bodyFontSize);
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            contents.set(pageNumber, updatePageContents(contents.get(pageNumber), headers.get(pageNumber), footers.get(pageNumber)));
        }
        if (!isTagged) {
            processHeadersOrFootersContents(footers);
            processHeadersOrFootersContents(headers);
        }
    }

    private static void processHeadersOrFootersContents(List<SemanticHeaderOrFooter> headersOrFooters) {
        for (SemanticHeaderOrFooter headerOrFooter : headersOrFooters) {
            if (headerOrFooter != null) {
                headerOrFooter.setContents(processHeaderOrFooterContent(headerOrFooter.getContents()));
            }
        }
    }

    private static List<IObject> updatePageContents(List<IObject> pageContents, SemanticHeaderOrFooter header, SemanticHeaderOrFooter footer) {
        SortedSet<Integer> headerAndFooterIndexes = new TreeSet<>();
        headerAndFooterIndexes.addAll(getHeaderOrFooterContentsIndexes(header));
        headerAndFooterIndexes.addAll(getHeaderOrFooterContentsIndexes(footer));
        if (headerAndFooterIndexes.isEmpty()) {
            return pageContents;
        }
        List<IObject> result = new ArrayList<>();
        if (header != null) {
            result.add(header);
        }
        Iterator<Integer> iterator = headerAndFooterIndexes.iterator();
        int nextHeaderOrFooterIndex = iterator.hasNext() ? iterator.next() : pageContents.size();
        for (int index = 0; index < pageContents.size(); index++) {
            if (index < nextHeaderOrFooterIndex) {
                result.add(pageContents.get(index));
            } else {
                nextHeaderOrFooterIndex = iterator.hasNext() ? iterator.next() : pageContents.size();
            }
        }
        if (footer != null) {
            result.add(footer);
        }
        return result;
    }

    private static Set<Integer> getHeaderOrFooterContentsIndexes(SemanticHeaderOrFooter header) {
        if (header == null) {
            return Collections.emptySet();
        }
        SortedSet<Integer> set = new TreeSet<>();
        for (IObject content : header.getContents()) {
            set.add(content.getIndex());
        }
        return set;
    }

    private static List<SemanticHeaderOrFooter> getHeadersOrFooters(List<List<IObject>> sortedContents,
                                                                    boolean isHeaderDetection, double bodyFontSize) {
        List<SemanticHeaderOrFooter> headersOrFooters = new ArrayList<>(sortedContents.size());
        List<Integer> numberOfHeaderOrFooterContentsForEachPage =
                getNumberOfHeaderOrFooterContentsForEachPage(sortedContents, isHeaderDetection, bodyFontSize);
        for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
            Integer currentIndex = numberOfHeaderOrFooterContentsForEachPage.get(pageNumber);
            if (currentIndex == 0) {
                headersOrFooters.add(null);
                continue;
            }
            List<IObject> pageContents = sortedContents.get(pageNumber);
            List<IObject> headerContents = filterHeaderOrFooterContents(isHeaderDetection ? pageContents.subList(0, currentIndex) :
                    pageContents.subList(pageContents.size() - currentIndex, pageContents.size()), pageNumber, isHeaderDetection);
            if (!isHeaderDetection && !headerContents.isEmpty()) {
                // A short numbered reference can look like a running page number.
                // A hanging continuation can also repeat verbatim on another page.
                int start = pageContents.size() - currentIndex;
                IObject previous = start > 0 ? pageContents.get(start - 1) : null;
                headerContents.removeIf(item -> isReferenceLine(item, previous, bodyFontSize));
            }
            if (headerContents.isEmpty()) {
                headersOrFooters.add(null);
                continue;
            }
            SemanticHeaderOrFooter semanticHeaderOrFooter = new SemanticHeaderOrFooter(isHeaderDetection ? SemanticType.HEADER : SemanticType.FOOTER);
            semanticHeaderOrFooter.addContents(headerContents);
            semanticHeaderOrFooter.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
            headersOrFooters.add(semanticHeaderOrFooter);
        }
        return headersOrFooters;
    }

    private static final Pattern REFERENCE =
            Pattern.compile("^\\s*\\d{1,3}[.)]?\\s+\\p{L}.*[.]\\s*$");

    static boolean isReferenceLine(IObject candidate, IObject previous, double bodySize) {
        if (!(candidate instanceof TextLine)) {
            return false;
        }
        TextLine line = (TextLine) candidate;
        if (line.getFontSize() >= bodySize * 0.95) {
            return false;
        }
        if (REFERENCE.matcher(line.getValue()).matches()) {
            return true;
        }
        if (!(previous instanceof TextLine) || !line.getValue().trim().endsWith(".")) {
            return false;
        }
        TextLine above = (TextLine) previous;
        double indent = line.getLeftX() - above.getLeftX();
        return indent > 0 && indent <= 3 * line.getFontSize()
                && Math.abs(above.getBottomY() - line.getTopY()) < line.getFontSize() * 0.5
                && Math.abs(above.getFontSize() - line.getFontSize()) < 0.1
                && above.getValue().matches("\\s*\\d{1,3}[.)]?\\s+.+");
    }

    private static List<IObject> processHeaderOrFooterContent(List<IObject> contents) {
        List<IObject> newContents = ParagraphProcessor.processParagraphs(contents);
        newContents = ListProcessor.processListsFromTextNodes(newContents);
        HeadingProcessor.processHeadings(newContents, false);
        DocumentProcessor.setIDs(newContents);
        CaptionProcessor.processCaptions(newContents);
        return newContents;
    }

    /**
     * Maximum vertical gap (in points) allowed between consecutive footer/header elements.
     * If a candidate element is farther than this from the previously accepted element,
     * it is not included in the header/footer region. This prevents body text that happens
     * to repeat across pages from being absorbed into the footer.
     */
    private static final double MAX_HEADER_FOOTER_GAP = 30.0;

    private static List<Integer> getNumberOfHeaderOrFooterContentsForEachPage(List<List<IObject>> sortedContents,
                                                                              boolean isHeaderDetection,
                                                                              double bodyFontSize) {
        List<Integer> numberOfHeaderOrFooterContentsForEachPage = new ArrayList<>(sortedContents.size());
        for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
            numberOfHeaderOrFooterContentsForEachPage.add(0);
        }
        int currentIndex = 0;
        while (true) {
            List<IObject> contents = new ArrayList<>(sortedContents.size());
            for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
                if (numberOfHeaderOrFooterContentsForEachPage.get(pageNumber) != currentIndex) {
                    contents.add(null);
                    continue;
                }
                List<IObject> pageContents = sortedContents.get(pageNumber);
                int index = isHeaderDetection ? currentIndex : pageContents.size() - 1 - currentIndex;
                if (index >= 0 && index < pageContents.size()) {
                    IObject candidate = pageContents.get(index);
                    if (currentIndex > 0 && !isAdjacentToExistingHeaderOrFooter(
                            pageContents, currentIndex, isHeaderDetection, candidate)) {
                        contents.add(null);
                    } else {
                        contents.add(candidate);
                    }
                } else {
                    contents.add(null);
                }
            }
            Set<Integer> newIndexes = getIndexesOfHeaderOrFootersContents(contents, bodyFontSize);
            if (newIndexes.isEmpty()) {
                break;
            }
            for (Integer newIndex : newIndexes) {
                numberOfHeaderOrFooterContentsForEachPage.set(newIndex, currentIndex + 1);
            }
            currentIndex++;
        }
        return numberOfHeaderOrFooterContentsForEachPage;
    }

    private static boolean isAdjacentToExistingHeaderOrFooter(
            List<IObject> pageContents, int currentIndex, boolean isHeaderDetection, IObject candidate) {
        int previousIndex = isHeaderDetection ? currentIndex - 1 : pageContents.size() - currentIndex;
        if (previousIndex < 0 || previousIndex >= pageContents.size()) {
            return true;
        }
        IObject previousElement = pageContents.get(previousIndex);
        double gap;
        if (isHeaderDetection) {
            gap = previousElement.getBottomY() - candidate.getTopY();
        } else {
            gap = candidate.getBottomY() - previousElement.getTopY();
        }
        return gap <= MAX_HEADER_FOOTER_GAP;
    }

    /**
     * Documents with at least this many pages only accept a header or footer that repeats
     * on at least {@link #MIN_REPEATS_IN_LONG_DOCUMENT} pages. A match between just two
     * pages of a long document is almost always body text that happens to repeat at the
     * page edge - in practice book footnotes: "5 Merriam-Webster's Collegiate Dictionary."
     * and "6 Merriam-Webster's Collegiate Dictionary." on consecutive pages look exactly
     * like a running page number, and a footnote's wrapped last line ("Management.") can
     * repeat verbatim two pages apart. A real running head or folio recurs on nearly every
     * page, so it always forms a longer chain.
     */
    private static final int MIN_PAGES_FOR_REPEAT_CHECK = 6;
    private static final int MIN_REPEATS_IN_LONG_DOCUMENT = 3;

    private static Set<Integer> getIndexesOfHeaderOrFootersContents(List<IObject> contents, double bodyFontSize) {
        int[] parent = new int[contents.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }
        Set<Integer> result = new HashSet<>(contents.size());
        for (int pageNumber = 0; pageNumber < contents.size() - 1; pageNumber++) {
            IObject currentObject = contents.get(pageNumber);
            IObject nextObject = contents.get(pageNumber + 1);
            if (currentObject != null && nextObject != null) {
                if (arePossibleHeadersOrFooters(currentObject, nextObject, 1, bodyFontSize)) {
                    result.add(pageNumber);
                    result.add(pageNumber + 1);
                    union(parent, pageNumber, pageNumber + 1);
                }
            }
        }
        //2-page style
        for (int pageNumber = 0; pageNumber < contents.size() - 2; pageNumber++) {
            IObject currentObject = contents.get(pageNumber);
            IObject nextObject = contents.get(pageNumber + 2);
            if (currentObject != null && nextObject != null) {
                if (arePossibleHeadersOrFooters(currentObject, nextObject, 2, bodyFontSize)) {
                    result.add(pageNumber);
                    result.add(pageNumber + 2);
                    union(parent, pageNumber, pageNumber + 2);
                }
            }
        }
        if (contents.size() >= MIN_PAGES_FOR_REPEAT_CHECK && !result.isEmpty()) {
            Map<Integer, Integer> componentSizes = new HashMap<>();
            for (Integer index : result) {
                componentSizes.merge(find(parent, index), 1, Integer::sum);
            }
            result.removeIf(index -> componentSizes.get(find(parent, index)) < MIN_REPEATS_IN_LONG_DOCUMENT
                    && !isBarePageNumber(contents.get(index)));
        }
        return result;
    }

    /** A folio on its own ("315", "xiv"): never body text, however rarely it repeats. */
    private static boolean isBarePageNumber(IObject object) {
        String value = null;
        if (object instanceof SemanticTextNode) {
            value = ((SemanticTextNode) object).getValue();
        } else if (object instanceof TextLine) {
            value = ((TextLine) object).getValue();
        }
        return value != null && value.trim().matches("\\d{1,4}|[ivxlcdm]{1,7}|[IVXLCDM]{1,7}");
    }

    private static int find(int[] parent, int index) {
        while (parent[index] != index) {
            parent[index] = parent[parent[index]];
            index = parent[index];
        }
        return index;
    }

    private static void union(int[] parent, int first, int second) {
        parent[find(parent, first)] = find(parent, second);
    }

    /**
     * Checks if a content object is a header or footer.
     *
     * @param content the content object to check
     * @return true if the content is a header or footer, false otherwise
     */
    public static boolean isHeaderOrFooter(IObject content) {
        if (content instanceof INode) {
            INode node = (INode) content;
            if (node.getSemanticType() == SemanticType.HEADER || node.getSemanticType() == SemanticType.FOOTER) {
                return true;
            }
        }
        return false;
    }

    private static List<IObject> filterHeaderOrFooterContents(List<IObject> contents, int pageNumber, boolean isHeaderDetection) {
        BoundingBox boundingBox = DocumentProcessor.getPageBoundingBox(pageNumber);
        if (boundingBox == null) {
            return contents;
        }
        List<IObject> result = new ArrayList<>();
        for (IObject content : contents) {
            if (isHeaderDetection) {
                if (content.getBottomY() < boundingBox.getHeight() * 2 / 3) {
                    continue;
                }
            } else {
                if (content.getTopY() > boundingBox.getHeight() / 3) {
                    continue;
                }
            }
            result.add(content);
        }
        return result;
    }

    private static boolean arePossibleHeadersOrFooters(IObject object1, IObject object2, int increment,
                                                       double bodyFontSize) {
        if (object1 instanceof SemanticTextNode && object2 instanceof SemanticTextNode) {
            SemanticTextNode textNode1 = (SemanticTextNode) object1;
            SemanticTextNode textNode2 = (SemanticTextNode) object2;
            if (!BoundingBox.areOverlapsBoundingBoxesExcludingPages(object1.getBoundingBox(), object2.getBoundingBox())) {
                return false;
            }
            if (!NodeUtils.areCloseNumbers(textNode1.getFontSize(), textNode2.getFontSize())) {
                return false;
            }
            if (Objects.equals(textNode1.getValue(), textNode2.getValue())) {
                return true;
            }
            // From here on the two texts differ and can only match as a
            // running number (a page number). Numbered headings and body text
            // that start each page — "Question 1"/"Question 2", "Step 3: ...",
            // "Chapter 4", "5. The committee..." — follow that pattern too,
            // and absorbing them as headers drops them from every output.
            if (!isPlausibleNumberedHeaderOrFooter(textNode1, bodyFontSize)
                    || !isPlausibleNumberedHeaderOrFooter(textNode2, bodyFontSize)) {
                return false;
            }
            List<SemanticTextNode> textNodes = new ArrayList<>(2);
            textNodes.add(textNode1);
            textNodes.add(textNode2);
            if (getHeadersOrFootersIntervals(textNodes, increment).size() == 1) {
                return true;
            }
        } else if (object1 instanceof TextLine && object2 instanceof TextLine) {
            TextLine line1 = (TextLine) object1;
            TextLine line2 = (TextLine) object2;
            SemanticTextNode textNode1 = new SemanticTextNode();
            textNode1.add(line1);
            SemanticTextNode textNode2 = new SemanticTextNode();
            textNode2.add(line2);
            return arePossibleHeadersOrFooters(textNode1, textNode2, increment, bodyFontSize);
        } else {
            if (BoundingBox.areSameBoundingBoxesExcludingPages(object1.getBoundingBox(), object2.getBoundingBox())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A running header or footer is set no larger than the body text, and it
     * is a label rather than a sentence. Lines larger than the body are
     * headings; a line of several words ending in a full stop is body text
     * (a numbered paragraph or footnote). Neither is accepted on a page-number-style match.
     */
    private static boolean isPlausibleNumberedHeaderOrFooter(SemanticTextNode textNode, double bodyFontSize) {
        if (bodyFontSize > 0 && textNode.getFontSize() > bodyFontSize * MAX_HEADER_FOOTER_FONT_SIZE_RATIO) {
            return false;
        }
        return !looksLikeSentence(textNode.getValue());
    }

    static boolean looksLikeSentence(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        // Only a full stop: running heads that repeat a chapter title are
        // often questions ("222 What role does culture play?").
        if (trimmed.charAt(trimmed.length() - 1) != '.') {
            return false;
        }
        return trimmed.split("\\s+").length >= MIN_SENTENCE_WORDS;
    }

    /**
     * Font size of the document's body text: the size covering the most
     * characters, which is robust to a few large headings or small footnotes.
     *
     * @return the body font size, or 0 when the document has no text lines
     */
    static double getBodyFontSize(List<List<IObject>> contents) {
        Map<Double, Integer> charactersBySize = new HashMap<>();
        for (List<IObject> pageContents : contents) {
            for (IObject content : pageContents) {
                if (content instanceof TextLine) {
                    TextLine line = (TextLine) content;
                    double size = Math.round(line.getFontSize() * 2) / 2.0;
                    charactersBySize.merge(size, line.getValue().length(), Integer::sum);
                }
            }
        }
        return charactersBySize.entrySet().stream()
                .max(Map.Entry.<Double, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .orElse(0.0);
    }

    /**
     * Headers and footers set larger than this multiple of the body font size
     * are treated as headings when they only match by a running number.
     */
    private static final double MAX_HEADER_FOOTER_FONT_SIZE_RATIO = 1.15;

    /**
     * Minimum word count for a line ending in sentence punctuation to be
     * read as body text rather than a running-header label.
     */
    private static final int MIN_SENTENCE_WORDS = 6;

    private static Set<ListInterval> getHeadersOrFootersIntervals(List<SemanticTextNode> textNodes, int increment) {
        List<ListItemTextInfo> textChildrenInfo = new ArrayList<>(textNodes.size());
        for (int i = 0; i < textNodes.size(); i++) {
            SemanticTextNode textNode = textNodes.get(i);
            TextLine line = textNode.getFirstNonSpaceLine();
            TextLine secondLine = textNode.getNonSpaceLine(1);
            textChildrenInfo.add(new ListItemTextInfo(i, textNode.getSemanticType(),
                    line, line.getValue().trim(), secondLine == null));
        }
        Set<ListInterval> intervals = getHeadersOfFooterIntervals(textChildrenInfo, increment);
        return intervals;
    }

    private static Set<ListInterval> getHeadersOfFooterIntervals(List<ListItemTextInfo> itemsInfo, int increment) {
        ListIntervalsCollection listIntervals = new ListIntervalsCollection();
        listIntervals.putAll((new AlfaLettersListLabelsDetectionAlgorithm1(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new AlfaLettersListLabelsDetectionAlgorithm2(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new KoreanLettersListLabelsDetectionAlgorithm(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new RomanNumbersListLabelsDetectionAlgorithm(increment)).getItemsIntervals(itemsInfo));
        ArabicNumbersListLabelsDetectionAlgorithm arabicNumbersListLabelsDetectionAlgorithm = new ArabicNumbersListLabelsDetectionAlgorithm(increment);
        arabicNumbersListLabelsDetectionAlgorithm.setHeaderOrFooterDetection(true);
        listIntervals.putAll((arabicNumbersListLabelsDetectionAlgorithm).getItemsIntervals(itemsInfo));
        ListIntervalsCollection correctIntervals = new ListIntervalsCollection(getEqualsItems(itemsInfo));
        for (ListInterval listInterval : listIntervals.getSet()) {
            List<String> labels = new LinkedList<>();
            for (ListItemInfo info : listInterval.getListItemsInfos()) {
                labels.add(((ListItemTextInfo) info).getListItem());
            }
            if (ListLabelsUtils.isListLabels(labels, increment)) {
                correctIntervals.put(listInterval);
            }
        }
        return correctIntervals.getSet();
    }

    private static Set<ListInterval> getEqualsItems(List<ListItemTextInfo> itemsInfo) {
        Set<ListInterval> listIntervals = new HashSet<>();
        String value = null;
        ListInterval interval = new ListInterval();
        for (ListItemTextInfo info : itemsInfo) {
            if (!Objects.equals(info.getListItem(), value)) {
                if (interval.getNumberOfListItems() > 1) {
                    listIntervals.add(interval);
                }
                value = info.getListItem();
                interval = new ListInterval();
            }
            interval.getListItemsInfos().add(info);
        }
        if (interval.getNumberOfListItems() > 1) {
            listIntervals.add(interval);
        }
        return listIntervals;
    }
}
