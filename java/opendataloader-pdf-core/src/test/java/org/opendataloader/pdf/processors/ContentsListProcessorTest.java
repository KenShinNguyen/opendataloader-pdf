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
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class ContentsListProcessorTest {

    private static SemanticParagraph paragraph(String text) {
        SemanticParagraph node = new SemanticParagraph();
        node.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            text, "Font1", 10, 400, 0, 20.0, new double[]{0.0}, null, 0)));
        return node;
    }

    private static SemanticHeading heading(String text) {
        SemanticHeading node = new SemanticHeading();
        node.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 40.0, 20.0, 50.0),
            text, "Font1", 20, 700, 0, 40.0, new double[]{0.0}, null, 0)));
        return node;
    }

    @Test
    public void runTogetherChapterEntriesBecomeAListWithOneItemPerChapter() {
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        contents.add(heading("Reporting on Research"));
        contents.add(paragraph("Chapter Eight: Developing an Argument 187 Chapter Nine: Selecting and Integrating"));
        contents.add(paragraph("Evidence 211 Chapter Ten: Sharing the Results 223 DIY: Presenting Your Research"));
        contents.add(paragraph("Results 242"));

        List<IObject> result = ContentsListProcessor.processContentsLists(contents);

        assertThat(result).hasSize(2);
        PDFList list = (PDFList) result.get(1);
        assertThat(list.getListItems()).hasSize(4);
        assertThat(list.getListItems().get(1).getFirstLine().getValue())
            .isEqualTo("Chapter Nine: Selecting and Integrating Evidence 211");
        assertThat(list.getListItems().get(3).getFirstLine().getValue())
            .isEqualTo("DIY: Presenting Your Research Results 242");
    }

    @Test
    public void ordinaryTextUnderAHeadingIsLeftAlone() {
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        contents.add(heading("Introduction"));
        contents.add(paragraph("Chapter Eight: is where the argument starts, see page 187 for more."));

        assertThat(ContentsListProcessor.processContentsLists(contents)).hasSize(2)
            .noneMatch(object -> object instanceof PDFList);
    }
}
