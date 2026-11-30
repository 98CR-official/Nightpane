package com.whitepoint.displayfilter;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public final class NightpaneTile extends TileService {
    // Android stores this component name for tiles the user has already added.
    static final String COMPONENT_CLASS = "com.whitepoint.displayfilter.WhitepointTile";

    static ComponentName component(Context context) {
        return new ComponentName(context, COMPONENT_CLASS);
    }

    static void refresh(Context context) {
        requestListeningState(context, component(context));
    }

    @Override
    public void onStartListening() {
        updateTile();
    }

    @Override
    public void onClick() {
        unlockAndRun(() -> {
            if (LiveFilterSession.isRunning() && !SystemInversion.isEnabled(this)) {
                LiveFilterSession.togglePause();
                updateTile();
            } else {
                Intent intent = new Intent(this, MainActivity.class)
                        .setAction(MainActivity.ACTION_START_FROM_TILE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE));
            }
        });
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean running = LiveFilterSession.isRunning();
        boolean suspended = running && SystemInversion.isEnabled(this);
        boolean on = running && !suspended && !LiveFilterSession.isPaused();
        tile.setLabel(getText(R.string.app_name));
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_nightpane_tile));
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(suspended ? "Entire screen on" : on ? "Share active" : running ? "Paused" : "Choose app");
        tile.updateTile();
    }
}
