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
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class DropCapProcessorTest {

    private static SemanticParagraph paragraph(String text, double fontSize) {
        SemanticParagraph node = new SemanticParagraph();
        node.add(new TextLine(new TextChunk(new BoundingBox(0, 10.0, 20.0, 20.0, 30.0),
            text, "Font1", fontSize, 400, 0, 20.0, new double[]{0.0}, null, 0)));
        return node;
    }

    private static List<IObject> run(String dropCap, String rest) {
        StaticContainers.setIsDataLoader(true);
        List<IObject> contents = new ArrayList<>();
        contents.add(paragraph(dropCap, 30));
        contents.add(paragraph(rest, 10));
        return DropCapProcessor.processDropCaps(contents);
    }

    @Test
    public void theLetterIsJoinedOntoTheParagraphItOpens() {
        List<IObject> result = run("T", "he research scenario described on the next page");

        assertThat(result).hasSize(1);
        assertThat(((SemanticTextNode) result.get(0)).getValue())
            .isEqualTo("The research scenario described on the next page");
    }

    @Test
    public void anOpeningQuoteStaysWithTheLetter() {
        List<IObject> result = run("“D", "efine your terms!");

        assertThat(result).hasSize(1);
        assertThat(((SemanticTextNode) result.get(0)).getValue()).isEqualTo("“Define your terms!");
    }

    @Test
    public void aLetterThatDoesNotSpellAWordWithTheNextParagraphIsLeftAlone() {
        List<IObject> result = run("Q", "zxv something unrelated");

        assertThat(result).hasSize(2);
    }

    @Test
    public void aParagraphThatStartsInUpperCaseIsNotACandidate() {
        List<IObject> result = run("A", "New section begins here");

        assertThat(result).hasSize(2);
    }
}
