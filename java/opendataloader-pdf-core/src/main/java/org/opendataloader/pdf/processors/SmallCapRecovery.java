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

import org.apache.fontbox.ttf.OpenTypeFont;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDCIDFontType2;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Read named small capitals when an embedded OpenType font lacks a Unicode map. */
final class SmallCapRecovery extends PDFTextStripper {
    private static final Logger LOGGER = Logger.getLogger(SmallCapRecovery.class.getName());
    private final Map<Integer, List<TextChunk>> targets = new HashMap<>();

    static void recover(String file, String password, List<List<IObject>> pages) {
        SmallCapRecovery reader = new SmallCapRecovery();
        for (int page = 0; page < pages.size(); page++) {
            List<TextChunk> runs = new ArrayList<>();
            for (IObject item : pages.get(page)) {
                if (item instanceof TextChunk) {
                    TextChunk chunk = (TextChunk) item;
                    if (chunk.getValue().length() <= 128 && chunk.getValue().contains("\uFFFD\uFFFD") && chunk.getSymbolEnds() != null
                            && chunk.getSymbolEnds().size() == chunk.getValue().length() + 1) {
                        runs.add(chunk);
                    }
                }
            }
            // Skip pages with widespread encoding damage. They need OCR.
            if (!runs.isEmpty() && runs.size() <= 32) {
                reader.targets.put(page + 1, runs);
            }
        }
        if (reader.targets.isEmpty()) {
            return;
        }
        try (PDDocument pdf = Loader.loadPDF(new File(file), password == null ? "" : password)) {
            reader.writeText(pdf, java.io.Writer.nullWriter());
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Could not resolve small capitals", ex);
        }
    }

    @Override
    public void processPage(PDPage page) throws IOException {
        if (targets.containsKey(getCurrentPageNo())) {
            super.processPage(page);
        }
    }

    static String smallCap(String name) {
        return name != null && name.matches("[a-zA-Z]\\.sc")
                ? String.valueOf(Character.toUpperCase(name.charAt(0))) : null;
    }

    @Override
    protected void showGlyph(Matrix matrix, PDFont font, int code, Vector advance) throws IOException {
        if (!(font instanceof PDType0Font) || !font.isEmbedded()) {
            return;
        }
        for (TextChunk chunk : targets.get(getCurrentPageNo())) {
            if (!font.getName().equals(chunk.getFontName()) || Math.abs(chunk.getBaseLine() - matrix.getTranslateY()) > 0.5) {
                continue;
            }
            String value = chunk.getValue();
            for (int i = value.indexOf('\uFFFD'); i >= 0; i = value.indexOf('\uFFFD', i + 1)) {
                if (Math.abs(chunk.getSymbolStartCoordinate(i) - matrix.getTranslateX()) > 0.5) {
                    continue;
                }
                PDType0Font type = (PDType0Font) font;
                if (!(type.getDescendantFont() instanceof PDCIDFontType2)) {
                    continue;
                }
                TrueTypeFont embedded = ((PDCIDFontType2) type.getDescendantFont()).getTrueTypeFont();
                if (embedded instanceof OpenTypeFont && ((OpenTypeFont) embedded).getCFF() != null) {
                    String name = ((OpenTypeFont) embedded).getCFF().getFont().getCharset().getNameForGID(type.codeToGID(code));
                    String letter = smallCap(name);
                    if (letter != null) {
                        chunk.setValue(value.substring(0, i) + letter + value.substring(i + 1));
                    }
                }
            }
        }
    }
}
