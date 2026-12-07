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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfRepairerTest {

    @TempDir
    Path tempDir;

    @Test
    void ciphertextHeuristicKeepsOrdinaryMetadata() {
        assertFalse(PdfRepairer.looksLikeCiphertext("D:20240101120000+07'00'".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PdfRepairer.looksLikeCiphertext("Báo cáo tài chính".getBytes(StandardCharsets.UTF_16)));
        assertTrue(PdfRepairer.looksLikeCiphertext(new byte[]{0x5A, (byte) 0xC8, 0x25, 0x0A, 0x00, 0x13}));
        assertTrue(PdfRepairer.looksLikeCiphertext(new byte[]{0x7F, (byte) 0x9C, 0x78, 0x34}));
    }

    @Test
    void detectsEncryptionFromTrailerOrDictionary() {
        assertTrue(PdfRepairer.declaresEncryption("trailer\n<< /Root 1 0 R /Encrypt 5 0 R >>".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(PdfRepairer.declaresEncryption("5 0 obj\n<< /Filter /Standard /V 2 /R 3 >>".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(PdfRepairer.declaresEncryption("<</Filter/Adobe.PubSec/SubFilter/adbe.pkcs7.s4>>".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PdfRepairer.declaresEncryption("<< /Filter /FlateDecode /Length 12 >>".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PdfRepairer.declaresEncryption("<< /EncryptMetadata false >>".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void trimKeepsOnlyHeaderToLastEof() throws IOException {
        Path source = tempDir.resolve("s.pdf");
        Files.writeString(source, "junk\n%PDF-1.4\nbody\n%%EOF\nmore\n%%EOF\ntrailing garbage", StandardCharsets.US_ASCII);
        Path trimmed = PdfRepairer.trimToPdfSpan(source);
        try {
            assertEquals("%PDF-1.4\nbody\n%%EOF\nmore\n%%EOF\n", Files.readString(trimmed, StandardCharsets.US_ASCII));
        } finally {
            Files.deleteIfExists(trimmed);
        }
    }

    @Test
    void trimReturnsNullWhenNothingToTrim() throws IOException {
        Path source = tempDir.resolve("clean.pdf");
        Files.writeString(source, "%PDF-1.4\nbody\n%%EOF\n", StandardCharsets.US_ASCII);
        assertNull(PdfRepairer.trimToPdfSpan(source));
    }
}
