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
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageFurnitureProcessorTest {

    private static final BoundingBox PAGE = new BoundingBox(0, 0, 0, 600, 800);
    private static final Set<String> HEADINGS = Set.of("preface", "contents", "chapter");

    private static <T extends SemanticTextNode> T at(T node, String text, double y) {
        StaticContainers.setIsDataLoader(true);
        node.add(new TextLine(new TextChunk(new BoundingBox(0, 50, y, 150, y + 10), text, "Font1", 10, 400, 0, y,
            new double[]{0.0}, null, 0)));
        return node;
    }

    @Test
    void romanPageNumbersBesideATitleAreFurniture() {
        assertTrue(PageFurnitureProcessor.isFurnitureText("Preface xv", HEADINGS));
        assertTrue(PageFurnitureProcessor.isFurnitureText("viii Contents", HEADINGS));
        assertFalse(PageFurnitureProcessor.isFurnitureText("Appendix xv", HEADINGS), "no such heading");
        assertNull(PageFurnitureProcessor.furnitureType(at(new SemanticParagraph(), "Preface xi", 500), PAGE, HEADINGS),
            "an entry of the table of contents");
    }

    @Test
    void aRunningHeadTakenForAHeadingIsFurnitureOnlyWithARomanNumber() {
        assertEquals(SemanticType.FOOTER,
            PageFurnitureProcessor.furnitureType(at(new SemanticHeading(), "Contents vii", 40), PAGE, HEADINGS));
        assertNull(PageFurnitureProcessor.furnitureType(at(new SemanticHeading(), "Chapter 5", 750), PAGE, HEADINGS));
    }
}
