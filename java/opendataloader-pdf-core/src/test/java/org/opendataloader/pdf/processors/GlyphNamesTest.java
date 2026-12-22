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
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GlyphNamesTest {

    @TempDir
    Path tempDir;

    @Test
    void readsStandardNamesVariantsAndTexSizes() {
        assertEquals("1", GlyphNames.toUnicode("Brill-Roman", "one.SP"));
        assertEquals("\u2212", GlyphNames.toUnicode("CMSY10", "minus"));
        assertEquals("[", GlyphNames.toUnicode("CMEX10", "bracketleftbig"));
        assertEquals("\u2211", GlyphNames.toUnicode("CMEX10", "summationdisplay"));
        assertEquals("\u2032", GlyphNames.toUnicode("CMSY8", "prime"));
        assertEquals("\uFB00", GlyphNames.toUnicode("Body", "f_f"));
        assertEquals("A", GlyphNames.toUnicode("Body", "a.sc"));
    }

    @Test
    void leavesNamesThatSayNothingUnresolved() {
        assertNull(GlyphNames.toUnicode("Body", null));
        assertNull(GlyphNames.toUnicode("Body", ".notdef"));
        assertNull(GlyphNames.toUnicode("Body", "g19"));
        assertNull(GlyphNames.toUnicode("Body", "C0"));
        assertNull(GlyphNames.toUnicode("EEKVNO+TeXCMMathsSymbols", "C2"));
    }

    @Test
    void repairsTheMislabelledSymbolFontOnly() {
        assertEquals("\u2212", GlyphNames.toUnicode("EEKVNO+TeXCMMathsSymbols", "C0"));
        assertEquals("=+()[", GlyphNames.repairSymbols("TeXCMMathsSymbols", "\u00BC\u00FE\u00F0\u00DE\u00BD"));
        // Ordinary text keeps its fractions and Icelandic letters.
        assertEquals("\u00BD \u00FEa\u00F0", GlyphNames.repairSymbols("Times", "\u00BD \u00FEa\u00F0"));
    }

    @Test
    void recoversDigitsAndMinusSignsMissingFromToUnicode() throws IOException {
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateJSON(false);
        config.setGenerateMarkdown(true);
        DocumentProcessor.processFile("src/test/resources/glyph-names.pdf", config);
        assertEquals("314 x \u2212 2", Files.readString(tempDir.resolve("glyph-names.md")).trim());
    }
}
