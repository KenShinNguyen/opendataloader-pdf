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

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tells the figures of a page from its text and its decoration.
 *
 * <ul>
 *   <li>A diagram drawn with vector shapes on a tinted panel (boxes, arrows and a few short
 *   labels) used to come out as loose words, some of them as headings. It becomes one image,
 *   cropped from the page, described by its labels.</li>
 *   <li>A colour strip that runs off the edge of page after page is decoration, and is left
 *   out of the images.</li>
 * </ul>
 */
public final class PageGraphicsProcessor {

    private static final double MIN_PANEL_WIDTH = 100.0;
    private static final double MIN_PANEL_HEIGHT = 50.0;
    /** A larger tinted area is the background of a page or a sidebar. */
    private static final double MAX_PANEL_PAGE_SHARE = 0.5;
    /** Both sides of a slanted line's box are at least this long. */
    private static final double MIN_SLANT = 3.0;
    /** A line of text wider than this share of the panel is prose in a tinted box. */
    private static final double MAX_LABEL_WIDTH_RATIO = 0.6;
    private static final int MAX_LABEL_CHARACTERS = 400;

    private static final double EDGE_EPSILON = 2.0;
    private static final double MIN_STRIP_LENGTH_RATIO = 0.6;
    private static final double MAX_STRIP_THICKNESS_RATIO = 0.25;
    private static final int MIN_STRIPS = 3;
    /** What is left on the page of an image that belongs to the facing page. */
    private static final double MAX_SLIVER = 4.0;

    private PageGraphicsProcessor() {
    }

    static void process(List<List<IObject>> contents, Config config) {
        if (config.isImageOutputOff() || config.isGenerateTaggedPDF()) {
            return;
        }
        removeEdgeStrips(contents);
        // Plain text output has no place for a figure, so its labels stay text there.
        if ((config.isGenerateMarkdown() || config.isGenerateHtml()) && !config.isGenerateText()) {
            for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
                BoundingBox page = DocumentProcessor.getPageBoundingBox(pageNumber);
                if (contents.get(pageNumber) != null && page != null) {
                    Collection<TableBorder> tables = StaticContainers.getTableBordersCollection() == null ? null
                        : StaticContainers.getTableBordersCollection().getTableBorders(pageNumber);
                    contents.set(pageNumber, replaceDiagrams(contents.get(pageNumber), page, tables));
                }
            }
        }
    }

    /** @param tables the borders found on the page; those that are boxes of a diagram are removed */
    static List<IObject> replaceDiagrams(List<IObject> contents, BoundingBox page, Collection<TableBorder> tables) {
        List<IObject> result = contents;
        for (BoundingBox panel : findPanels(contents, page)) {
            List<IObject> inside = result.stream().filter(object -> isCenterInside(object, panel))
                .collect(Collectors.toList());
            if (!isDiagram(inside, result, panel)) {
                continue;
            }
            List<TextChunk> labels = inside.stream().filter(TextChunk.class::isInstance).map(TextChunk.class::cast)
                .filter(chunk -> !chunk.isWhiteSpaceChunk()).collect(Collectors.toList());
            Set<IObject> removed = Collections.newSetFromMap(new IdentityHashMap<>());
            removed.addAll(inside);
            List<IObject> replaced = new ArrayList<>();
            IObject picture = new EnrichedImageChunk(new ImageChunk(new BoundingBox(panel)), describe(labels));
            for (IObject object : result) {
                if (!removed.contains(object)) {
                    replaced.add(object);
                } else if (picture != null) {
                    replaced.add(picture);
                    picture = null;
                }
            }
            result = replaced;
            if (tables != null) {
                tables.removeIf(table -> isCenterInside(table, panel));
            }
        }
        return result;
    }

    private static List<BoundingBox> findPanels(List<IObject> contents, BoundingBox page) {
        List<BoundingBox> panels = new ArrayList<>();
        for (IObject object : contents) {
            // a filled rectangle is kept as a line as thick as the rectangle is high
            if (object instanceof LineChunk && !isSlanted((LineChunk) object)) {
                BoundingBox box = object.getBoundingBox();
                if (box.getWidth() >= MIN_PANEL_WIDTH && box.getHeight() >= MIN_PANEL_HEIGHT
                        && box.getWidth() * box.getHeight() <= MAX_PANEL_PAGE_SHARE * page.getWidth() * page.getHeight()
                        && panels.stream().noneMatch(panel -> isCenterInside(object, panel) && panel.contains(box))) {
                    panels.removeIf(box::contains);
                    panels.add(box);
                }
            }
        }
        return panels;
    }

    private static boolean isDiagram(List<IObject> inside, List<IObject> contents, BoundingBox panel) {
        boolean slanted = false;
        int characters = 0;
        for (IObject object : inside) {
            if (object instanceof ImageChunk) {
                return false;
            }
            slanted |= object instanceof LineChunk && isSlanted((LineChunk) object);
            if (object instanceof TextChunk) {
                characters += ((TextChunk) object).getValue().trim().length();
                if (object.getBoundingBox().getWidth() > MAX_LABEL_WIDTH_RATIO * panel.getWidth()) {
                    return false;
                }
            }
        }
        if (!slanted || characters == 0 || characters > MAX_LABEL_CHARACTERS) {
            return false;
        }
        // text running over the edge of the panel is not part of a figure
        return contents.stream().noneMatch(object -> object instanceof TextChunk
            && !((TextChunk) object).isWhiteSpaceChunk()
            && object.getLeftX() < panel.getRightX() && object.getRightX() > panel.getLeftX()
            && object.getCenterY() < panel.getTopY() && object.getCenterY() > panel.getBottomY()
            && (object.getLeftX() < panel.getLeftX() - EDGE_EPSILON || object.getRightX() > panel.getRightX() + EDGE_EPSILON));
    }

    private static boolean isSlanted(LineChunk line) {
        return Math.abs(line.getStartX() - line.getEndX()) >= MIN_SLANT
            && Math.abs(line.getStartY() - line.getEndY()) >= MIN_SLANT;
    }

    private static boolean isCenterInside(IObject object, BoundingBox box) {
        return object.getCenterX() > box.getLeftX() && object.getCenterX() < box.getRightX()
            && object.getCenterY() > box.getBottomY() && object.getCenterY() < box.getTopY();
    }

    /** The labels from top to bottom, each put together from its lines: "Claimed evidence; Conclusion". */
    private static String describe(List<TextChunk> chunks) {
        List<TextChunk> sorted = new ArrayList<>(chunks);
        sorted.sort(Comparator.comparingDouble((TextChunk chunk) -> -Math.round(chunk.getBaseLine()))
            .thenComparingDouble(TextChunk::getLeftX));
        List<Label> labels = new ArrayList<>();
        for (TextChunk chunk : sorted) {
            Label label = labels.stream().filter(candidate -> candidate.continuesWith(chunk)).findFirst().orElse(null);
            if (label == null) {
                labels.add(new Label(chunk));
            } else {
                label.add(chunk);
            }
        }
        return labels.stream().map(label -> label.text.toString())
            .filter(text -> text.chars().anyMatch(Character::isLetterOrDigit)).collect(Collectors.joining("; "));
    }

    private static final class Label {
        private final StringBuilder text;
        private double left;
        private TextChunk last;

        Label(TextChunk chunk) {
            text = new StringBuilder(chunk.getValue().trim());
            left = chunk.getLeftX();
            last = chunk;
        }

        boolean continuesWith(TextChunk chunk) {
            double size = chunk.getFontSize();
            if (Math.abs(chunk.getBaseLine() - last.getBaseLine()) < 0.2 * size) {
                double gap = chunk.getLeftX() - last.getRightX();
                return gap > -size && gap < 0.6 * size;
            }
            // the next line of the label starts under the first, or is centred under it
            double drop = last.getBaseLine() - chunk.getBaseLine();
            return drop > 0 && drop < 1.5 * size && java.util.Objects.equals(chunk.getFontName(), last.getFontName())
                && (Math.abs(chunk.getLeftX() - left) < 0.3 * size || Math.abs(chunk.getCenterX() - last.getCenterX()) < 0.3 * size);
        }

        void add(TextChunk chunk) {
            text.append(' ').append(chunk.getValue().trim());
            last = chunk;
        }
    }

    /** Drops the strips that bleed off the page along an edge, when the document repeats them. */
    static void removeEdgeStrips(List<List<IObject>> contents) {
        Set<IObject> strips = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            BoundingBox page = DocumentProcessor.getPageBoundingBox(pageNumber);
            if (contents.get(pageNumber) == null || page == null) {
                continue;
            }
            for (IObject object : contents.get(pageNumber)) {
                if (object instanceof ImageChunk && isEdgeStrip(object.getBoundingBox(), page.getWidth(), page.getHeight())) {
                    strips.add(object);
                }
            }
        }
        if (strips.size() >= MIN_STRIPS) {
            contents.stream().filter(java.util.Objects::nonNull).forEach(page -> page.removeIf(strips::contains));
        }
    }

    static boolean isEdgeStrip(BoundingBox image, double pageWidth, double pageHeight) {
        boolean left = image.getLeftX() < EDGE_EPSILON;
        boolean right = image.getRightX() > pageWidth - EDGE_EPSILON;
        boolean bottom = image.getBottomY() < EDGE_EPSILON;
        boolean top = image.getTopY() > pageHeight - EDGE_EPSILON;
        double width = Math.min(image.getRightX(), pageWidth) - Math.max(image.getLeftX(), 0);
        double height = Math.min(image.getTopY(), pageHeight) - Math.max(image.getBottomY(), 0);
        if ((left || right || bottom || top) && Math.min(width, height) < MAX_SLIVER) {
            return true;
        }
        // It covers a corner of the page, so a figure or a logo set at the margin is not one.
        return left != right && (top || bottom) && width <= MAX_STRIP_THICKNESS_RATIO * pageWidth
                && height >= MIN_STRIP_LENGTH_RATIO * pageHeight
            || top != bottom && (left || right) && height <= MAX_STRIP_THICKNESS_RATIO * pageHeight
                && width >= MIN_STRIP_LENGTH_RATIO * pageWidth;
    }
}
