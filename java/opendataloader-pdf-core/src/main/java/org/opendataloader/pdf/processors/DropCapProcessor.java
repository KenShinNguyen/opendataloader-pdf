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

import org.opendataloader.pdf.utils.GeneratorUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;

import java.util.ArrayList;
import java.util.List;

/**
 * Joins a drop cap back onto the paragraph it opens.
 *
 * <p>A drop cap is the first letter of a paragraph set oversized; the layout hands it over as
 * a node of its own ("T"), followed by the rest of the paragraph ("he research scenario ...").
 * Left as is, every output format writes the letter as a one-letter paragraph and the
 * paragraph itself starts mid-word. Here the two are joined into the paragraph's own first
 * text chunk and the stray node is dropped.
 *
 * <p>The join is made only when it is certain: the stray node is a plain paragraph holding
 * a single letter (optionally behind an opening quote), the next node is a plain paragraph
 * that starts in lower case, and the letter plus the first word of that paragraph spells a
 * real English word ("T" + "he" = "The"). This is the same test {@link HeadingProcessor}
 * uses to keep a drop cap from being read as a heading.
 */
public final class DropCapProcessor {

    private DropCapProcessor() {
    }

    public static List<IObject> processDropCaps(List<IObject> contents) {
        List<IObject> result = new ArrayList<>(contents.size());
        for (int i = 0; i < contents.size(); i++) {
            IObject current = contents.get(i);
            if (i + 1 < contents.size() && joinDropCap(current, contents.get(i + 1))) {
                continue;
            }
            result.add(current);
        }
        return result;
    }

    private static boolean joinDropCap(IObject dropCap, IObject rest) {
        if (!isPlainParagraph(dropCap) || !isPlainParagraph(rest)) {
            return false;
        }
        String prefix = ((SemanticTextNode) dropCap).getValue();
        String text = ((SemanticTextNode) rest).getValue();
        if (prefix == null || text == null) {
            return false;
        }
        prefix = prefix.trim();
        if (!isLetterWithOptionalQuote(prefix) || text.isEmpty() || !Character.isLowerCase(text.charAt(0))) {
            return false;
        }
        String letter = prefix.substring(prefix.length() - 1);
        if (!GeneratorUtils.isEnglishWord(letter + firstWord(text))) {
            return false;
        }
        TextLine firstLine = ((SemanticTextNode) rest).getFirstLine();
        TextChunk firstChunk = firstLine == null ? null : firstLine.getFirstTextChunk();
        if (firstChunk == null || firstChunk.getValue() == null || firstChunk.getValue().isEmpty()
                || !Character.isLowerCase(firstChunk.getValue().charAt(0))) {
            return false;
        }
        firstChunk.setValue(prefix + firstChunk.getValue());
        return true;
    }

    private static boolean isPlainParagraph(IObject object) {
        return object != null && object.getClass() == SemanticParagraph.class;
    }

    private static boolean isLetterWithOptionalQuote(String text) {
        int length = text.length();
        if (length < 1 || length > 2 || !Character.isUpperCase(text.charAt(length - 1))) {
            return false;
        }
        return length == 1 || "\"'“‘".indexOf(text.charAt(0)) >= 0;
    }

    private static String firstWord(String text) {
        int end = 0;
        while (end < text.length() && Character.isLetter(text.charAt(end))) {
            end++;
        }
        return text.substring(0, end);
    }
}
