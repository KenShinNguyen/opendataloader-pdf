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
package org.opendataloader.pdf.markdown;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** annotations.pdf keeps links, a filled form and comments beside its page text. */
class AnnotationOutputIntegrationTest {

    @TempDir
    Path tempDir;

    private String convert(String mode, List<Integer> pages, boolean sanitize) throws IOException {
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateJSON(false);
        config.setGenerateMarkdown(true);
        config.setAnnotationOutput(mode);
        config.getFilterConfig().setFilterSensitiveData(sanitize);
        if (!pages.isEmpty()) {
            config.setPages(String.valueOf(pages.get(0)));
        }
        DocumentProcessor.processFile("src/test/resources/annotations.pdf", config);
        return Files.readString(tempDir.resolve("annotations.md"));
    }

    @Test
    void isOffByDefaultAndRejectsUnknownModes() throws IOException {
        assertEquals(Config.ANNOTATION_OUTPUT_OFF, new Config().getAnnotationOutput());
        String markdown = convert(null, List.of(), false);
        assertFalse(markdown.contains("example.org/handbook"));
        assertFalse(markdown.contains("PDF annotations"));
        assertThrows(IllegalArgumentException.class, () -> new Config().setAnnotationOutput("all"));
    }

    @Test
    void inlinePlacesOnlyUnambiguousLinks() throws IOException {
        String markdown = convert("inline", List.of(), false);
        assertTrue(markdown.contains("in the [project handbook](<https://example.org/handbook?a=1&b=2>) for"));
        // "here" occurs twice: guessing could attach the wrong address.
        assertTrue(markdown.contains("Read more here about the first study, or here about the second"));
        assertTrue(markdown.contains("- [here](<https://example.org/first>)\n- [here](<https://example.org/second>)\n"));
        // An address already printed on the page is not repeated.
        assertFalse(markdown.contains("](<https://www.example.org/>)"));
    }

    @Test
    void listKeepsThePageTextUntouched() throws IOException {
        String plain = convert("off", List.of(), false);
        String markdown = convert("list", List.of(), false);
        String withoutLists = markdown.replaceFirst("(?s)<!-- PDF annotations: page 1 -->.*?(?=The second page)", "");
        assertEquals(plain, withoutLists);
        assertTrue(markdown.contains("- [project handbook](<https://example.org/handbook?a=1&b=2>)"));
    }

    @Test
    void writesFormValuesAndVisibleCommentsOnly() throws IOException {
        String markdown = convert("list", List.of(), false);
        assertTrue(markdown.contains("- Full name: Nguyen Van An\n- Access code: (password)\n- Remarks:\n"
                + "- [x] I agree\n- [ ] Send news\n- Country: Viet Nam\n"), markdown);
        assertTrue(markdown.contains("- Highlight (Lan): \u201Cneeds a source\u201D \u2014 Cite the 2024 survey"));
        assertTrue(markdown.contains("- FreeText: Draft, not for release"));
        assertFalse(markdown.contains("hunter2"));
        assertFalse(markdown.contains("Hidden instruction"));
    }

    @Test
    void followsPageSelectionAndSanitizing() throws IOException {
        assertFalse(convert("list", List.of(2), false).contains("PDF annotations"));
        assertFalse(convert("list", List.of(), true).contains("example.org/handbook"));
    }

    @Test
    void neverMakesScriptsClickableOrLinksInsideHeadings() {
        MarkdownAnnotations.Page page = new MarkdownAnnotations.Page();
        page.links.add(new MarkdownAnnotations.Link("javascript:alert(1)", "Run it"));
        page.links.add(new MarkdownAnnotations.Link("https://a.org/x|y", "Methods"));
        String markdown = MarkdownAnnotations.apply(page, true, 0, "# Methods\n\nRun it now.\n\n");
        assertTrue(markdown.startsWith("# Methods\n\nRun it now.\n\n"));
        assertTrue(markdown.contains("- Run it: `javascript:alert(1)`"));
        assertTrue(markdown.contains("- [Methods](<https://a.org/x%7Cy>)"));
    }
}
