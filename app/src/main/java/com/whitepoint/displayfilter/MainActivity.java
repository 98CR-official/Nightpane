package com.whitepoint.displayfilter;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    static final String ACTION_START_FROM_TILE = "com.whitepoint.displayfilter.START_FROM_TILE";
    private static final int REQUEST_SHARE_APP = 4;
    private static final int BACKGROUND = 0xFF11121B;
    private static final int INK = 0xFFF3F0FC;
    private static final int MUTED = 0xFFB7B5CB;
    private static final int ACCENT = 0xFFCDC3FF;
    private static final int ACTIVE = 0xFFA0DBC9;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static MainActivity focusedSetup;

    private final Runnable refreshStatus = this::updateStatus;
    private final ContentObserver inversionObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            updateStatus();
        }
    };

    private Button primary;
    private Button stop;
    private TextView status;
    private TextView guidance;
    private GradientDrawable indicator;
    private boolean waitingForShare;
    private boolean waitingForOverlay;
    private boolean startOnFocus;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null) {
            receiveTileRequest(getIntent());
        } else {
            waitingForShare = state.getBoolean("waiting");
            waitingForOverlay = state.getBoolean("waiting_for_overlay");
            startOnFocus = state.getBoolean("start_on_focus");
        }

        LinearLayout root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });
        setContentView(root);
        int gutter = dp(Math.max(22, (getResources().getConfiguration().screenWidthDp - 536) / 2f));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout content = column();
        content.setPadding(gutter, dp(14), gutter, dp(18));
        scroll.addView(content);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_nightpane);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        iconParams.setMarginEnd(dp(9));
        header.addView(icon, iconParams);
        TextView brand = text(getString(R.string.app_name), 22, INK, true);
        brand.setLetterSpacing(-0.025f);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));

        ImageButton menu = new ImageButton(this);
        menu.setImageResource(R.drawable.ic_more_vert);
        menu.setContentDescription("More options");
        menu.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2AFFFFFF),
                rounded(0xFF222333, 15), null));
        menu.setOnClickListener(view -> showMenu(view));
        header.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
        content.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView title = text("Darken an app", 37, INK, true);
        title.setLetterSpacing(-0.04f);
        title.setAccessibilityHeading(true);
        add(content, title, 30);
        add(content, text("Pick an app and keep its dark view as you switch around.", 16, MUTED, false), 4);

        InversionPreview preview = new InversionPreview(this);
        int previewHeight = getResources().getConfiguration().screenHeightDp < 650 ? 170 : 216;
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(-1, dp(previewHeight));
        previewParams.topMargin = dp(25);
        content.addView(preview, previewParams);

        LinearLayout captions = new LinearLayout(this);
        TextView original = text("Original", 13, MUTED, true);
        TextView filtered = text("Filtered", 13, ACCENT, true);
        filtered.setGravity(Gravity.END);
        captions.addView(original, new LinearLayout.LayoutParams(0, -2, 1));
        captions.addView(filtered, new LinearLayout.LayoutParams(0, -2, 1));
        add(content, captions, 8);

        View rule = new View(this);
        rule.setBackgroundColor(0xFF2A2B3B);
        root.addView(rule, new LinearLayout.LayoutParams(-1, dp(1)));

        LinearLayout dock = column();
        dock.setPadding(gutter, dp(13), gutter, dp(15));
        root.addView(dock, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        View light = new View(this);
        indicator = rounded(MUTED, 8);
        light.setBackground(indicator);
        LinearLayout.LayoutParams lightParams = new LinearLayout.LayoutParams(dp(8), dp(8));
        lightParams.setMarginEnd(dp(9));
        statusRow.addView(light, lightParams);
        status = text("", 15, INK, true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        dock.addView(statusRow);
        guidance = text("", 13, MUTED, false);
        add(dock, guidance, 3);

        primary = new Button(this);
        primary.setAllCaps(false);
        primary.setTypeface(MEDIUM);
        primary.setTextSize(16);
        primary.setTextColor(0xFF211934);
        primary.setMinHeight(dp(56));
        primary.setPadding(dp(16), dp(8), dp(16), dp(8));
        GradientDrawable buttonFill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFDDD3FF, 0xFFB9ABFA});
        buttonFill.setCornerRadius(dp(19));
        primary.setBackground(new RippleDrawable(ColorStateList.valueOf(0x363E296A), buttonFill, null));
        primary.setOnClickListener(view -> primaryAction());
        add(dock, primary, 12);

        stop = new Button(this);
        stop.setAllCaps(false);
        stop.setTypeface(MEDIUM);
        stop.setTextSize(14);
        stop.setTextColor(MUTED);
        stop.setMinHeight(dp(48));
        stop.setBackground(new RippleDrawable(ColorStateList.valueOf(0x29FFFFFF), null,
                rounded(Color.WHITE, 15)));
        stop.setText("End share");
        stop.setOnClickListener(view -> LiveFilterSession.stop());
        add(dock, stop, 2);
        updateStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LiveFilterSession.observeStatus(refreshStatus);
        SystemInversion.observe(this, inversionObserver);
        updateStatus();
    }

    @Override
    protected void onPause() {
        LiveFilterSession.removeStatusObserver(refreshStatus);
        getContentResolver().unregisterContentObserver(inversionObserver);
        if (focusedSetup == this) {
            focusedSetup = null;
            LiveFilterSession.setupFocusChanged();
        }
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        receiveTileRequest(intent);
        startIfFocused();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) focusedSetup = this;
        else if (focusedSetup == this) focusedSetup = null;
        LiveFilterSession.setupFocusChanged();
        if (hasFocus) {
            if (waitingForOverlay) {
                waitingForOverlay = false;
                startOnFocus = Settings.canDrawOverlays(this);
                updateStatus();
            }
            startIfFocused();
        }
    }

    static boolean isInFront() {
        return focusedSetup != null;
    }

    static void returnToPreviousApp() {
        if (focusedSetup != null) focusedSetup.moveTaskToBack(true);
    }

    private void receiveTileRequest(Intent intent) {
        if (ACTION_START_FROM_TILE.equals(intent.getAction()) && !LiveFilterSession.isRunning()) {
            startOnFocus = true;
        }
    }

    private void startIfFocused() {
        if (!startOnFocus || focusedSetup != this) return;
        startOnFocus = false;
        if (!LiveFilterSession.isRunning() && !SystemInversion.isEnabled(this)) prepareShare();
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.END);
        boolean entireScreenOn = SystemInversion.isEnabled(this);
        menu.getMenu().add(0, 1, 0, entireScreenOn ? "Entire screen · On" : "Entire screen");
        menu.getMenu().add(0, 2, 1, "Add Quick Settings tile");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) openInversionSettings();
            else addQuickSettingsTile();
            return true;
        });
        menu.show();
    }

    private void updateStatus() {
        boolean running = LiveFilterSession.isRunning();
        boolean paused = LiveFilterSession.isPaused();
        boolean entireScreenOn = SystemInversion.isEnabled(this);
        boolean needsOverlay = LiveFilterSession.needsOverlayPermission(this);
        String label = LiveFilterSession.status();
        String action = needsOverlay ? "Allow display over apps" : "Choose app";
        String detail = needsOverlay
                ? "Enable Nightpane in Android Settings to continue."
                : "Choose “A single app” in Android’s sharing prompt.";

        if (entireScreenOn) {
            label = "Entire screen inversion is on";
            action = "Open Color inversion settings";
            detail = "Turn it off to use Nightpane with one app.";
        } else if (waitingForShare) {
            label = "Waiting for Android’s app picker";
        } else if (waitingForOverlay) {
            label = "Waiting for overlay access";
        } else if (running) {
            action = paused ? "Resume filter" : "Pause filter";
            detail = "Your share stays connected when you switch apps.";
        }
        updateText(status, label);
        updateText(primary, action);
        updateText(guidance, detail);
        indicator.setColor(running && !paused && !entireScreenOn ? ACTIVE
                : waitingForShare || waitingForOverlay || entireScreenOn ? ACCENT : MUTED);
        boolean enabled = !waitingForShare && !waitingForOverlay;
        primary.setEnabled(enabled);
        primary.setAlpha(enabled ? 1f : 0.56f);
        stop.setVisibility(running ? View.VISIBLE : View.GONE);
    }

    private void primaryAction() {
        if (SystemInversion.isEnabled(this)) {
            openInversionSettings();
        } else if (LiveFilterSession.isRunning()) {
            LiveFilterSession.togglePause();
            if (!LiveFilterSession.isPaused()) moveTaskToBack(true);
        } else {
            prepareShare();
        }
    }

    private void prepareShare() {
        if (waitingForShare || waitingForOverlay) return;
        if (LiveFilterSession.needsOverlayPermission(this)) {
            try {
                waitingForOverlay = true;
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.fromParts("package", getPackageName(), null)));
            } catch (ActivityNotFoundException | SecurityException error) {
                waitingForOverlay = false;
                Toast.makeText(this, "Open Android Settings and find Display over other apps.",
                        Toast.LENGTH_LONG).show();
            }
        } else {
            try {
                MediaProjectionManager projection = getSystemService(MediaProjectionManager.class);
                waitingForShare = true;
                startActivityForResult(projection.createScreenCaptureIntent(), REQUEST_SHARE_APP);
            } catch (ActivityNotFoundException | SecurityException error) {
                waitingForShare = false;
                Toast.makeText(this, "Android could not open the sharing prompt.", Toast.LENGTH_LONG).show();
            }
        }
        updateStatus();
    }

    private void openInversionSettings() {
        try {
            startActivity(new Intent(SystemInversion.SETTINGS_ACTION));
        } catch (ActivityNotFoundException | SecurityException directSettingsUnavailable) {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (ActivityNotFoundException | SecurityException accessibilitySettingsUnavailable) {
                Toast.makeText(this, "Search Android Settings for Color inversion.", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("waiting", waitingForShare);
        state.putBoolean("waiting_for_overlay", waitingForOverlay);
        state.putBoolean("start_on_focus", startOnFocus);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SHARE_APP) return;
        waitingForShare = false;
        if (resultCode == RESULT_OK && data != null && !SystemInversion.isEnabled(this)
                && !LiveFilterSession.isRunning()) {
            Intent session = new Intent(this, LiveFilterSession.class).putExtra(Intent.EXTRA_INTENT, data);
            try {
                startForegroundService(session);
            } catch (IllegalStateException | SecurityException error) {
                Toast.makeText(this, "Android could not start sharing. Try again from Nightpane.",
                        Toast.LENGTH_LONG).show();
            }
        }
        updateStatus();
    }

    private void addQuickSettingsTile() {
        StatusBarManager statusBar = getSystemService(StatusBarManager.class);
        statusBar.requestAddTileService(NightpaneTile.component(this), getText(R.string.app_name),
                Icon.createWithResource(this, R.drawable.ic_nightpane_tile), getMainExecutor(), result -> {
                    if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        Toast.makeText(this, "Nightpane is already in Quick Settings.", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private static void updateText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private TextView text(String label, float size, int color, boolean medium) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setLineSpacing(dp(2), 1);
        if (medium) view.setTypeface(MEDIUM);
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private void add(LinearLayout parent, View child, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topMargin);
        parent.addView(child, params);
    }

    private GradientDrawable rounded(int fill, float radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private int dp(float units) {
        return Math.round(units * getResources().getDisplayMetrics().density);
    }
}
