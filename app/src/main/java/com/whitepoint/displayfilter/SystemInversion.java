package com.whitepoint.displayfilter;

import android.content.Context;
import android.database.ContentObserver;
import android.provider.Settings;

final class SystemInversion {
    static final String SETTINGS_ACTION = "android.settings.COLOR_INVERSION_SETTINGS";
    private static final String ENABLED = Settings.Secure.ACCESSIBILITY_DISPLAY_INVERSION_ENABLED;

    private SystemInversion() {}

    static boolean isEnabled(Context context) {
        return Settings.Secure.getInt(context.getContentResolver(), ENABLED, 0) == 1;
    }

    static void observe(Context context, ContentObserver observer) {
        context.getContentResolver().registerContentObserver(Settings.Secure.getUriFor(ENABLED), false, observer);
    }
}
