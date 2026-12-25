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
package org.opendataloader.pdf.utils;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

class BulletedParagraphUtilsTest {

    private static TextLine line(double right, double bottom, String text) {
        return new TextLine(new TextChunk(new BoundingBox(0, 10, bottom, right, bottom + 10), text, 10, bottom));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "the paper is organized as follows. Section | 2 reviews related work.  | true",
        "will be complicated. As shown in Fig.      | 3, the characters        | true",
        "the results are summarised here (see Table | 4) for every class       | true",
        "Kết quả được trình bày trong Chương        | 4 của báo cáo            | true",
        "as we have already seen in section         | 2 of this chapter        | true",
        "The graph of the series from n =           | 1 to infinity is shown   | true",
        // the number is a label of its own
        "Please read all of the next section        | 2. Answer the questions  | false",
        "1. Read the introduction and the Section   | 2. Answer the questions  | false",
        "The steps are the following.               | 1. Open the file         | false",
        "Chapter                                    | 1 Introduction           | false",
        // not a number of its own
        "the total amount is given in Table         | 1,000 people answered    | false",
        "as was already shown in Section            | the second one           | false"
    })
    void tellsReferenceNumbersFromLabels(String previous, String text, boolean expected) {
        Assertions.assertEquals(expected,
            BulletedParagraphUtils.startsWithReferenceNumber(line(250, 100, previous), line(250, 88, text)));
    }

    @ParameterizedTest
    @CsvSource({"240, true", "150, false"})
    void aLineWithRoomLeftWasNotWrapped(double previousRight, boolean expected) {
        Assertions.assertEquals(expected, BulletedParagraphUtils.startsWithReferenceNumber(
            line(previousRight, 100, "Topics covered in this Chapter"), line(250, 88, "1 Introduction to the subject")));
    }
}
