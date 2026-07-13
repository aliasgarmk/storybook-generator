package com.storybook.scene;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-story state shared across all of a story's pages: where its cached
 * assets live on disk, and an in-memory cache of secondary-character
 * reference filenames (already uploaded to ComfyUI) discovered so far.
 */
public class StoryContext {

    private final int storyNumber;
    private final Path storyDir;
    private final boolean force;
    private final Map<String, String> secondaryReferenceFilenames = new HashMap<>();

    public StoryContext(int storyNumber, Path storyDir, boolean force) {
        this.storyNumber = storyNumber;
        this.storyDir = storyDir;
        this.force = force;
    }

    public int storyNumber() {
        return storyNumber;
    }

    public Path storyDir() {
        return storyDir;
    }

    public boolean force() {
        return force;
    }

    public String getCachedReference(String characterType) {
        return secondaryReferenceFilenames.get(characterType);
    }

    public void cacheReference(String characterType, String uploadedFilename) {
        secondaryReferenceFilenames.put(characterType, uploadedFilename);
    }
}
