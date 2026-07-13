package com.storybook.character;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Heuristically counts distinct animal characters mentioned in a page's image
 * prompt. Image prompts in this project never use character names (they say
 * "a small squirrel", not "Pippa"), so distinct-character detection is done
 * by matching known animal-type words instead.
 *
 * This drives the choice between the character-consistent IPAdapter workflow
 * (best on solo/main-character shots) and the plain SDXL workflow (needed
 * once a second character enters the frame - see README for why).
 */
public class CharacterClassifier {

    private static final Set<String> ANIMAL_WORDS = Set.of(
        "squirrel", "mouse", "chipmunk", "elephant", "goat", "turtle", "tortoise",
        "bird", "wren", "rabbit", "bunny", "raccoon", "fox", "otter", "hedgehog",
        "porcupine", "toad", "bear", "caterpillar", "butterfly", "ladybug", "ant",
        "beetle", "frog", "duck", "owl", "deer", "badger", "mole", "weasel", "crow",
        "sparrow", "goose", "snail"
    );

    public Set<String> distinctCharacters(String imagePrompt) {
        Set<String> found = new LinkedHashSet<>();
        String lower = imagePrompt.toLowerCase();
        for (String word : ANIMAL_WORDS) {
            if (Pattern.compile("\\b" + word + "s?\\b").matcher(lower).find()) {
                found.add(word);
            }
        }
        return found;
    }

    /**
     * True only when exactly one known animal word is mentioned. Zero matches
     * usually means a generic group phrase ("small woodland animals",
     * "friends") rather than a clean solo shot, so those are treated as
     * multi-character too rather than defaulting to IPAdapter.
     */
    public boolean isSoloCharacterPage(String imagePrompt) {
        return distinctCharacters(imagePrompt).size() == 1;
    }
}
