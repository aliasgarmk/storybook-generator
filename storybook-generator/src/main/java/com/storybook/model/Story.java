package com.storybook.model;

import java.util.ArrayList;
import java.util.List;

public class Story {
    private final int number;
    private final String title;
    private String theme;
    private String bookTitle;
    private String coverPrompt;
    private final List<Page> pages = new ArrayList<>();

    public Story(int number, String title, String theme) {
        this.number = number;
        this.title = title;
        this.theme = theme;
    }

    public int getNumber() {
        return number;
    }

    public String getTitle() {
        return title;
    }

    public String getTheme() {
        return theme;
    }

    public void setTheme(String theme) {
        this.theme = theme;
    }

    public String getBookTitle() {
        return bookTitle;
    }

    public void setBookTitle(String bookTitle) {
        this.bookTitle = bookTitle;
    }

    public String getCoverPrompt() {
        return coverPrompt;
    }

    public void setCoverPrompt(String coverPrompt) {
        this.coverPrompt = coverPrompt;
    }

    public List<Page> getPages() {
        return pages;
    }

    public void addPage(Page page) {
        pages.add(page);
    }

    /** A filesystem-safe folder name like "01_Pippa_and_the_Last_Acorn". */
    public String slug() {
        String cleaned = title.replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        return String.format("%02d_%s", number, cleaned);
    }

    /**
     * A filesystem-safe, human-readable filename (no extension), e.g. "Pippa and the
     * Last Acorn" - unlike {@link #slug()}, this preserves spaces/punctuation and isn't
     * zero-padded, for a shareable per-book PDF filename.
     */
    public String bookBaseName() {
        String base = (bookTitle != null && !bookTitle.isBlank()) ? bookTitle : title;
        String cleaned = base.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        return cleaned.isEmpty() ? slug() : cleaned;
    }
}
