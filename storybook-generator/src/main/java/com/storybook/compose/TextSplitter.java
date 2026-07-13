package com.storybook.compose;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Splits a page's story text into two roughly equal halves on sentence boundaries. */
public class TextSplitter {

    // Split after ., !, or ? that is followed by whitespace, but not inside quotes-only heuristics.
    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("(?<=[.!?])\\s+");

    public record Halves(String top, String bottom) {
    }

    public Halves split(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return new Halves("", "");
        }

        List<String> sentences = new ArrayList<>();
        Matcher matcher = SENTENCE_BOUNDARY.matcher(trimmed);
        int lastEnd = 0;
        while (matcher.find()) {
            sentences.add(trimmed.substring(lastEnd, matcher.start()).trim());
            lastEnd = matcher.end();
        }
        sentences.add(trimmed.substring(lastEnd).trim());

        if (sentences.size() == 1) {
            return splitSingleSentenceByWords(sentences.get(0));
        }

        int totalWords = countWords(trimmed);
        StringBuilder top = new StringBuilder();
        int wordsSoFar = 0;
        int splitIndex = sentences.size();
        for (int i = 0; i < sentences.size(); i++) {
            int sentenceWords = countWords(sentences.get(i));
            if (wordsSoFar > 0 && wordsSoFar + sentenceWords > (totalWords + 1) / 2) {
                splitIndex = i;
                break;
            }
            if (top.length() > 0) {
                top.append(' ');
            }
            top.append(sentences.get(i));
            wordsSoFar += sentenceWords;
        }

        StringBuilder bottom = new StringBuilder();
        for (int i = splitIndex; i < sentences.size(); i++) {
            if (bottom.length() > 0) {
                bottom.append(' ');
            }
            bottom.append(sentences.get(i));
        }

        if (bottom.length() == 0) {
            // Only one sentence dominated the whole page; fall back to a word-based split.
            return splitSingleSentenceByWords(trimmed);
        }

        return new Halves(top.toString(), bottom.toString());
    }

    private Halves splitSingleSentenceByWords(String text) {
        String[] words = text.split("\\s+");
        int half = (words.length + 1) / 2;
        String top = String.join(" ", java.util.Arrays.copyOfRange(words, 0, half));
        String bottom = String.join(" ", java.util.Arrays.copyOfRange(words, half, words.length));
        return new Halves(top, bottom);
    }

    private int countWords(String text) {
        if (text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }
}
