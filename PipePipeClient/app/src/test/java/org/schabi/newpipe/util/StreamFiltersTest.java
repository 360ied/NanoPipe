package org.schabi.newpipe.util;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.Test;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;

/** Audio track choice when the preferred language is or is not available. */
public class StreamFiltersTest {

    private static AudioStream track(final String id, final String trackId, final String name) {
        return new AudioStream.Builder()
                .setId(id)
                .setContent("https://example.invalid/audio", true)
                .setMediaFormat(MediaFormat.M4A)
                .setAudioTrackId(trackId)
                .setAudioTrackName(name)
                .build();
    }

    private static final AudioStream DUB = track("dub", "de.3", "German");
    private static final AudioStream DEFAULT = track("default", "fr.3", "French (default)");
    private static final AudioStream ORIGINAL = track("original", "en.4", "English original");
    private static final AudioStream UNNAMED = track("unnamed", null, null);

    private static List<String> pick(final String language, final AudioStream... streams) {
        return StreamFilters.filterAudioStreamsByLanguage(Arrays.asList(streams), language)
                .stream().map(AudioStream::getId).collect(Collectors.toList());
    }

    @Test
    public void availableLanguageWins() {
        assertEquals(Collections.singletonList("dub"), pick("de", ORIGINAL, DUB));
    }

    @Test
    public void unavailableLanguageFallsBackToOriginal() {
        assertEquals(Collections.singletonList("original"), pick("ja", DUB, ORIGINAL));
    }

    @Test
    public void originalWinsOverDefaultDub() {
        assertEquals(Collections.singletonList("original"),
                pick("original", DEFAULT, UNNAMED, ORIGINAL));
    }

    @Test
    public void defaultIsUsedWithoutOriginal() {
        assertEquals(Collections.singletonList("default"), pick("original", DUB, DEFAULT));
    }

    @Test
    public void untaggedTracksAreKept() {
        assertEquals(Collections.singletonList("unnamed"), pick("ja", UNNAMED));
    }
}
