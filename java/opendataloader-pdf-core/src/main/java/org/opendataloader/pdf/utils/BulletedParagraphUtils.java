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

import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextLine;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utility class for detecting and processing bulleted paragraphs and list items.
 * Provides methods to identify various bullet and label formats including symbols,
 * numbers, Korean characters, and special Unicode characters.
 */
public class BulletedParagraphUtils {
    private static final String POSSIBLE_LABELS = "∘*+-.=‐‑‒–—―•‣․‧※⁃⁎→↳⇒⇨⇾∙■□▢▣▤▥▦▧▨▩▪▬▭▮▯▰▱▲△▴▵▶▷▸▹►▻▼▽▾▿◀◁◂◃◄◅◆◇◈◉◊○◌◍" +
            "◎●◐◑◒◓◔◕◖◗◘◙◢◣◤◥◦◧◨◩◪◫◬◭◮◯◰◱◲◳◴◵◶◷◸◹◺◻◼◽◾◿★☆☐☑☒☓☛☞♠♡♢♣♤♥♦♧⚪⚫⚬✓✔✕✖✗✘✙✚✛✜✝✞✟✦✧✨❍❏❐❑" +
            "❒❖➔➙➛➜➝➞➟➠➡➢➣➤➥➦➧➨➩➪➭➮➯➱⬛⬜⬝⬞⬟⬠⬡⬢⬣⬤⬥⬦⬧⬨⬩⬪⬫⬬⬭⬮⬯⭐⭑⭒⭓⭔⭕⭖⭗⭘⭙⯀⯁⯂⯃⯄⯅⯆⯇⯈⯌⯍⯎⯏⯐〇" +
            "󰁾󰋪󰋫󰋬󰋭󰋮󰋯󰋰󰋱󰋲󰋳󰋴󰋵󰋶󰋷󰋸󰋹󰋺󰋻󰋼";
    private static final Set<Pattern> BULLET_REGEXES = new HashSet<>();
    private static final Set<String> ARABIC_NUMBER_REGEXES = new HashSet<>();
    /** "Section", "see Fig." or "n =" at the end of a line: the number it asks for comes next. */
    private static final Pattern AWAITS_NUMBER = Pattern.compile("(?:^|.*[\\s(\\[“‘\"'–—-])"
        + "(?:(?:Sections?|Secs?\\.|Figures?|Figs?\\.|Tables?|Tabs?\\.|Chapters?|Chaps?\\.|Equations?|Eqs?\\.|Eqns?\\."
        + "|Theorem|Lemma|Corollary|Proposition|Definition|Algorithm|Appendix|Exercise|Example|Part|Page"
        + "|Hình|Bảng|Chương|Mục|Điều|Khoản|Phần|Trang)"
        + "|(sections?|sec\\.|figures?|figs?\\.|tables?|chapters?|equations?|pages?|pp?\\.|vol\\.|no\\."
        + "|hình|bảng|chương|mục|điều|khoản|trang)|(=))$");
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\d+(?:([.)])(?=\\s|$)|(,)(?!\\d)|(?=[\\s;:]|$))");
    /** Fewer words than this before a line break are a title or a column head, not a sentence. */
    private static final int MIN_WORDS_OF_WRAPPED_LINE = 3;
    private static final String KOREAN_NUMBERS_REGEX = "[가나다라마바사아자차카타파하거너더러머버서어저처커터퍼허고노도로모보소오조초코토포호구누두루무부수우주추쿠투푸후그느드르므브스으즈츠크트프흐기니디리미비시이지치키티피히]";
    /** Regular expression for Korean chapter patterns like 제1장, 제2조, 제3절. */
    public static final String KOREAN_CHAPTER_REGEX = "^(제\\d+[장조절])";

    /**
     * Gets the first character label from a text node.
     *
     * @param semanticTextNode the text node to extract the label from
     * @return the first character of the text node value
     */
    public static String getLabel(SemanticTextNode semanticTextNode) {
        return semanticTextNode.getValue().substring(0, 1);
    }

    /**
     * Checks if a text node starts with a bullet or list marker.
     *
     * @param textNode the text node to check
     * @return true if the first line is bulleted, false otherwise
     */
    public static boolean isBulletedParagraph(SemanticTextNode textNode) {
        return isBulletedLine(textNode.getFirstLine());
    }

    /**
     * Checks if a text line starts with a bullet or list marker.
     *
     * @param textLine the text line to check
     * @return true if the line is bulleted, false otherwise
     */
    public static boolean isBulletedLine(TextLine textLine) {
        if (isLabeledLine(textLine)) {
            return true;
        }
        return false;
    }

    /**
     * Checks if a text line starts with a recognized label character or pattern.
     *
     * @param textLine the text line to check
     * @return true if the line has a recognized label, false otherwise
     */
    public static boolean isLabeledLine(TextLine textLine) {
        String value = textLine.getValue();
        if (value == null || value.isEmpty()) {
            return false;
        }
        char character = value.charAt(0);
        // ".pdf" goes on with the web address of the line above
        boolean isExtension = character == '.' && value.length() > 1 && Character.isLetter(value.charAt(1));
        if (POSSIBLE_LABELS.indexOf(character) != -1 && !isExtension) {
            return true;
        }
        if (textLine.getConnectedLineArtLabel() != null) {
            return true;
        }
        for (Pattern regex : BULLET_REGEXES) {
            if (regex.matcher(value).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if a text line starts with a list label, given the line read before it. The number
     * of a reference broken over two lines ("see Section" / "2. In ...") is not a label.
     *
     * @param previousLine the line read before, may be null
     * @param textLine the text line to check
     * @return true if the line has a recognized label that does not continue the previous line
     */
    public static boolean isLabeledLine(TextLine previousLine, TextLine textLine) {
        return isLabeledLine(textLine) && !startsWithReferenceNumber(previousLine, textLine);
    }

    /**
     * Checks if the number a text line starts with belongs to a sentence that began on the line
     * before: "As shown in Fig." / "3, the characters", "Section" / "2 reviews related work".
     *
     * @param previousLine the line read before, may be null
     * @param textLine the text line to check
     * @return true if the leading number is part of running text rather than a list label
     */
    public static boolean startsWithReferenceNumber(TextLine previousLine, TextLine textLine) {
        if (previousLine == null || textLine.getConnectedLineArtLabel() != null) {
            return false;
        }
        String value = textLine.getValue().trim();
        Matcher number = LEADING_NUMBER.matcher(value);
        if (!number.find()) {
            return false;
        }
        String previousValue = previousLine.getValue().trim();
        if (previousValue.split("\\s+").length < MIN_WORDS_OF_WRAPPED_LINE) {
            return false;
        }
        Matcher reference = AWAITS_NUMBER.matcher(previousValue);
        if (!reference.matches()) {
            return false;
        }
        if (number.group(1) != null && (reference.group(1) != null || LEADING_NUMBER.matcher(previousValue).find())) {
            // "1. Read the next section" / "2. Answer ..." are two items
            return false;
        }
        return !hasRoomFor(previousLine, textLine, number.end());
    }

    /** Whether the line above ends early enough to have held the first characters of the line below. */
    private static boolean hasRoomFor(TextLine previousLine, TextLine textLine, int length) {
        boolean isRightAbove = previousLine.getBottomY() >= textLine.getCenterY()
            && previousLine.getLeftX() < textLine.getRightX() && textLine.getLeftX() < previousLine.getRightX();
        double characterWidth = textLine.getBoundingBox().getWidth() / Math.max(1, textLine.getValue().length());
        return isRightAbove && previousLine.getRightX() + characterWidth * (length + 1) < textLine.getRightX();
    }

    /**
     * Checks if a text node has a connected line art label (graphical bullet).
     *
     * @param textNode the text node to check
     * @return true if the first line has a connected line art label, false otherwise
     */
    public static boolean isBulletedLineArtParagraph(SemanticTextNode textNode) {
        return textNode.getFirstLine().getConnectedLineArtLabel() != null;
    }

    /**
     * Finds the matching regex pattern for a text node's label.
     *
     * @param textNode the text node to analyze
     * @return the matching regex pattern, or null if no pattern matches
     */
    public static String getLabelRegex(SemanticTextNode textNode) {
        String value = textNode.getFirstLine().getValue();
        for (Pattern regex : BULLET_REGEXES) {
            if (regex.matcher(value).find()) {
                return regex.pattern();
            }
        }
        return null;
    }

    static {
        ARABIC_NUMBER_REGEXES.add("^\\d+[ \\.\\]\\)>].*");
        BULLET_REGEXES.add(Pattern.compile("^\\(\\d+\\)"));
        ARABIC_NUMBER_REGEXES.add("^<\\d+>.*");
        ARABIC_NUMBER_REGEXES.add("^\\[\\d+\\].*");
        ARABIC_NUMBER_REGEXES.add("^{\\d+}.*");
        ARABIC_NUMBER_REGEXES.add("^【\\d+】.*");
        BULLET_REGEXES.add(Pattern.compile("^\\d+[\\.\\)]\\s+"));
        BULLET_REGEXES.add(Pattern.compile("^[ㄱㄴㄷㄹㅁㅂㅅㅇㅈㅊㅋㅌㅍㅎ][\\.\\)\\]>]"));
        BULLET_REGEXES.add(Pattern.compile("^" + KOREAN_NUMBERS_REGEX + "\\..+"));
        BULLET_REGEXES.add(Pattern.compile("^" + KOREAN_NUMBERS_REGEX + "[)\\]>]"));
        BULLET_REGEXES.add(Pattern.compile("^" + KOREAN_NUMBERS_REGEX + "(-\\d+)"));
        BULLET_REGEXES.add(Pattern.compile("^\\(" + KOREAN_NUMBERS_REGEX + "\\)"));
        BULLET_REGEXES.add(Pattern.compile("^<" + KOREAN_NUMBERS_REGEX + ">"));
        BULLET_REGEXES.add(Pattern.compile("^\\[" + KOREAN_NUMBERS_REGEX + "\\]"));
        BULLET_REGEXES.add(Pattern.compile("^[{]" + KOREAN_NUMBERS_REGEX + "[}]"));
        BULLET_REGEXES.add(Pattern.compile(KOREAN_CHAPTER_REGEX));
        BULLET_REGEXES.add(Pattern.compile("^법\\.(제\\d+조)"));
        BULLET_REGEXES.add(Pattern.compile("^[\u0049]\\."));//"^[Ⅰ-Ⅻ]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2160-\u216B]"));//"^[Ⅰ-Ⅻ]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2170-\u217B]"));//"^[ⅰ-ⅻ]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2460-\u2473]"));//"^[①-⑳]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2474-\u2487]"));//"^[⑴-⒇]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2488-\u249B]"));//"^[⒈-⒛]"
        BULLET_REGEXES.add(Pattern.compile("^[\u249C-\u24B5]"));//"^[⒜-⒵]"
        BULLET_REGEXES.add(Pattern.compile("^[\u24B6-\u24CF]"));//"^[Ⓐ-Ⓩ]"
        BULLET_REGEXES.add(Pattern.compile("^[\u24D0-\u24E9]"));//"^[ⓐ-ⓩ]"
        BULLET_REGEXES.add(Pattern.compile("^[\u24F5-\u24FE]"));//"^[⓵-⓾]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2776-\u277F]"));//"^[❶-❿]"
        BULLET_REGEXES.add(Pattern.compile("^[\u2780-\u2789]"));//"^[➀-➉]"
        BULLET_REGEXES.add(Pattern.compile("^[\u278A-\u2793]"));//"^[➊-➓]"
        BULLET_REGEXES.add(Pattern.compile("^[\u326E-\u327B]"));//"^[㉮-㉻]"
        BULLET_REGEXES.add(Pattern.compile("^[\uF081-\uF08A]"));//"^[-]"
        BULLET_REGEXES.add(Pattern.compile("^[\uF08C-\uF095]"));//"^[-]"
    }
}
