package org.schabi.newpipe.settings;

import androidx.annotation.NonNull;
import androidx.annotation.XmlRes;
import androidx.fragment.app.Fragment;

import org.schabi.newpipe.R;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Knows which preferences XML resource belongs to which settings fragment.
 */
final class SettingsResourceRegistry {
    private static final Map<Class<? extends Fragment>, Integer> PREFERENCES = new HashMap<>();

    static {
        PREFERENCES.put(MainSettingsFragment.class, R.xml.main_settings);
        PREFERENCES.put(AppearanceSettingsFragment.class, R.xml.appearance_settings);
        PREFERENCES.put(ContentSettingsFragment.class, R.xml.content_settings);
        PREFERENCES.put(DebugSettingsFragment.class, R.xml.debug_settings);
        PREFERENCES.put(DownloadSettingsFragment.class, R.xml.download_settings);
        PREFERENCES.put(HistorySettingsFragment.class, R.xml.history_settings);
        PREFERENCES.put(NotificationsSettingsFragment.class, R.xml.notifications_settings);
        PREFERENCES.put(PlayerNotificationSettingsFragment.class, R.xml.player_notification_settings);
        PREFERENCES.put(VideoAudioSettingsFragment.class, R.xml.video_audio_settings);
        PREFERENCES.put(GestureSettingsFragment.class, R.xml.gesture_settings);
        PREFERENCES.put(AdvancedSettingsFragment.class, R.xml.advanced_settings);
        PREFERENCES.put(BackupSettingsFragment.class, R.xml.backup_settings);
        PREFERENCES.put(ExoPlayerSettingsFragment.class, R.xml.exoplayer_settings);
        PREFERENCES.put(SponsorBlockSettingsFragment.class, R.xml.sponsor_block_settings);
        PREFERENCES.put(SponsorBlockCategoriesSettingsFragment.class, R.xml.sponsor_block_category_settings);
        PREFERENCES.put(FilterSettingsFragment.class, R.xml.filter_settings);
    }

    private SettingsResourceRegistry() {
    }

    @XmlRes
    static int getPreferencesResId(@NonNull final Class<? extends Fragment> fragmentClass) {
        return Objects.requireNonNull(PREFERENCES.get(fragmentClass),
                () -> "No preferences registered for " + fragmentClass);
    }
}
