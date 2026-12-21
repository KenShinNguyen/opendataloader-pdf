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

import org.apache.fontbox.ttf.GlyphData;
import org.apache.fontbox.ttf.GlyphDescription;
import org.apache.fontbox.ttf.OpenTypeFont;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDCIDFontType2;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDSimpleFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1CFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;

import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Recover glyphs with missing Unicode mappings from embedded font data. */
final class SmallCapRecovery extends PDFTextStripper {
    private static final Logger LOGGER = Logger.getLogger(SmallCapRecovery.class.getName());
    private static final String KNOWN_FONT = "EBGaramond-";
    private final Map<Integer, List<TextChunk>> targets = new HashMap<>();
    /** Every run with an unmapped glyph, by page and font, for the glyph-name lookup. */
    private final Map<Integer, Map<String, List<TextChunk>>> unmapped = new HashMap<>();
    private final Map<PDFont, Map<Integer, String>> decodedGlyphs = new IdentityHashMap<>();

    private static class KnownOutlines {
        static final Properties GLYPHS = load();

        private static Properties load() {
            Properties outlines = new Properties();
            try (InputStream source = SmallCapRecovery.class.getResourceAsStream("eb-garamond-outlines.properties")) {
                if (source != null) {
                    outlines.load(source);
                }
            } catch (IOException ex) {
                LOGGER.log(Level.FINE, "Could not load glyph outline mappings", ex);
            }
            return outlines;
        }
    }

    private static String outlineKey(TrueTypeFont font, int glyphId) throws IOException {
        if (glyphId <= 0 || glyphId >= font.getNumberOfGlyphs() || font.getGlyph() == null) {
            return null;
        }
        GlyphData dataForGlyph = font.getGlyph().getGlyph(glyphId);
        GlyphDescription glyph = dataForGlyph == null ? null : dataForGlyph.getDescription();
        if (glyph == null || glyph.getPointCount() == 0) {
            return null;
        }
        ByteBuffer data = ByteBuffer.allocate(12 + 4 * glyph.getContourCount() + 5 * glyph.getPointCount());
        data.putInt(font.getUnitsPerEm()).putInt(glyph.getContourCount()).putInt(glyph.getPointCount());
        for (int i = 0; i < glyph.getContourCount(); i++) {
            data.putInt(glyph.getEndPtOfContours(i));
        }
        for (int i = 0; i < glyph.getPointCount(); i++) {
            data.putShort(glyph.getXCoordinate(i)).putShort(glyph.getYCoordinate(i));
            data.put((byte) (glyph.getFlags(i) & 1)); // On-curve bit only, independent of compression.
        }
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(data.array()));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean isKnownFont(String name) {
        return name != null && (name.startsWith(KNOWN_FONT)
                || (name.length() > 7 && name.charAt(6) == '+' && name.startsWith(KNOWN_FONT, 7)));
    }

    /** Without the subset tag ("GKDCHH+Brill-Roman"), which veraPDF removes and PDFBox keeps. */
    private static String baseName(String name) {
        return name == null ? "" : name.replaceFirst("^[A-Z]{6}\\+", "");
    }

    private static boolean missing(char character) {
        return character == '\uFFFD' || character == 0;
    }

    static void recover(String file, String password, List<List<IObject>> pages) {
        SmallCapRecovery reader = new SmallCapRecovery();
        for (int page = 0; page < pages.size(); page++) {
            List<TextChunk> runs = new ArrayList<>();
            List<TextChunk> knownFontRuns = new ArrayList<>();
            for (IObject item : pages.get(page)) {
                if (item instanceof TextChunk) {
                    TextChunk chunk = (TextChunk) item;
                    String value = chunk.getValue();
                    if (value != null) {
                        value = GlyphNames.repairSymbols(chunk.getFontName(), value);
                        if (!value.equals(chunk.getValue())) {
                            chunk.setValue(value);
                        }
                    }
                    if (value == null || chunk.getSymbolEnds() == null
                            || chunk.getSymbolEnds().size() != value.length() + 1) {
                        continue;
                    }
                    if (value.indexOf('\uFFFD') >= 0 && chunk.getFontName() != null) {
                        reader.unmapped.computeIfAbsent(page + 1, ignored -> new HashMap<>())
                                .computeIfAbsent(baseName(chunk.getFontName()), ignored -> new ArrayList<>()).add(chunk);
                    }
                    if (isKnownFont(chunk.getFontName()) && (value.indexOf(0) >= 0 || value.indexOf('\uFFFD') >= 0)) {
                        knownFontRuns.add(chunk);
                    } else if (value.length() <= 128 && value.contains("\uFFFD\uFFFD")) {
                        runs.add(chunk);
                    }
                }
            }
            // Retain the existing bound for the CFF path.
            if (runs.size() <= 32) {
                knownFontRuns.addAll(runs);
            }
            if (!knownFontRuns.isEmpty()) {
                reader.targets.put(page + 1, knownFontRuns);
            }
        }
        if (reader.targets.isEmpty() && reader.unmapped.isEmpty()) {
            return;
        }
        try (PDDocument pdf = Loader.loadPDF(new File(file), password == null ? "" : password)) {
            reader.writeText(pdf, java.io.Writer.nullWriter());
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Could not resolve missing glyphs", ex);
        }
    }

    @Override
    public void processPage(PDPage page) throws IOException {
        if (targets.containsKey(getCurrentPageNo()) || unmapped.containsKey(getCurrentPageNo())) {
            super.processPage(page);
        }
    }

    static String smallCap(String name) {
        return name != null && name.matches("[a-zA-Z]\\.sc")
                ? String.valueOf(Character.toUpperCase(name.charAt(0))) : null;
    }

    private String decode(PDType0Font font, int code) throws IOException {
        if (!(font.getDescendantFont() instanceof PDCIDFontType2)) {
            return null;
        }
        TrueTypeFont embedded = ((PDCIDFontType2) font.getDescendantFont()).getTrueTypeFont();
        int glyphId = font.codeToGID(code);
        if (embedded instanceof OpenTypeFont && ((OpenTypeFont) embedded).getCFF() != null) {
            return smallCap(((OpenTypeFont) embedded).getCFF().getFont().getCharset().getNameForGID(glyphId));
        }
        if (embedded == null || !isKnownFont(font.getName())) {
            return null;
        }
        String key = outlineKey(embedded, glyphId);
        return key == null ? null : KnownOutlines.GLYPHS.getProperty(key);
    }

    @Override
    protected void showGlyph(Matrix matrix, PDFont font, int code, Vector advance) throws IOException {
        if (!font.isEmbedded()) {
            return;
        }
        if (font instanceof PDType1Font || font instanceof PDType1CFont) {
            recoverByName(matrix, (PDSimpleFont) font, code, advance);
            return;
        }
        if (!(font instanceof PDType0Font) || !targets.containsKey(getCurrentPageNo())) {
            return;
        }
        boolean knownFont = isKnownFont(font.getName());
        if (knownFont) {
            String mapped = font.toUnicode(code);
            if (mapped != null && !mapped.isEmpty() && !missing(mapped.charAt(0))) {
                return;
            }
        }
        // In these runs, the preceding glyph's end is not the current origin
        // when the PDF positions letters separately. Match the actual end.
        double glyphEnd = matrix.getTranslateX() + advance.getX() * matrix.getScaleX();
        for (TextChunk chunk : targets.get(getCurrentPageNo())) {
            if (chunk.getFontName() == null || !baseName(font.getName()).equals(baseName(chunk.getFontName()))
                    || Math.abs(chunk.getBaseLine() - matrix.getTranslateY()) > 0.5) {
                continue;
            }
            String value = chunk.getValue();
            for (int i = 0; i < value.length(); i++) {
                if (!missing(value.charAt(i))
                        || (knownFont
                                ? Math.abs(chunk.getSymbolEndCoordinate(i) - glyphEnd) > 0.5
                                : Math.abs(chunk.getSymbolStartCoordinate(i) - matrix.getTranslateX()) > 0.5)) {
                    continue;
                }
                Map<Integer, String> byCode = decodedGlyphs.computeIfAbsent(font, ignored -> new HashMap<>());
                if (!byCode.containsKey(code)) {
                    byCode.put(code, decode((PDType0Font) font, code));
                }
                String replacement = byCode.get(code);
                if (replacement != null) {
                    chunk.setValue(value.substring(0, i) + replacement + value.substring(i + 1));
                    break;
                }
            }
        }
    }

    /**
     * Only Type 1 and CFF fonts are read this way: their glyph names come from the font
     * program or its /Differences. Type 3 names are arbitrary, and for a TrueType font
     * the name would only be a guess from a standard encoding.
     */
    private void recoverByName(Matrix matrix, PDSimpleFont font, int code, Vector advance) {
        List<TextChunk> chunks = unmapped.getOrDefault(getCurrentPageNo(), Map.of())
                .get(baseName(font.getName()));
        if (chunks == null || font.getEncoding() == null) {
            return;
        }
        double start = matrix.getTranslateX();
        double end = start + advance.getX() * matrix.getScaleX();
        for (TextChunk chunk : chunks) {
            String value = chunk.getValue();
            if (Math.abs(chunk.getBaseLine() - matrix.getTranslateY()) > 0.5) {
                continue;
            }
            for (int i = value.indexOf('\uFFFD'); i >= 0; i = value.indexOf('\uFFFD', i + 1)) {
                if (Math.abs(chunk.getSymbolStartCoordinate(i) - start) > 0.5
                        && Math.abs(chunk.getSymbolEndCoordinate(i) - end) > 0.5) {
                    continue;
                }
                String replacement = GlyphNames.toUnicode(font.getName(), font.getEncoding().getName(code));
                if (replacement != null) {
                    chunk.setValue(value.substring(0, i) + replacement + value.substring(i + 1));
                }
                return;
            }
        }
    }
}
