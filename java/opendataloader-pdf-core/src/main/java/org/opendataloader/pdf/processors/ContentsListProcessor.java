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

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns the chapter listing under a part-opener heading back into a list.
 *
 * <p>A textbook's part page lists its chapters as a block of lines ("Chapter Eight:
 * Developing an Argument 187", "Chapter Nine: ..."). The layout reads the block as running
 * text and breaks it wherever a line happens to end, so the entries come out run together
 * in one paragraph ("... 187 Chapter Nine: ... 211 Chapter Ten: ...") or cut in the middle
 * of a title. Here the paragraphs that follow the heading are put back together and cut at
 * each entry start, but only when the whole block reads as a listing: it starts with a
 * "Chapter ...:" entry, has at least two entries, and every entry ends in its page number.
 */
public final class ContentsListProcessor {

    private static final Pattern ENTRY_START = Pattern.compile("(?<=\\d) (?=(?:Chapter [A-Z][A-Za-z-]*: |DIY: ))");
    private static final Pattern FIRST_ENTRY = Pattern.compile("^(?:Chapter [A-Z][A-Za-z-]*: |DIY: ).*");
    private static final Pattern ENDS_WITH_PAGE = Pattern.compile(".*\\s\\d{1,4}$");

    private ContentsListProcessor() {
    }

    public static List<IObject> processContentsLists(List<IObject> contents) {
        List<IObject> result = new ArrayList<>(contents.size());
        int i = 0;
        while (i < contents.size()) {
            IObject current = contents.get(i);
            result.add(current);
            i++;
            if (!(current instanceof SemanticHeading)) {
                continue;
            }
            int end = i;
            while (end < contents.size() && contents.get(end).getClass() == SemanticParagraph.class) {
                end++;
            }
            if (end == i) {
                continue;
            }
            PDFList list = buildList(contents.subList(i, end));
            if (list != null) {
                result.add(list);
                i = end;
            }
        }
        return result;
    }

    private static PDFList buildList(List<IObject> paragraphs) {
        StringBuilder joined = new StringBuilder();
        for (IObject paragraph : paragraphs) {
            String value = ((SemanticTextNode) paragraph).getValue();
            if (value == null) {
                return null;
            }
            joined.append(joined.length() == 0 ? "" : " ").append(value.trim().replaceAll("\\s+", " "));
        }
        String text = joined.toString();
        if (!FIRST_ENTRY.matcher(text).matches()) {
            return null;
        }
        String[] entries = ENTRY_START.split(text);
        if (entries.length < 2) {
            return null;
        }
        for (String entry : entries) {
            if (!ENDS_WITH_PAGE.matcher(entry).matches()) {
                return null;
            }
        }
        TextLine firstLine = ((SemanticTextNode) paragraphs.get(0)).getFirstLine();
        TextChunk firstChunk = firstLine == null ? null : firstLine.getFirstTextChunk();
        if (firstChunk == null) {
            return null;
        }
        PDFList list = new PDFList();
        for (String entry : entries) {
            TextChunk chunk = new TextChunk(firstChunk);
            chunk.setValue(entry);
            ListItem item = new ListItem(new BoundingBox(), null);
            item.add(new TextLine(chunk));
            list.add(item);
        }
        return list;
    }
}
