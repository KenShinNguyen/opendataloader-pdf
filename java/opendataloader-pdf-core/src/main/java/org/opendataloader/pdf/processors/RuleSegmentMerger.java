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

import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.LinesCollection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SortedSet;

/**
 * Joins rule pieces before table borders are found. Word draws the border of a table
 * whose cells are shaded as one filled strip per cell edge, plus a corner square
 * between them, so a single rule arrives as many short segments that only touch end
 * to end. Those pieces are joined into the rule they draw, and short stubs at the
 * edges of shaded cells, which would otherwise split off columns of their own, are
 * dropped.
 */
final class RuleSegmentMerger {

    /** Pieces of one rule lie on the same line within this distance. */
    private static final double SAME_LINE_EPSILON = 0.3;
    /** Pieces of one rule are at most this far apart end to end. */
    private static final double JOIN_GAP = 1.0;
    /** Only rules this thin are joined; thicker strips are shading, not rules. */
    private static final double MAX_RULE_WIDTH = 2.0;
    /** Thin pieces shorter than this, once joined, cannot bound a cell holding text. */
    private static final double MIN_RULE_LENGTH = 6.0;
    /** A piece at most this many times as long as it is thick is a corner square. */
    private static final double CORNER_RATIO = 2.0;

    private RuleSegmentMerger() {
    }

    static void mergeSegments(LinesCollection linesCollection, int pageCount) {
        for (int pageNumber = 0; pageNumber < pageCount; pageNumber++) {
            merge(linesCollection.getHorizontalLines(pageNumber), pageNumber, true);
            merge(linesCollection.getVerticalLines(pageNumber), pageNumber, false);
        }
    }

    private static void merge(SortedSet<LineChunk> lines, int pageNumber, boolean horizontal) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        List<LineChunk> rules = new ArrayList<>();
        for (LineChunk line : lines) {
            if (line.getWidth() <= MAX_RULE_WIDTH) {
                rules.add(line);
            }
        }
        // along one line, then from start to end
        rules.sort(Comparator.comparingDouble((LineChunk line) -> position(line, horizontal))
            .thenComparingDouble(line -> start(line, horizontal)));
        List<LineChunk> joined = new ArrayList<>();
        List<LineChunk> replaced = new ArrayList<>();
        int index = 0;
        while (index < rules.size()) {
            LineChunk first = rules.get(index);
            double position = position(first, horizontal);
            double width = first.getWidth();
            double start = start(first, horizontal);
            double end = end(first, horizontal);
            int next = index + 1;
            while (next < rules.size()) {
                LineChunk piece = rules.get(next);
                if (Math.abs(position(piece, horizontal) - position) > SAME_LINE_EPSILON
                        || Math.abs(piece.getWidth() - width) > SAME_LINE_EPSILON
                        || start(piece, horizontal) > end + JOIN_GAP) {
                    break;
                }
                end = Math.max(end, end(piece, horizontal));
                next++;
            }
            if (next - index > 1) {
                replaced.addAll(rules.subList(index, next));
                joined.add(horizontal
                    ? new LineChunk(pageNumber, start, position, end, position, width)
                    : new LineChunk(pageNumber, position, start, position, end, width));
            }
            index = next;
        }
        if (!joined.isEmpty()) {
            replaced.forEach(lines::remove);
            lines.addAll(joined);
        }
        // stubs left at the edges of shaded cells: too short to bound a line of text,
        // they would only split off a column (or row) of their own. Corner squares,
        // about as long as the rule is thick, stay: they join one rule to another.
        lines.removeIf(line -> line.getWidth() <= MAX_RULE_WIDTH && length(line, horizontal) < MIN_RULE_LENGTH
            && length(line, horizontal) > CORNER_RATIO * line.getWidth());
    }

    private static double length(LineChunk line, boolean horizontal) {
        return end(line, horizontal) - start(line, horizontal);
    }

    private static double position(LineChunk line, boolean horizontal) {
        return horizontal ? line.getCenterY() : line.getCenterX();
    }

    private static double start(LineChunk line, boolean horizontal) {
        return horizontal ? Math.min(line.getStartX(), line.getEndX()) : Math.min(line.getStartY(), line.getEndY());
    }

    private static double end(LineChunk line, boolean horizontal) {
        return horizontal ? Math.max(line.getStartX(), line.getEndX()) : Math.max(line.getStartY(), line.getEndY());
    }
}
