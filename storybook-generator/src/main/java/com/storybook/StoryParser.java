package com.storybook;

import com.storybook.model.Page;
import com.storybook.model.Story;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the storybook_kitchen_10_stories.md format:
 *
 *   ## Story 1: Title Here
 *   **Theme: Something**
 *   **Book Title: Title Here**
 *   *Cover prompt: description...*
 *
 *   **Page 1**
 *   Paragraph text...
 *
 *   *Image prompt: description...*
 */
public class StoryParser {

    private static final Pattern STORY_HEADER = Pattern.compile("^##\\s*Story\\s+(\\d+):\\s*(.+)$");
    private static final Pattern THEME_LINE = Pattern.compile("^\\*\\*Theme:\\s*(.+?)\\*\\*$");
    private static final Pattern BOOK_TITLE_LINE = Pattern.compile("^\\*\\*Book Title:\\s*(.+?)\\*\\*$");
    private static final Pattern COVER_PROMPT_LINE = Pattern.compile("^\\*Cover prompt:\\s*(.+?)\\*?$");
    private static final Pattern PAGE_HEADER = Pattern.compile("^\\*\\*Page\\s+(\\d+)\\*\\*$");
    private static final Pattern IMAGE_PROMPT_LINE = Pattern.compile("^\\*Image prompt:\\s*(.+?)\\*?$");

    public List<Story> parse(Path mdFile) throws IOException {
        List<String> lines = Files.readAllLines(mdFile);
        List<Story> stories = new ArrayList<>();

        Story currentStory = null;
        Integer currentPageNumber = null;
        StringBuilder pageText = new StringBuilder();
        String imagePrompt = null;

        for (String rawLine : lines) {
            String line = rawLine.trim();

            Matcher storyMatcher = STORY_HEADER.matcher(line);
            Matcher themeMatcher = THEME_LINE.matcher(line);
            Matcher bookTitleMatcher = BOOK_TITLE_LINE.matcher(line);
            Matcher coverPromptMatcher = COVER_PROMPT_LINE.matcher(line);
            Matcher pageMatcher = PAGE_HEADER.matcher(line);
            Matcher promptMatcher = IMAGE_PROMPT_LINE.matcher(line);

            if (storyMatcher.matches()) {
                flushPage(currentStory, currentPageNumber, pageText, imagePrompt);
                pageText = new StringBuilder();
                imagePrompt = null;
                currentPageNumber = null;

                currentStory = new Story(Integer.parseInt(storyMatcher.group(1)), storyMatcher.group(2).trim(), null);
                stories.add(currentStory);
            } else if (themeMatcher.matches() && currentStory != null && currentStory.getPages().isEmpty()) {
                currentStory.setTheme(themeMatcher.group(1).trim());
            } else if (bookTitleMatcher.matches() && currentStory != null && currentStory.getPages().isEmpty()) {
                currentStory.setBookTitle(bookTitleMatcher.group(1).trim());
            } else if (coverPromptMatcher.matches() && currentStory != null && currentStory.getPages().isEmpty()) {
                String prompt = coverPromptMatcher.group(1).trim();
                if (prompt.endsWith("*")) {
                    prompt = prompt.substring(0, prompt.length() - 1).trim();
                }
                currentStory.setCoverPrompt(prompt);
            } else if (pageMatcher.matches()) {
                flushPage(currentStory, currentPageNumber, pageText, imagePrompt);
                pageText = new StringBuilder();
                imagePrompt = null;
                currentPageNumber = Integer.parseInt(pageMatcher.group(1));
            } else if (promptMatcher.matches()) {
                String prompt = promptMatcher.group(1).trim();
                if (prompt.endsWith("*")) {
                    prompt = prompt.substring(0, prompt.length() - 1).trim();
                }
                imagePrompt = prompt;
            } else if (!line.isEmpty() && !line.equals("---") && currentPageNumber != null) {
                if (pageText.length() > 0) {
                    pageText.append(' ');
                }
                pageText.append(line);
            }
        }
        flushPage(currentStory, currentPageNumber, pageText, imagePrompt);

        return stories;
    }

    private void flushPage(Story story, Integer pageNumber, StringBuilder text, String imagePrompt) {
        if (story == null || pageNumber == null) {
            return;
        }
        if (text.length() == 0 && imagePrompt == null) {
            return;
        }
        story.addPage(new Page(pageNumber, text.toString().trim(), imagePrompt == null ? "" : imagePrompt));
    }
}
