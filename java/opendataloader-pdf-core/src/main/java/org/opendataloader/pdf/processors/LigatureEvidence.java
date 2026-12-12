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
import org.verapdf.gf.model.factory.chunks.ChunkParser;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Document-local evidence for cases the single-word dictionary cannot decide. */
final class LigatureEvidence {
    private static final Pattern PROPER_NAME =
            Pattern.compile("\\p{Lu}\\p{Ll}+\\uFFFD\\p{Ll}*(?:’s|'s)?[\\p{P}]*");
    private static final String MISSING = ChunkParser.REPLACEMENT_CHARACTER_STRING;
    private static final double TOLERANCE_EM = 0.035;
    private final Set<String> examples = new HashSet<>();
    private double sum;
    private double narrowest = Double.MAX_VALUE;
    private double widest;

    private void record(String word, double width) {
        if (examples.add(word)) {
            sum += width;
            narrowest = Math.min(narrowest, width);
            widest = Math.max(widest, width);
        }
    }

    // Allow small kerning differences, but reject conflicting metrics (for
    // example, different font subsets under the same family name).
    private boolean consistent() {
        return examples.size() >= 4 && widest - narrowest <= 2 * TOLERANCE_EM;
    }

    private LigatureEvidence() {
    }

    static void recover(List<List<IObject>> pages) {
        Map<String, LigatureEvidence> fonts = new HashMap<>();
        for (List<IObject> page : pages) {
            for (IObject item : page) {
                if (!(item instanceof TextChunk)) {
                    continue;
                }
                TextChunk chunk = (TextChunk) item;
                String word = chunk.getValue();
                int index = word.indexOf(MISSING);
                if (index <= 0 || chunk.getFontName() == null
                        || !GeneratorUtils.isEnglishWord(word.replace(MISSING, "ff"))
                        || GeneratorUtils.isEnglishWord(word.replace(MISSING, "ffi"))
                        || GeneratorUtils.isEnglishWord(word.replace(MISSING, "ffl"))) {
                    continue;
                }
                double width = width(chunk, index);
                if (width > 0 && width < 1.5) {
                    fonts.computeIfAbsent(chunk.getFontName(), k -> new LigatureEvidence()).record(word, width);
                }
            }
        }
        for (List<IObject> page : pages) {
            for (int i = 0; i < page.size(); i++) {
                if (!(page.get(i) instanceof TextChunk)) {
                    continue;
                }
                TextChunk chunk = (TextChunk) page.get(i);
                String word = chunk.getValue();
                int index = word.indexOf(MISSING);
                if (index <= 0 || word.lastIndexOf(MISSING) != index) {
                    continue;
                }
                if (word.endsWith(MISSING + "-") && i + 1 < page.size() && page.get(i + 1) instanceof TextChunk) {
                    // A truncated prefix can itself be a dictionary hit ("eff").
                    String next = ((TextChunk) page.get(i + 1)).getValue().replaceFirst("[^a-zA-Z].*", "");
                    String joined = word.substring(0, index) + "ffi" + next;
                    if (!next.isEmpty() && GeneratorUtils.isEnglishWord(joined)) {
                        chunk.setValue(word.replace(MISSING, "ffi"));
                        continue;
                    }
                }
                LigatureEvidence evidence = fonts.get(chunk.getFontName());
                if (evidence == null || !evidence.consistent()) {
                    continue;
                }
                double em = width(chunk, index);
                double reference = evidence.sum / evidence.examples.size();
                if (Math.abs(em - reference) <= TOLERANCE_EM
                        && PROPER_NAME.matcher(word).matches()
                        && !GeneratorUtils.isEnglishWord(word.replace(MISSING, "ffi"))
                        && !GeneratorUtils.isEnglishWord(word.replace(MISSING, "ffl"))) {
                    chunk.setValue(word.replace(MISSING, "ff"));
                } else if (em > reference + 0.1 && GeneratorUtils.isEnglishWord(word.replace(MISSING, "ffl"))
                        && GeneratorUtils.isEnglishWord(word.replace(MISSING, "ff"))) {
                    chunk.setValue(word.replace(MISSING, "ffl"));
                }
            }
        }
    }

    private static double width(TextChunk chunk, int index) {
        if (chunk.getFontSize() <= 0 || chunk.getSymbolEnds() == null || index + 1 >= chunk.getSymbolEnds().size()) {
            return 0;
        }
        Double advance = chunk.getSymbolWidth(index);
        return advance == null ? 0 : advance / chunk.getFontSize();
    }
}
