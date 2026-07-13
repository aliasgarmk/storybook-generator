package com.storybook.compose;

import java.awt.FontMetrics;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared word-wrapping helper used by both {@link PageComposer} (story text
 * bands) and {@link CoverComposer} (title wrapping).
 */
public class TextLayout {

    private TextLayout() {
    }

    public static List<String> wrapText(String text, FontMetrics fm, int maxWidth) {
        List<String> lines = new ArrayList<>();
        StringBuilder currentLine = new StringBuilder();

        for (String word : text.split("\\s+")) {
            String candidate = currentLine.isEmpty() ? word : currentLine + " " + word;
            if (fm.stringWidth(candidate) > maxWidth && !currentLine.isEmpty()) {
                lines.add(currentLine.toString());
                currentLine = new StringBuilder(word);
            } else {
                currentLine = new StringBuilder(candidate);
            }
        }
        if (!currentLine.isEmpty()) {
            lines.add(currentLine.toString());
        }
        return lines;
    }
}
