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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Scanned pages extract as a bare image; the run must say so instead of
 * looking like a silent failure.
 */
class ImageOnlyPageWarningTest {

    @BeforeEach
    void setUp() {
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
    }

    private static IObject image(int page) {
        return new ImageChunk(new BoundingBox(page, 0, 0, 600, 800));
    }

    private static IObject text(int page, String value) {
        return new TextChunk(new BoundingBox(page, 72, 700, 300, 712), value, 12, 700);
    }

    @Test
    void reportsPagesWithImagesButNoText() {
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(List.of(image(0)));                       // scanned
        contents.add(List.of(image(1), text(1, "Caption")));   // figure with text
        contents.add(List.of(text(2, "Body")));                // text only
        contents.add(List.of(image(3), text(3, "   ")));       // whitespace is not text
        contents.add(List.of());                               // blank page

        assertEquals(List.of(1, 4), DocumentProcessor.warnAboutImageOnlyPages(contents, null));
    }

    @Test
    void ignoresPagesOutsideTheSelection() {
        List<List<IObject>> contents = new ArrayList<>();
        contents.add(List.of(image(0)));
        contents.add(List.of(image(1)));

        assertEquals(List.of(2), DocumentProcessor.warnAboutImageOnlyPages(contents, Set.of(1)));
    }
}
