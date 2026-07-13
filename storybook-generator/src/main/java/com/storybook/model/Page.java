package com.storybook.model;

public class Page {
    private final int number;
    private final String text;
    private final String imagePrompt;

    public Page(int number, String text, String imagePrompt) {
        this.number = number;
        this.text = text;
        this.imagePrompt = imagePrompt;
    }

    public int getNumber() {
        return number;
    }

    public String getText() {
        return text;
    }

    public String getImagePrompt() {
        return imagePrompt;
    }
}
