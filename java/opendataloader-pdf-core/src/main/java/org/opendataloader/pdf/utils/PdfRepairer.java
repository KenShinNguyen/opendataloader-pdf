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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Rewrites a structurally damaged PDF into a clean temporary copy.
 *
 * <p>veraPDF's parser is a validator: it follows the file's cross-reference
 * data to the letter and gives up when that data is wrong. Real-world PDFs are
 * frequently slightly broken in ways every viewer tolerates — a missing or
 * stale xref table, a {@code startxref} pointing past the end of the file,
 * bytes appended after {@code %%EOF} (download managers, mail gateways),
 * offsets shifted by an editor, or a download cut short. Rejecting those
 * outright is the single most common reason a "normal looking" PDF fails to
 * extract.
 *
 * <p>Apache PDFBox — already on the classpath for the annotated-PDF writer —
 * has a lenient parser that rebuilds the cross-reference table by scanning
 * the file for objects. Loading the file with it and saving it again yields a
 * well-formed copy with a fresh xref, which veraPDF then reads normally. The
 * page content itself is copied untouched, so extraction results match what
 * the original would give if its xref were intact.
 *
 * <p>Encryption is removed from the copy (the password, when one is needed,
 * was already supplied to open it); {@link Result#wasEncrypted()} records the
 * original state so callers can keep enforcing encryption-specific policy.
 * The copy lives in the JVM temp directory and must be removed with
 * {@link Result#delete()} once the document using it is closed.
 */
public final class PdfRepairer {

    private static final Logger LOGGER = Logger.getLogger(PdfRepairer.class.getCanonicalName());

    private PdfRepairer() {
    }

    /**
     * A repaired temporary copy of a PDF.
     */
    public static final class Result {
        private final Path path;
        private final boolean wasEncrypted;

        Result(Path path, boolean wasEncrypted) {
            this.path = path;
            this.wasEncrypted = wasEncrypted;
        }

        /**
         * @return the path of the repaired temporary copy
         */
        public Path getPath() {
            return path;
        }

        /**
         * @return whether the original document was encrypted
         */
        public boolean wasEncrypted() {
            return wasEncrypted;
        }

        /**
         * Deletes the temporary copy. Never throws: a leftover temp file is
         * not worth failing a run over, and the JVM's delete-on-exit hook is
         * registered as a backstop.
         */
        public void delete() {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException e) {
                LOGGER.log(Level.FINE, "Could not delete repaired temp copy " + path, e);
            }
        }
    }

    /**
     * Tries to rebuild {@code source} into a clean temporary PDF.
     *
     * @param source   the damaged PDF
     * @param password the password to open it with, or {@code null}
     * @return the repaired copy
     * @throws InvalidPasswordException if the file needs a password that was
     *         not supplied or is wrong
     * @throws IOException if PDFBox cannot make sense of the file either
     */
    public static Result repair(Path source, String password) throws IOException {
        byte[] bytes = Files.readAllBytes(source);
        boolean declaresEncryption = declaresEncryption(bytes);
        // Bytes after the last %%EOF or before %PDF- (proxy error pages,
        // mail envelopes, download-manager padding) are the most common
        // damage. Cutting them off is the least invasive fix, and it keeps
        // the original trailer — with the /Encrypt and /ID an encrypted file
        // needs — which PDFBox's brute-force reconstruction can lose. So try
        // the trimmed span first and fall back to the whole file.
        Path trimmed = writeTrimmedSpan(bytes);
        IOException failure = null;
        try {
            if (trimmed != null) {
                try {
                    return rebuild(trimmed, password, declaresEncryption);
                } catch (InvalidPasswordException passwordProblem) {
                    throw passwordProblem;
                } catch (IOException e) {
                    failure = e;
                }
            }
            try {
                return rebuild(source, password, declaresEncryption);
            } catch (InvalidPasswordException passwordProblem) {
                throw passwordProblem;
            } catch (IOException e) {
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                throw e;
            }
        } finally {
            if (trimmed != null) {
                Files.deleteIfExists(trimmed);
            }
        }
    }

    private static Result rebuild(Path source, String password, boolean declaresEncryption) throws IOException {
        Path target = Files.createTempFile("opendataloader-repaired-", ".pdf");
        File targetFile = target.toFile();
        targetFile.deleteOnExit();
        boolean success = false;
        // Spill to a temp file rather than holding the whole document in
        // memory: the files that need repair are often the very large ones.
        try (PDDocument document = Loader.loadPDF(source.toFile(), password == null ? "" : password,
                null, null, IOUtils.createTempFileOnlyStreamCache())) {
            boolean encrypted = document.isEncrypted();
            if (declaresEncryption && !encrypted) {
                // The file names an /Encrypt dictionary but the rebuilt
                // document has none: reconstruction lost the trailer, so every
                // string and stream would be read as ciphertext. Failing is
                // better than returning garbage as if it were the content —
                // and it must never let a password-protected file be read
                // without its password.
                throw new IOException("encryption dictionary lost during reconstruction");
            }
            if (encrypted) {
                document.setAllSecurityToBeRemoved(true);
                dropUndecryptedInfoStrings(document);
            }
            if (document.getNumberOfPages() == 0) {
                throw new IOException("no pages could be recovered");
            }
            document.save(targetFile);
            success = true;
            return new Result(target, encrypted);
        } finally {
            if (!success) {
                Files.deleteIfExists(target);
            }
        }
    }

    /**
     * When PDFBox has to reconstruct an encrypted file, it can leave the
     * Info dictionary's strings undecrypted. Ciphertext is effectively random
     * bytes, so it is full of control characters no real title or date
     * contains; such entries are removed so they do not surface as binary
     * noise in the document metadata.
     */
    static void dropUndecryptedInfoStrings(PDDocument document) {
        COSDictionary info = document.getDocumentInformation().getCOSObject();
        List<COSName> garbled = new ArrayList<>();
        for (COSName key : info.keySet()) {
            COSBase value = info.getDictionaryObject(key);
            if (value instanceof COSString && looksLikeCiphertext(((COSString) value).getBytes())) {
                garbled.add(key);
            }
        }
        for (COSName key : garbled) {
            info.removeItem(key);
        }
        if (!garbled.isEmpty()) {
            LOGGER.log(Level.FINE, "Dropped undecrypted document information entries: {0}", garbled);
        }
    }

    static boolean looksLikeCiphertext(byte[] bytes) {
        boolean utf16 = bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF;
        if (utf16) {
            return false;
        }
        for (byte b : bytes) {
            int c = b & 0xFF;
            // Line breaks are rejected too: a title or date never holds one,
            // and short ciphertexts often contain no other control byte.
            if ((c < 0x20 && c != '\t') || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * Copies the bytes from the first {@code %PDF-} to the end of the last
     * {@code %%EOF} into a temp file.
     *
     * @return the trimmed copy, or {@code null} if there is nothing to trim
     */
    static Path trimToPdfSpan(Path source) throws IOException {
        return writeTrimmedSpan(Files.readAllBytes(source));
    }

    private static Path writeTrimmedSpan(byte[] bytes) throws IOException {
        int start = indexOf(bytes, HEADER, 0);
        int eof = lastIndexOf(bytes, EOF_MARKER);
        if (start < 0 || eof < 0 || eof < start) {
            return null;
        }
        int end = eof + EOF_MARKER.length;
        if (start == 0 && end >= bytes.length - 2) {
            return null;
        }
        Path trimmed = Files.createTempFile("opendataloader-trimmed-", ".pdf");
        trimmed.toFile().deleteOnExit();
        try (OutputStream out = Files.newOutputStream(trimmed)) {
            out.write(bytes, start, end - start);
            out.write('\n');
        }
        return trimmed;
    }

    private static final byte[] HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] EOF_MARKER = "%%EOF".getBytes(StandardCharsets.US_ASCII);
    /**
     * An /Encrypt reference (trailer or xref stream), or the encryption
     * dictionary itself — the only dictionaries whose /Filter names a
     * security handler rather than a stream filter. The dictionary check
     * matters when the trailer is the part that was lost.
     */
    private static final Pattern ENCRYPTION_MARKER =
        Pattern.compile("/Encrypt\\b|/Filter\\s*/(?:Standard|Adobe\\.PubSec)\\b");

    static boolean declaresEncryption(byte[] bytes) {
        // ISO-8859-1 maps every byte to one char, so offsets and binary
        // stream data survive the conversion unchanged.
        return ENCRYPTION_MARKER.matcher(new String(bytes, StandardCharsets.ISO_8859_1)).find();
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = from; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, byte[] pattern) {
        outer:
        for (int i = data.length - pattern.length; i >= 0; i--) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
