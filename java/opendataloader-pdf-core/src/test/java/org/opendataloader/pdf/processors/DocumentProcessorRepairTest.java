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

import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.exceptions.InvalidPdfFileException;
import org.opendataloader.pdf.hybrid.HybridClientFactory;
import org.verapdf.exceptions.InvalidPasswordException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structurally damaged but otherwise intact PDFs — the kind every viewer opens
 * — must extract instead of being rejected because veraPDF cannot follow
 * their cross-reference data.
 */
class DocumentProcessorRepairTest {

    private static final String FIRST_PAGE_TEXT = "Quarterly revenue grew in every region.";
    private static final String SECOND_PAGE_TEXT = "Operating costs fell after the merger.";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        HybridClientFactory.shutdown();
    }

    @Test
    void extractsPdfWithGarbageAfterEof() throws IOException {
        byte[] pdf = samplePdf(null, null);
        byte[] garbage = "\n<html>proxy error page</html>\n".repeat(60).getBytes(StandardCharsets.US_ASCII);
        assertExtracts(write("trailing-garbage.pdf", concat(pdf, garbage)), null);
    }

    @Test
    void extractsCompressedPdfWithGarbageAfterEof() throws IOException {
        // Object streams + xref stream (PDF 1.5+): the layout most modern
        // producers write.
        byte[] pdf = samplePdf(null, null, CompressParameters.DEFAULT_COMPRESSION);
        byte[] garbage = "\n<html>proxy error page</html>\n".repeat(60).getBytes(StandardCharsets.US_ASCII);
        assertExtracts(write("compressed-trailing-garbage.pdf", concat(pdf, garbage)), null);
    }

    @Test
    void extractsPdfWithoutXrefTable() throws IOException {
        byte[] pdf = samplePdf(null, null);
        int xref = lastIndexOf(pdf, "\nxref") + 1;
        assertExtracts(write("no-xref.pdf", Arrays.copyOf(pdf, xref)), null);
    }

    @Test
    void extractsPdfWithStartxrefPastEndOfFile() throws IOException {
        byte[] pdf = samplePdf(null, null);
        int startxref = lastIndexOf(pdf, "startxref");
        byte[] broken = concat(Arrays.copyOf(pdf, startxref),
            "startxref\n99999999\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));
        assertExtracts(write("bad-startxref.pdf", broken), null);
    }

    @Test
    void extractsPdfWithShiftedObjectOffsets() throws IOException {
        byte[] pdf = samplePdf(null, null);
        int firstLineEnd = indexOf(pdf, "\n") + 1;
        byte[] padding = ("%" + "x".repeat(400) + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] shifted = concat(Arrays.copyOf(pdf, firstLineEnd),
            concat(padding, Arrays.copyOfRange(pdf, firstLineEnd, pdf.length)));
        assertExtracts(write("shifted.pdf", shifted), null);
    }

    @Test
    void extractsPdfWithEnvelopeHeadersBeforeMagicNumber() throws IOException {
        byte[] pdf = samplePdf(null, null);
        byte[] envelope = "Content-Type: application/pdf\r\n".repeat(80).getBytes(StandardCharsets.US_ASCII);
        assertExtracts(write("envelope.pdf", concat(envelope, pdf)), null);
    }

    @Test
    void damagedUserPasswordPdfNeedsPasswordAndOpensWithIt() throws IOException {
        byte[] pdf = samplePdf("user", "owner");
        byte[] garbage = "\n<garbage/>".repeat(200).getBytes(StandardCharsets.US_ASCII);
        Path file = write("damaged-encrypted.pdf", concat(pdf, garbage));

        assertThrows(InvalidPasswordException.class,
            () -> DocumentProcessor.processFile(file.toString(), textConfig(null)));
        assertExtracts(file, "user");
    }

    @Test
    void damagedEncryptedPdfStillRefusesTaggedPdfOutput() throws IOException {
        byte[] pdf = samplePdf("", "owner");
        byte[] garbage = "\n<garbage/>".repeat(200).getBytes(StandardCharsets.US_ASCII);
        Path file = write("damaged-owner-only.pdf", concat(pdf, garbage));
        assertExtracts(file, null);
        Config config = textConfig(null);
        config.setGenerateTaggedPDF(true);

        assertThrows(org.opendataloader.pdf.exceptions.EncryptedTaggedPdfNotSupportedException.class,
            () -> DocumentProcessor.processFile(file.toString(), config));
    }

    @Test
    void encryptedPdfThatLostItsTrailerIsRejectedNotReadAsCiphertext() throws IOException {
        // Without the trailer the /Encrypt reference is gone; a naive rebuild
        // would treat the file as unencrypted and "extract" ciphertext.
        byte[] pdf = samplePdf("", "owner");
        Path file = write("encrypted-no-trailer.pdf", Arrays.copyOf(pdf, lastIndexOf(pdf, "\nxref") + 1));

        assertThrows(InvalidPdfFileException.class,
            () -> DocumentProcessor.processFile(file.toString(), textConfig(null)));
    }

    @Test
    void garbageWithPdfHeaderIsStillRejected() throws IOException {
        byte[] junk = new byte[4096];
        Arrays.fill(junk, (byte) 'q');
        Path file = write("junk.pdf", concat("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), junk));

        InvalidPdfFileException thrown = assertThrows(InvalidPdfFileException.class,
            () -> DocumentProcessor.processFile(file.toString(), textConfig(null)));
        assertTrue(thrown.getMessage().contains("corrupted or truncated"), thrown.getMessage());
    }

    @Test
    void repairedTempCopyIsDeletedAfterProcessing() throws IOException {
        byte[] pdf = samplePdf(null, null);
        Path file = write("cleanup.pdf", Arrays.copyOf(pdf, lastIndexOf(pdf, "\nxref") + 1));
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));

        long before = countRepairedCopies(tmp);
        DocumentProcessor.processFile(file.toString(), textConfig(null));
        assertEquals(before, countRepairedCopies(tmp), "repaired temp copy must be removed");
    }

    private void assertExtracts(Path file, String password) throws IOException {
        Config config = textConfig(password);
        DocumentProcessor.processFile(file.toString(), config);
        String name = file.getFileName().toString();
        Path text = tempDir.resolve("out").resolve(name.substring(0, name.length() - 4) + ".txt");
        assertTrue(Files.exists(text), "text output must exist for " + name);
        String content = Files.readString(text);
        assertTrue(content.contains(FIRST_PAGE_TEXT), "page 1 text missing: " + content);
        assertTrue(content.contains(SECOND_PAGE_TEXT), "page 2 text missing: " + content);
    }

    private Config textConfig(String password) {
        Config config = new Config();
        config.setOutputFolder(tempDir.resolve("out").toString());
        config.setGenerateText(true);
        config.setGenerateJSON(false);
        if (password != null) {
            config.setPassword(password);
        }
        return config;
    }

    private static long countRepairedCopies(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().startsWith("opendataloader-repaired-")).count();
        }
    }

    private static byte[] samplePdf(String userPassword, String ownerPassword) throws IOException {
        return samplePdf(userPassword, ownerPassword, CompressParameters.NO_COMPRESSION);
    }

    private static byte[] samplePdf(String userPassword, String ownerPassword, CompressParameters compression)
            throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int page = 1; page <= 2; page++) {
                PDPage pdPage = new PDPage();
                document.addPage(pdPage);
                try (PDPageContentStream stream = new PDPageContentStream(document, pdPage)) {
                    // Distinct body text per page, mid-page: identical lines
                    // at the same spot on every page read as a running header.
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(72, 450);
                    stream.showText(page == 1 ? FIRST_PAGE_TEXT : SECOND_PAGE_TEXT);
                    stream.newLineAtOffset(0, -16);
                    stream.showText(page == 1 ? "Alpha bravo charlie delta echo." : "Foxtrot golf hotel india juliet.");
                    stream.endText();
                }
            }
            if (ownerPassword != null) {
                StandardProtectionPolicy policy = new StandardProtectionPolicy(ownerPassword,
                    userPassword == null ? "" : userPassword, new AccessPermission());
                policy.setEncryptionKeyLength(128);
                document.protect(policy);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out, compression);
            return out.toByteArray();
        }
    }

    private Path write(String name, byte[] bytes) throws IOException {
        Path file = tempDir.resolve(name);
        Files.write(file, bytes);
        return file;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    private static int indexOf(byte[] data, String needle) {
        return new String(data, StandardCharsets.ISO_8859_1).indexOf(needle);
    }

    private static int lastIndexOf(byte[] data, String needle) {
        return new String(data, StandardCharsets.ISO_8859_1).lastIndexOf(needle);
    }
}
