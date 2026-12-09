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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.LinesCollection;

import java.util.SortedSet;

public class RuleSegmentMergerTest {

    @Test
    public void testRulePiecesTouchingEndToEndAreJoined() {
        LinesCollection lines = new LinesCollection();
        // a cell edge, the corner square after it, the next cell edge
        lines.getHorizontalLines(0).add(new LineChunk(0, 10.0, 100.0, 50.0, 100.0, 1.0));
        lines.getHorizontalLines(0).add(new LineChunk(0, 50.0, 100.0, 51.0, 100.0, 1.0));
        lines.getHorizontalLines(0).add(new LineChunk(0, 51.0, 100.0, 120.0, 100.0, 1.0));
        // another rule further down stays apart
        lines.getHorizontalLines(0).add(new LineChunk(0, 10.0, 60.0, 120.0, 60.0, 1.0));

        RuleSegmentMerger.mergeSegments(lines, 1);

        SortedSet<LineChunk> horizontal = lines.getHorizontalLines(0);
        Assertions.assertEquals(2, horizontal.size());
        LineChunk top = horizontal.stream().filter(line -> line.getCenterY() > 80.0).findFirst().orElseThrow();
        Assertions.assertEquals(10.0, Math.min(top.getStartX(), top.getEndX()), 0.01);
        Assertions.assertEquals(120.0, Math.max(top.getStartX(), top.getEndX()), 0.01);
    }

    @Test
    public void testPiecesWithAGapOrOfOtherThicknessStayApart() {
        LinesCollection lines = new LinesCollection();
        lines.getHorizontalLines(0).add(new LineChunk(0, 10.0, 100.0, 50.0, 100.0, 1.0));
        lines.getHorizontalLines(0).add(new LineChunk(0, 55.0, 100.0, 120.0, 100.0, 1.0));
        // shading strips are not rules
        lines.getHorizontalLines(0).add(new LineChunk(0, 10.0, 40.0, 50.0, 40.0, 4.0));
        lines.getHorizontalLines(0).add(new LineChunk(0, 50.0, 40.0, 120.0, 40.0, 4.0));

        RuleSegmentMerger.mergeSegments(lines, 1);

        Assertions.assertEquals(4, lines.getHorizontalLines(0).size());
    }

    @Test
    public void testShortStubIsDroppedButCornerSquareKept() {
        LinesCollection lines = new LinesCollection();
        lines.getVerticalLines(0).add(new LineChunk(0, 10.0, 20.0, 10.0, 100.0, 1.0));
        // a stub 4pt long at the edge of a shaded cell
        lines.getVerticalLines(0).add(new LineChunk(0, 300.0, 100.0, 300.0, 104.0, 1.0));
        // a corner square, as long as the rule is thick
        lines.getVerticalLines(0).add(new LineChunk(0, 200.0, 100.0, 200.0, 101.0, 1.0));

        RuleSegmentMerger.mergeSegments(lines, 1);

        SortedSet<LineChunk> vertical = lines.getVerticalLines(0);
        Assertions.assertEquals(2, vertical.size());
        Assertions.assertTrue(vertical.stream().noneMatch(line -> Math.abs(line.getCenterX() - 300.0) < 1.0));
        Assertions.assertTrue(vertical.stream().anyMatch(line -> Math.abs(line.getCenterX() - 200.0) < 1.0));
    }
}
