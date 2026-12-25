package org.schabi.newpipe.settings;

import android.os.Bundle;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;

public class MainSettingsFragment extends BasePreferenceFragment {
    public static final boolean DEBUG = MainActivity.DEBUG;

    @Override
    public void onCreatePreferences(final Bundle savedInstanceState, final String rootKey) {
        addPreferencesFromResourceRegistry();

        // Check if the app is updatable
//        if (!ReleaseVersionUtil.isReleaseApk()) {
//            getPreferenceScreen().removePreference(
//                    findPreference(getString(R.string.update_pref_screen_key)));
//
//            defaultPreferences.edit().putBoolean(getString(R.string.update_app_key), false).apply();
//        }

        // Hide debug preferences in RELEASE build variant
        if (!DEBUG) {
            getPreferenceScreen().removePreference(
                    findPreference(getString(R.string.debug_pref_screen_key)));
        }
    }
}
