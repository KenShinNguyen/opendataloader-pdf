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

import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageGraphicsProcessorTest {

    private static final BoundingBox PAGE = new BoundingBox(0, 0, 0, 600, 800);

    private static TextChunk text(String value, double left, double baseline) {
        return new TextChunk(new BoundingBox(0, left, baseline - 2, left + value.length() * 5, baseline + 8), value, 10, baseline);
    }

    private static List<IObject> panel(boolean arrow, String... labels) {
        List<IObject> contents = new ArrayList<>();
        contents.add(new LineChunk(0, 100, 450, 300, 450, 100));
        if (arrow) {
            contents.add(new LineChunk(0, 150, 460, 160, 440, 0.5));
        }
        for (int i = 0; i < labels.length; i++) {
            contents.add(text(labels[i], 110, 480 - 25 * i));
        }
        return contents;
    }

    @Test
    void onlyAPanelWithSlantedLinesAndShortLabelsIsADiagram() {
        assertEquals(1, PageGraphicsProcessor.replaceDiagrams(panel(true, "Premises", "Conclusion"), PAGE, null).size());

        List<IObject> box = panel(false, "Premises", "Conclusion");
        assertEquals(box, PageGraphicsProcessor.replaceDiagrams(box, PAGE, null), "a tinted box with text");
        List<IObject> prose = panel(true, "A line of running text in a tinted box");
        assertEquals(prose, PageGraphicsProcessor.replaceDiagrams(prose, PAGE, null), "running text");
        List<IObject> crossed = panel(true, "Label");
        crossed.add(text("text that runs over the edge", 250, 455));
        assertEquals(crossed, PageGraphicsProcessor.replaceDiagrams(crossed, PAGE, null), "text over the edge");
    }

    @Test
    void stripsBleedOffACornerOfThePage() {
        assertTrue(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, -10, -10, 40, 810), 600, 800), "left edge");
        assertTrue(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, 0, 740, 610, 810), 600, 800), "top edge");
        assertTrue(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, -1, 740, 1, 810), 600, 800), "sliver");
        assertFalse(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, 0, 0, 600, 800), 600, 800), "cover");
        assertFalse(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, 50, 700, 550, 780), 600, 800), "banner in the text");
        assertFalse(PageGraphicsProcessor.isEdgeStrip(new BoundingBox(0, 0, 700, 100, 800), 600, 800), "logo in a corner");
    }
}
