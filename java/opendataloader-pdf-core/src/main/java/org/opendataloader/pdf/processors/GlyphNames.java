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

import org.apache.pdfbox.pdmodel.font.encoding.GlyphList;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the character a glyph stands for from its name in the embedded font.
 *
 * <p>A font can carry a /ToUnicode map that leaves some of its glyphs out, or maps them
 * to U+FFFD, while still naming them properly: the old-style "1" of a page number is
 * {@code one.SP}, a large bracket is {@code bracketleftbig}. Those digits, minus signs
 * and brackets would otherwise be written as "?".
 */
final class GlyphNames {

    /** TeX names the sizes of one symbol separately: bracketleftbig, summationdisplay. */
    private static final Pattern TEX_SIZE = Pattern.compile("(.+?)(?:big|Big|bigg|Bigg|display|text)");
    private static final Map<String, String> MORE_NAMES = Map.of(
            "prime", "\u2032", "vextendsingle", "|", "vextenddouble", "\u2016",
            "f_f", "\uFB00", "f_i", "\uFB01", "f_l", "\uFB02", "f_f_i", "\uFB03", "f_f_l", "\uFB04");

    /**
     * A typesetter's symbol font whose names are unrelated to its shapes. Only the
     * glyphs checked against rendered pages are listed; the rest stay unresolved.
     */
    private static final String TEX_SYMBOL_FONT = "TeXCMMathsSymbols";
    private static final Map<String, String> TEX_SYMBOL_NAMES = Map.of(
            "C0", "\u2212", "C6", "\u00B1", "C138", "]");
    private static final String TEX_SYMBOL_WRONG = "\u00BC\u00FE\u00F0\u00DE\u00BD";
    private static final String TEX_SYMBOL_RIGHT = "=+()[";

    private GlyphNames() {
    }

    /** The single character {@code name} stands for, or null when the name does not say. */
    static String toUnicode(String fontName, String name) {
        if (name == null) {
            return null;
        }
        if (isTexSymbolFont(fontName)) {
            return TEX_SYMBOL_NAMES.get(name);
        }
        String value = SmallCapRecovery.smallCap(name);
        if (value == null) {
            value = MORE_NAMES.get(name);
        }
        if (value == null) {
            value = GlyphList.getAdobeGlyphList().toUnicode(name);
        }
        if (value == null) {
            Matcher sized = TEX_SIZE.matcher(name);
            if (sized.matches()) {
                value = GlyphList.getAdobeGlyphList().toUnicode(sized.group(1));
            }
        }
        // One character in, one character out: the chunk keeps a coordinate per character.
        if (value == null || value.length() != 1) {
            return null;
        }
        char character = value.charAt(0);
        boolean privateUse = character >= '\uE000' && character <= '\uF8FF';
        return character == '\uFFFD' || privateUse || Character.isISOControl(character) ? null : value;
    }

    /** Undoes the wrong /ToUnicode entries of the symbol font ("S \u00BC 0" is "S = 0"). */
    static String repairSymbols(String fontName, String value) {
        if (!isTexSymbolFont(fontName)) {
            return value;
        }
        StringBuilder result = new StringBuilder(value);
        for (int i = 0; i < result.length(); i++) {
            int index = TEX_SYMBOL_WRONG.indexOf(result.charAt(i));
            if (index >= 0) {
                result.setCharAt(i, TEX_SYMBOL_RIGHT.charAt(index));
            }
        }
        return result.toString();
    }

    private static boolean isTexSymbolFont(String fontName) {
        return fontName != null && fontName.contains(TEX_SYMBOL_FONT);
    }
}
