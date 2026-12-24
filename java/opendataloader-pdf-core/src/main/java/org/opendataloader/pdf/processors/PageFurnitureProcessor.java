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
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Catches page furniture that appears on too few pages for the repeats-across-pages test in
 * {@link HeaderFooterProcessor} to see it, and that otherwise lands in the body text:
 * <ul>
 *   <li>the DOI and folio printed at the foot of each chapter's first page
 *   ("DOI: 10.4324/9781003437499-3 7"), which also came out as a one-item list;</li>
 *   <li>a lone page number ("41");</li>
 *   <li>a running head that repeats a heading of the document followed or preceded by a
 *   page number ("Summary and questions 43", "Introduction 3", "Preface xv").</li>
 * </ul>
 * Only single-line elements inside the top or bottom margin band of the page qualify.
 */
public final class PageFurnitureProcessor {

    /** Share of the page height, from the top and from the bottom, treated as margin. */
    private static final double MARGIN_BAND = 0.15;
    private static final Pattern DOI_LINE = Pattern.compile(
            "(?i)(?:doi:?\\s*)?10\\.\\d{4,9}/\\S+(?:\\s+\\d{1,4})?");
    /** Front matter is numbered in lower-case Roman numerals ("Preface xv", "viii Contents"). */
    private static final String ROMAN = "[ivxlc]{1,6}";
    private static final Pattern FOLIO = Pattern.compile("\\d{1,4}|" + ROMAN);
    private static final Pattern TITLE_THEN_FOLIO = Pattern.compile("(.{3,100}?)\\s+(?:\\d{1,4}|" + ROMAN + ")");
    private static final Pattern ROMAN_RUNNING_HEAD = Pattern.compile("\\p{Lu}.{2,99}?\\s+" + ROMAN + "|" + ROMAN + "\\s+\\p{Lu}.{2,99}");
    private static final Pattern FOLIO_THEN_TITLE = Pattern.compile("(?:\\d{1,4}|" + ROMAN + ")\\s+(.{3,100})");

    private PageFurnitureProcessor() {
    }

    public static void processPageFurniture(List<List<IObject>> contents) {
        Set<String> headingTexts = new HashSet<>();
        for (List<IObject> pageContents : contents) {
            if (pageContents == null) {
                continue;
            }
            for (IObject object : pageContents) {
                if (object instanceof SemanticHeading) {
                    String value = ((SemanticHeading) object).getValue();
                    if (value != null) {
                        headingTexts.add(normalize(value));
                    }
                }
            }
        }
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            List<IObject> pageContents = contents.get(pageNumber);
            BoundingBox page = DocumentProcessor.getPageBoundingBox(pageNumber);
            if (pageContents == null || page == null) {
                continue;
            }
            List<IObject> result = new ArrayList<>(pageContents.size());
            for (IObject object : pageContents) {
                SemanticType type = furnitureType(object, page, headingTexts);
                if (type == null) {
                    result.add(object);
                    continue;
                }
                if (object instanceof SemanticHeading) {
                    StaticLayoutContainers.getHeadings().remove(object);
                }
                SemanticHeaderOrFooter furniture = new SemanticHeaderOrFooter(type);
                List<IObject> furnitureContents = new ArrayList<>(1);
                furnitureContents.add(object);
                furniture.addContents(furnitureContents);
                furniture.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
                result.add(furniture);
            }
            contents.set(pageNumber, result);
        }
    }

    static SemanticType furnitureType(IObject object, BoundingBox page, Set<String> headingTexts) {
        if (object instanceof SemanticHeaderOrFooter) {
            return null;
        }
        String text = singleLineText(object);
        // A heading may well end in a number ("Chapter 5"), but not in a Roman page number.
        if (text == null || object instanceof SemanticHeading && !ROMAN_RUNNING_HEAD.matcher(text.trim()).matches()) {
            return null;
        }
        double height = page.getHeight();
        boolean inTopBand = object.getBottomY() >= page.getTopY() - height * MARGIN_BAND;
        boolean inBottomBand = object.getTopY() <= page.getBottomY() + height * MARGIN_BAND;
        if (!inTopBand && !inBottomBand) {
            return null;
        }
        if (!isFurnitureText(text, headingTexts)) {
            return null;
        }
        return inTopBand ? SemanticType.HEADER : SemanticType.FOOTER;
    }

    static boolean isFurnitureText(String text, Set<String> headingTexts) {
        String trimmed = text.trim();
        if (DOI_LINE.matcher(trimmed).matches() || FOLIO.matcher(trimmed).matches()) {
            return true;
        }
        Matcher titleThenFolio = TITLE_THEN_FOLIO.matcher(trimmed);
        if (titleThenFolio.matches() && headingTexts.contains(normalize(titleThenFolio.group(1)))) {
            return true;
        }
        Matcher folioThenTitle = FOLIO_THEN_TITLE.matcher(trimmed);
        return folioThenTitle.matches() && headingTexts.contains(normalize(folioThenTitle.group(1)));
    }

    private static String singleLineText(IObject object) {
        if (object instanceof PDFList) {
            List<ListItem> items = ((PDFList) object).getListItems();
            if (items.size() != 1 || items.get(0).getLinesNumber() != 1) {
                return null;
            }
            String value = items.get(0).getLines().get(0).getValue();
            return value == null ? null : value.replaceFirst("^\\s*[-•*–]\\s*", "");
        }
        if (object instanceof SemanticTextNode) {
            SemanticTextNode node = (SemanticTextNode) object;
            int lines = 0;
            String value = null;
            for (int i = 0; ; i++) {
                TextLine line = node.getNonSpaceLine(i);
                if (line == null) {
                    break;
                }
                lines++;
                value = line.getValue();
            }
            return lines == 1 ? value : null;
        }
        return null;
    }

    private static String normalize(String text) {
        return text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
