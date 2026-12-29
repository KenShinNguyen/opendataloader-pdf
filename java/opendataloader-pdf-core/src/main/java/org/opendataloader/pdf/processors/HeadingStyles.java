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

import org.opendataloader.pdf.utils.TextNodeUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What font size and weight alone do not say about the rank of a heading style.
 *
 * <ul>
 *   <li>A book put together from an e-book can print some chapters half as large again as
 *   the others. Every size on those pages is multiplied, so the same section heading had
 *   two sizes and two levels.</li>
 *   <li>Chapter, section and subsection titles can share one size and weight and differ in
 *   colour only. They all had the same level.</li>
 * </ul>
 *
 * <p>Both corrections need evidence from the whole document and change nothing without it.
 */
final class HeadingStyles {

    /** Fewest characters of running text that tell the body size of a page. */
    private static final int MIN_BODY_CHARACTERS = 200;
    /** Body sizes closer than this share are one scale: rounding, or a slightly smaller chapter. */
    private static final double MIN_SCALE_DIFFERENCE = 0.15;
    private static final double SIZE_TOLERANCE = 0.015;
    private static final int MIN_SCALED_HEADINGS = 3;
    /** Share of the headings that have to fall on a known size once scaled. */
    private static final double MIN_SCALED_SHARE = 0.8;

    /** Fewest headings of a colour before its use on the page says anything. */
    private static final int MIN_COLOUR_HEADINGS = 3;
    private static final double MIN_OPENER_SHARE = 0.6;
    private static final double MIN_CAPITALS_SHARE = 0.8;

    private HeadingStyles() {
    }

    /**
     * Scale of the pages printed larger or smaller than the rest: 1.5 for a page whose
     * 15 pt body is 10 pt elsewhere. A larger body alone does not prove it; the headings
     * on those pages must also land on the sizes the other pages use once divided by the
     * same factor, and must do so better than they already do as printed.
     */
    static Map<Integer, Double> pageScales(List<List<IObject>> contents, Collection<SemanticHeading> headings) {
        Map<Integer, Double> bodySizes = new HashMap<>();
        Map<Double, Integer> documentSizes = new TreeMap<>();
        for (List<IObject> page : contents) {
            Map<Double, Integer> sizes = new TreeMap<>();
            Integer pageNumber = null;
            for (IObject content : page == null ? List.<IObject>of() : page) {
                if (content.getPageNumber() != null) {
                    pageNumber = content.getPageNumber();
                }
                addTextSizes(content, sizes);
            }
            Double size = mostCommon(sizes);
            if (size != null && pageNumber != null && sizes.get(size) >= MIN_BODY_CHARACTERS) {
                bodySizes.put(pageNumber, size);
                documentSizes.merge(size, sizes.get(size), Integer::sum);
            }
        }
        Double body = mostCommon(documentSizes);
        if (body == null) {
            return Map.of();
        }
        fillGaps(bodySizes);
        List<Double> knownSizes = new ArrayList<>();
        Map<Double, List<SemanticHeading>> scaled = new TreeMap<>();
        for (SemanticHeading heading : headings) {
            Double pageBody = bodySizes.get(heading.getPageNumber());
            if (pageBody == null) {
                continue;
            }
            if (Math.abs(pageBody / body - 1) < MIN_SCALE_DIFFERENCE) {
                knownSizes.add(heading.getMaxFontSize());
            } else {
                scaled.computeIfAbsent(pageBody, key -> new ArrayList<>()).add(heading);
            }
        }
        Map<Integer, Double> result = new HashMap<>();
        for (Map.Entry<Double, List<SemanticHeading>> entry : scaled.entrySet()) {
            double scale = entry.getKey() / body;
            int count = entry.getValue().size();
            long matching = entry.getValue().stream().filter(h -> isKnown(h.getMaxFontSize() / scale, knownSizes)).count();
            long printed = entry.getValue().stream().filter(h -> isKnown(h.getMaxFontSize(), knownSizes)).count();
            if (count >= MIN_SCALED_HEADINGS && matching >= MIN_SCALED_SHARE * count && matching > printed) {
                bodySizes.forEach((page, size) -> {
                    if (size.equals(entry.getKey())) {
                        result.put(page, scale);
                    }
                });
            }
        }
        return result;
    }

    /** A page with hardly any text has the body size of the pages around it, when they agree. */
    private static void fillGaps(Map<Integer, Double> bodySizes) {
        Integer previous = null;
        for (Integer page : new TreeMap<>(bodySizes).keySet()) {
            if (previous != null && bodySizes.get(previous).equals(bodySizes.get(page))) {
                for (int between = previous + 1; between < page; between++) {
                    bodySizes.put(between, bodySizes.get(page));
                }
            }
            previous = page;
        }
    }

    private static boolean isKnown(double size, List<Double> knownSizes) {
        return knownSizes.stream().anyMatch(known -> Math.abs(size - known) <= SIZE_TOLERANCE * known);
    }

    private static void addTextSizes(IObject content, Map<Double, Integer> sizes) {
        if (content instanceof PDFList) {
            for (ListItem item : ((PDFList) content).getListItems()) {
                item.getLines().forEach(line -> addSize(line.getFontSize(), line.getValue(), sizes));
                item.getContents().forEach(child -> addTextSizes(child, sizes));
            }
        } else if (content instanceof SemanticTextNode && !(content instanceof SemanticHeading)) {
            addSize(((SemanticTextNode) content).getFontSize(), ((SemanticTextNode) content).getValue(), sizes);
        }
    }

    private static void addSize(double size, String text, Map<Double, Integer> sizes) {
        if (size > 0 && text != null) {
            sizes.merge(Math.round(size * 10) / 10.0, text.length(), Integer::sum);
        }
    }

    private static Double mostCommon(Map<Double, Integer> sizes) {
        return sizes.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    /** The first text of every page. */
    static Set<IObject> pageOpeners(List<List<IObject>> contents) {
        Set<IObject> openers = Collections.newSetFromMap(new IdentityHashMap<>());
        for (List<IObject> page : contents) {
            for (IObject content : page == null ? List.<IObject>of() : page) {
                if (content instanceof SemanticTextNode || content instanceof PDFList) {
                    openers.add(content);
                    break;
                }
                if (!(content instanceof SemanticHeaderOrFooter) && !isPicture(content)) {
                    break;
                }
            }
        }
        return openers;
    }

    private static boolean isPicture(IObject content) {
        return content instanceof org.verapdf.wcag.algorithms.entities.content.InfoChunk
            && !(content instanceof org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder);
    }

    /**
     * Splits headings of one size and weight by colour, highest rank first. A colour whose
     * titles mostly open a page ranks above one whose titles stand inside the pages, and
     * capitals rank above mixed case. Colours that are used alike stay together: many
     * books give each chapter a colour of its own, which says nothing about rank.
     */
    static List<Set<SemanticHeading>> rankByColour(Set<SemanticHeading> headings, Set<IObject> pageOpeners) {
        Map<String, List<SemanticHeading>> colours = new LinkedHashMap<>();
        for (SemanticHeading heading : headings) {
            colours.computeIfAbsent(colourKey(heading), key -> new ArrayList<>()).add(heading);
        }
        List<SemanticHeading> largest = colours.values().stream()
            .max((a, b) -> Integer.compare(a.size(), b.size())).orElse(List.of());
        if (colours.size() < 2 || pageOpeners.isEmpty()) {
            return List.of(headings);
        }
        TreeMap<Integer, Set<SemanticHeading>> ranks = new TreeMap<>(Collections.reverseOrder());
        for (List<SemanticHeading> colour : colours.values()) {
            // One or two headings of a colour show no habit; they go with the common one.
            int rank = rank(colour.size() < MIN_COLOUR_HEADINGS ? largest : colour, pageOpeners);
            ranks.computeIfAbsent(rank, key -> new LinkedHashSet<>()).addAll(colour);
        }
        return new ArrayList<>(ranks.values());
    }

    private static int rank(List<SemanticHeading> headings, Set<IObject> pageOpeners) {
        long openers = headings.stream().filter(pageOpeners::contains).count();
        long capitals = headings.stream().filter(heading -> isCapitals(heading.getValue())).count();
        return (openers >= MIN_OPENER_SHARE * headings.size() ? 2 : 0)
            + (capitals >= MIN_CAPITALS_SHARE * headings.size() ? 1 : 0);
    }

    private static boolean isCapitals(String text) {
        return text != null && text.codePoints().anyMatch(Character::isUpperCase)
            && text.codePoints().noneMatch(Character::isLowerCase);
    }

    private static String colourKey(SemanticHeading heading) {
        double[] colour = TextNodeUtils.getTextColorOrNull(heading);
        StringBuilder key = new StringBuilder();
        for (double component : colour == null ? new double[0] : colour) {
            key.append(Math.round(component * 50)).append(' ');
        }
        return key.toString();
    }
}
