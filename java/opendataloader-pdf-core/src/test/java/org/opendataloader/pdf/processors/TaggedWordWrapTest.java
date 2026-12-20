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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaggedWordWrapTest {
    @BeforeAll
    static void init() {
        StaticContainers.updateContainers(null);
        StaticContainers.setKeepLineBreaks(false);
    }

    private static TextLine line(String text, double start, double baseline) {
        TextChunk chunk = new TextChunk(new BoundingBox(0, start, baseline, start + 20, baseline + 10),
                text, "Body", 10, 400, 0, baseline, new double[]{0}, null, 0);
        chunk.adjustSymbolEndsToBoundingBox(null);
        return new TextLine(chunk);
    }

    @Test
    void restoresOnlyTheHyphenAlignedWithTheLineEnd() {
        SemanticParagraph paragraph = new SemanticParagraph();
        TextLine first = line("develop", 0, 100);
        TextLine next = line("ment", 0, 85);
        paragraph.add(first);
        paragraph.add(next);
        TextLine distant = line("-", 28, 100);
        TextLine otherRow = line("-", 20, 110);
        List<IObject> artifacts = new ArrayList<>(List.of(distant, otherRow, line("-", 20.15, 100)));
        TaggedDocumentProcessor.restoreWrapHyphens(List.of(paragraph), artifacts);

        assertEquals("development", GeneratorUtils.getTextFromLines(List.of(first, next), OutputType.MD));
        assertEquals(List.of(distant, otherRow), artifacts);
    }

    @Test
    void keepsRealCompoundHyphensInListItems() {
        ListItem item = new ListItem(new BoundingBox(0, 0, 0, 30, 110), 1L);
        item.add(line("well", 0, 100));
        item.add(line("intentioned", 0, 85));
        PDFList list = new PDFList();
        list.add(item);
        List<IObject> artifacts = new ArrayList<>(List.of(line("-", 20, 100)));
        TaggedDocumentProcessor.restoreWrapHyphens(List.of(list), artifacts);

        assertEquals("well-intentioned", GeneratorUtils.getTextFromLines(item.getLines(), OutputType.MD));
        assertEquals(0, artifacts.size());
    }
}
