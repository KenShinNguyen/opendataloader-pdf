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

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bulleted lists whose bullets are drawn as small shapes instead of set as characters, as
 * browsers print them.
 *
 * <p>Without a character to go by, the items came out as paragraphs of their own, and short
 * ones ran together ("understand reasoning understand evidence ..."). A shape is a bullet
 * when it is about as high as wide, much smaller than the text, and stands just left of a
 * line at mid height; and when the document has several like it.
 *
 * <p>Works on text lines, before the general list and paragraph detection.
 */
final class DrawnBulletProcessor {

    /** Side of a bullet in font sizes. */
    private static final double MIN_SIZE = 0.12;
    private static final double MAX_SIZE = 0.65;
    private static final double SQUARE_TOLERANCE = 0.25;
    /** Space between a bullet and its text in font sizes. */
    private static final double MAX_GAP = 2.5;
    private static final double MAX_OFF_CENTRE = 0.35;
    private static final int MIN_BULLETS = 3;
    private static final double LEFT_TOLERANCE = 0.3;
    /** Pitch above which the next line of the same left edge is no longer part of the item. */
    private static final double MAX_PITCH = 1.45;
    private static final double SAME_PITCH = 1.1;
    private static final double MAX_ITEM_PITCH = 3;
    private static final double SHORT_LINE = 4;
    private static final double LEVEL_TOLERANCE = 3.0;

    private DrawnBulletProcessor() {
    }

    static void process(List<List<IObject>> contents) {
        List<Map<TextLine, LineArtChunk>> pages = new ArrayList<>();
        Map<Long, Integer> sizes = new HashMap<>();
        Map<Long, Integer> offsets = new HashMap<>();
        for (List<IObject> page : contents) {
            Map<TextLine, LineArtChunk> bullets = page == null ? new IdentityHashMap<>() : findBullets(page);
            pages.add(bullets);
            bullets.forEach((line, bullet) -> {
                sizes.merge(relativeSize(line, bullet), 1, Integer::sum);
                offsets.merge(relativeOffset(line, bullet), 1, Integer::sum);
            });
        }
        for (int i = 0; i < pages.size(); i++) {
            Map<TextLine, LineArtChunk> bullets = pages.get(i);
            if (!bullets.isEmpty()) {
                bullets.entrySet().removeIf(entry -> count(sizes, relativeSize(entry.getKey(), entry.getValue())) < MIN_BULLETS);
            }
            if (contents.get(i) != null) {
                addUnderlinedItems(contents.get(i), offsets, bullets);
            }
            if (contents.get(i) != null && sizes.values().stream().mapToInt(Integer::intValue).sum() >= MIN_BULLETS) {
                addFirstItem(contents.get(i), i == 0 ? null : lastList(contents.get(i - 1)), bullets);
            }
            if (!bullets.isEmpty()) {
                contents.set(i, buildLists(contents.get(i), bullets));
            }
        }
    }

    /**
     * The first bullet of a page can be lost: drawn right after the page background, it is
     * read as a part of it. The line on top of the page is an item when it stands over the
     * next bulleted line at the same left edge, or goes on with the list that ends the page
     * before; unless it only ends the last item of that page.
     */
    private static void addFirstItem(List<IObject> page, PDFList listBefore, Map<TextLine, LineArtChunk> bullets) {
        TextLine before = listBefore == null ? null : listBefore.getLastListItem().getLastLine();
        List<TextLine> item = new ArrayList<>();
        for (IObject object : page) {
            if (!(object instanceof TextLine) || ((TextLine) object).isSpaceLine()) {
                continue;
            }
            TextLine line = (TextLine) object;
            if (item.isEmpty() && !bullets.containsKey(line) && isNextItem(listBefore, before, line)) {
                bullets.put(line, null);
                return;
            }
            if (bullets.containsKey(line)) {
                if (!item.isEmpty() && sameLeft(item.get(0), line) && isAbove(item.get(item.size() - 1), line)
                    && !(before != null && sameLeft(before, line) && startsLowerCase(item.get(0)))) {
                    bullets.put(item.get(0), null);
                }
                return;
            }
            if (!item.isEmpty() && !continues(item, line)) {
                return;
            }
            item.add(line);
        }
    }

    /** Whether a line on top of a page starts another item under the last line of the list before it. */
    private static boolean isNextItem(PDFList list, TextLine before, TextLine line) {
        return before != null && !startsLowerCase(line)
            && (ParagraphProcessor.endsSentence(before.getValue().trim())
                || before.getRightX() < list.getRightX() - SHORT_LINE * before.getFontSize())
            && Math.abs(line.getLeftX() / line.getFontSize() - before.getLeftX() / before.getFontSize()) <= LEFT_TOLERANCE;
    }

    private static boolean isAbove(TextLine line, TextLine next) {
        double pitch = line.getBaseLine() - next.getBaseLine();
        return pitch > 0 && pitch <= MAX_ITEM_PITCH * line.getFontSize();
    }

    private static boolean sameLeft(TextLine line, TextLine other) {
        return Math.abs(line.getLeftX() - other.getLeftX()) <= LEFT_TOLERANCE * line.getFontSize();
    }

    private static boolean startsLowerCase(TextLine line) {
        String text = line.getValue().trim();
        return !text.isEmpty() && Character.isLowerCase(text.codePointAt(0));
    }

    /** The innermost bulleted list that ends a page, null when anything else does. */
    private static PDFList lastList(List<IObject> page) {
        for (int i = page == null ? -1 : page.size() - 1; i >= 0; i--) {
            IObject object = page.get(i);
            if (object instanceof PDFList && NumberingStyleNames.UNORDERED.equals(((PDFList) object).getNumberingStyle())) {
                PDFList list = (PDFList) object;
                while (!list.getLastListItem().getContents().isEmpty()) {
                    list = (PDFList) list.getLastListItem().getContents().get(0);
                }
                return list;
            }
            if (object instanceof PDFList || object instanceof TextLine && !((TextLine) object).isSpaceLine()) {
                return null;
            }
        }
        return null;
    }

    /** Size of the bullet in twentieths of the font size, so that enlarged pages agree with the others. */
    private static long relativeSize(TextLine line, LineArtChunk bullet) {
        return Math.round(20 * bullet.getBoundingBox().getHeight() / line.getFontSize());
    }

    /** Distance from the left edge of the bullet to the text in twentieths of the font size. */
    private static long relativeOffset(TextLine line, LineArtChunk bullet) {
        return Math.round(20 * (line.getLeftX() - bullet.getLeftX()) / line.getFontSize());
    }

    /**
     * A bullet drawn right before the underline of a link at the start of its item is read as
     * one shape with it. It starts as far to the left of the text as the other bullets.
     */
    private static void addUnderlinedItems(List<IObject> page, Map<Long, Integer> offsets, Map<TextLine, LineArtChunk> bullets) {
        for (IObject shape : page) {
            if (!(shape instanceof LineArtChunk)) {
                continue;
            }
            for (IObject object : page) {
                if (object instanceof TextLine && !bullets.containsKey(object)) {
                    TextLine line = (TextLine) object;
                    if (shape.getRightX() > line.getLeftX() && shape.getRightX() <= line.getRightX()
                        && shape.getBottomY() >= line.getBottomY() - 0.1 * line.getFontSize()
                        && shape.getTopY() <= line.getCenterY() + MAX_OFF_CENTRE * line.getFontSize()
                        && line.getLeftX() - shape.getLeftX() >= MIN_SIZE * line.getFontSize()
                        && count(offsets, relativeOffset(line, (LineArtChunk) shape)) >= MIN_BULLETS) {
                        bullets.put(line, (LineArtChunk) shape);
                    }
                }
            }
        }
    }

    private static int count(Map<Long, Integer> sizes, long size) {
        return sizes.getOrDefault(size - 1, 0) + sizes.getOrDefault(size, 0) + sizes.getOrDefault(size + 1, 0);
    }

    private static Map<TextLine, LineArtChunk> findBullets(List<IObject> page) {
        Map<TextLine, LineArtChunk> result = new IdentityHashMap<>();
        for (IObject object : page) {
            if (!(object instanceof LineArtChunk)) {
                continue;
            }
            TextLine closest = null;
            for (IObject other : page) {
                if (other instanceof TextLine && isBulletOf((LineArtChunk) object, (TextLine) other)
                    && (closest == null || other.getLeftX() < closest.getLeftX())) {
                    closest = (TextLine) other;
                }
            }
            if (closest != null) {
                result.put(closest, (LineArtChunk) object);
            }
        }
        return result;
    }

    private static boolean isBulletOf(LineArtChunk shape, TextLine line) {
        BoundingBox box = shape.getBoundingBox();
        double size = line.getFontSize();
        double side = Math.max(box.getHeight(), box.getWidth());
        double gap = line.getLeftX() - box.getRightX();
        return !line.isSpaceLine() && side >= MIN_SIZE * size && side <= MAX_SIZE * size
            && Math.abs(box.getHeight() - box.getWidth()) <= SQUARE_TOLERANCE * side
            && gap >= 0 && gap <= MAX_GAP * size
            && Math.abs(box.getCenterY() - line.getCenterY()) <= MAX_OFF_CENTRE * size;
    }

    private static List<IObject> buildLists(List<IObject> page, Map<TextLine, LineArtChunk> bullets) {
        Set<IObject> used = Collections.newSetFromMap(new IdentityHashMap<>());
        used.addAll(bullets.values());
        List<IObject> result = new ArrayList<>(page.size());
        List<List<TextLine>> items = new ArrayList<>();
        List<Double> lefts = new ArrayList<>();
        for (IObject object : page) {
            if (used.contains(object)) {
                continue;
            }
            if (object instanceof TextLine) {
                TextLine line = (TextLine) object;
                if (bullets.containsKey(line)) {
                    if (!items.isEmpty() && isInterrupted(page, items.get(items.size() - 1), line, bullets)) {
                        addList(result, items, lefts);
                    }
                    items.add(new ArrayList<>(List.of(line)));
                    lefts.add(line.getLeftX());
                    continue;
                }
                if (line.isSpaceLine() && !items.isEmpty()) {
                    continue;
                }
                if (!items.isEmpty() && continues(items.get(items.size() - 1), line)) {
                    items.get(items.size() - 1).add(line);
                    continue;
                }
            } else if (object instanceof LineArtChunk && !items.isEmpty()) {
                result.add(object);
                continue;
            }
            addList(result, items, lefts);
            result.add(object);
        }
        addList(result, items, lefts);
        return result;
    }

    /** Whether other text stands between two items, which the reading order placed elsewhere. */
    private static boolean isInterrupted(List<IObject> page, List<TextLine> item, TextLine next,
                                         Map<TextLine, LineArtChunk> bullets) {
        TextLine last = item.get(item.size() - 1);
        for (IObject object : page) {
            if (object instanceof TextLine && !((TextLine) object).isSpaceLine() && !item.contains(object)
                && !bullets.containsKey(object) && object.getCenterY() < last.getBottomY()
                && object.getCenterY() > next.getTopY() && object.getLeftX() < next.getRightX()
                && object.getRightX() > next.getLeftX()) {
                return true;
            }
        }
        return false;
    }

    private static void addList(List<IObject> result, List<List<TextLine>> items, List<Double> lefts) {
        if (items.isEmpty()) {
            return;
        }
        List<Double> levels = new ArrayList<>();
        for (double left : lefts) {
            if (levels.stream().noneMatch(level -> Math.abs(level - left) <= LEVEL_TOLERANCE)) {
                levels.add(left);
            }
        }
        Collections.sort(levels);
        List<Integer> depths = new ArrayList<>();
        for (double left : lefts) {
            int depth = 0;
            while (Math.abs(levels.get(depth) - left) > LEVEL_TOLERANCE) {
                depth++;
            }
            depths.add(depth);
        }
        PDFList list = PlainListProcessor.nest(items, depths);
        setBulleted(list);
        result.add(list);
        items.clear();
        lefts.clear();
    }

    private static void setBulleted(PDFList list) {
        list.setNumberingStyle(NumberingStyleNames.UNORDERED);
        for (ListItem item : list.getListItems()) {
            item.getContents().forEach(child -> setBulleted((PDFList) child));
        }
    }

    private static boolean continues(List<TextLine> item, TextLine line) {
        TextLine last = item.get(item.size() - 1);
        double size = last.getFontSize();
        double pitch = last.getBaseLine() - line.getBaseLine();
        return Math.abs(line.getFontSize() - size) <= 0.1 * size
            && Math.abs(line.getLeftX() - item.get(0).getLeftX()) <= LEFT_TOLERANCE * size
            && pitch > 0 && pitch <= (item.size() > 1
                ? SAME_PITCH * Math.max(size, item.get(0).getBaseLine() - item.get(1).getBaseLine()) : MAX_PITCH * size);
    }
}
