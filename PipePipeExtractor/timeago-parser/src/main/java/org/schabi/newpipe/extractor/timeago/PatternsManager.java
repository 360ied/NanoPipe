package org.schabi.newpipe.extractor.timeago;

import org.schabi.newpipe.extractor.timeago.patterns.en;
import org.schabi.newpipe.extractor.timeago.patterns.zu;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class PatternsManager {
    private PatternsManager() {
    }

    /**
     * Return the patterns of a language. YouTube is asked for Zulu, so that it does not translate
     * video titles. English is needed for the dates of premieres.
     *
     * @return the patterns, or {@code null} if the language is not supported.
     */
    @Nullable
    public static PatternsHolder getPatterns(@Nonnull final String languageCode) {
        switch (languageCode) {
            case "en":
                return en.getInstance();
            case "zu":
                return zu.getInstance();
            default:
                return null;
        }
    }
}
