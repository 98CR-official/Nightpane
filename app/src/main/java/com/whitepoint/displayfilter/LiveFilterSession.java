package com.whitepoint.displayfilter;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import android.widget.FrameLayout;
import android.widget.Toast;

public final class LiveFilterSession extends Service {
    static final String ACTION_STOP = "com.whitepoint.displayfilter.STOP";
    static final String ACTION_TOGGLE_PAUSE = "com.whitepoint.displayfilter.PAUSE";
    private static final String CHANNEL = "live_filter";
    private static final int NOTIFICATION = 4;
    private static final int PROBE_SIZE = 32;
    private static final int MAX_CAPTURE_SHORT_EDGE = 1080;
    private static final int VERIFY_TIMEOUT_MS = 45000;
    private static final String OFF = "Ready to start";
    private static final String CHECKING_SHARE = "Checking single-app sharing…";
    private static final String MANUAL_CHECK = "Open Nightpane once, then return to the shared app.";

    private static LiveFilterSession running;
    private static boolean overlayPermissionRequired;
    private static String notice = OFF;
    private static Runnable statusObserver;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable verificationTimeout = () ->
            end("Choose A single app in the sharing prompt. For the whole display, use Entire screen in Nightpane.");
    private final Runnable autoCheckTimeout = this::useManualCheck;
    private final Runnable frameTimeout = () ->
            end("Android did not deliver a frame to the OpenGL filter.");
    private final ContentObserver inversionObserver = new ContentObserver(main) {
        @Override
        public void onChange(boolean selfChange) {
            if (running != LiveFilterSession.this) return;
            update();
            NightpaneTile.refresh(LiveFilterSession.this);
        }
    };
    private final BroadcastReceiver screenState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                if (singleAppVerified) hideOverlay();
                else end("Start a new share to finish setup.");
            } else {
                update();
            }
        }
    };
    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            if (running == LiveFilterSession.this) end("Screen sharing ended.");
        }

        @Override
        public void onCapturedContentVisibilityChanged(boolean visible) {
            contentVisible = visible;
            visibilityKnown = true;
            update();
        }

        @Override
        public void onCapturedContentResize(int width, int height) {
            if (width == captureWidth && height == captureHeight) return;
            captureWidth = width;
            captureHeight = height;
            hideOverlay();
            update();
        }
    };

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader probe;
    private HandlerThread probeThread;
    private Context overlayContext;
    private WindowManager overlayManager;
    private FrameLayout overlay;
    private Surface liveOutput;
    private Rect overlayBounds;
    private int captureWidth;
    private int captureHeight;
    private int density;
    private boolean visibilityKnown;
    private boolean contentVisible;
    private boolean singleAppVerified;
    private boolean checkedAutomatically;
    private boolean returnAfterCheck;
    private boolean paused;
    private boolean screenReceiverRegistered;
    private boolean inversionObserverRegistered;
    private boolean receivedLiveFrame;
    private boolean showedLiveFrame;

    static boolean isRunning() {
        return running != null;
    }

    static boolean needsOverlayPermission(Context context) {
        return overlayPermissionRequired && !Settings.canDrawOverlays(context);
    }

    static String status() {
        return notice;
    }

    static void observeStatus(Runnable observer) {
        statusObserver = observer;
    }

    static void removeStatusObserver(Runnable observer) {
        if (statusObserver == observer) statusObserver = null;
    }

    private static void notifyStatusObserver() {
        if (statusObserver != null) statusObserver.run();
    }

    static boolean isPaused() {
        return running != null && running.paused;
    }

    static void setupFocusChanged() {
        if (running != null) running.update();
    }

    static void togglePause() {
        LiveFilterSession session = running;
        if (session == null || SystemInversion.isEnabled(session)) return;
        session.paused = !session.paused;
        session.update();
        NightpaneTile.refresh(session);
    }

    static void stop() {
        if (running != null) running.end(OFF);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            end(OFF);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_TOGGLE_PAUSE.equals(intent.getAction())) {
            if (running == this) togglePause();
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (running == this) return START_NOT_STICKY;

        Intent consent = intent == null ? null : intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        try {
            startForeground(NOTIFICATION, notification(CHECKING_SHARE),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            if (consent == null) {
                end("Open Nightpane and start sharing again.");
                return START_NOT_STICKY;
            }
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            projection = manager.getMediaProjection(Activity.RESULT_OK, consent);
            if (projection == null) {
                end("Android did not start screen sharing.");
                return START_NOT_STICKY;
            }
            // Android can grant temporary overlay access when an approved projection starts.
            if (!Settings.canDrawOverlays(this)) {
                overlayPermissionRequired = true;
                Toast.makeText(this, "Open Nightpane to allow display over apps.", Toast.LENGTH_LONG).show();
                end("Overlay access needed");
                return START_NOT_STICKY;
            }
            overlayPermissionRequired = false;
            density = getResources().getDisplayMetrics().densityDpi;
            Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) {
                end("Android did not provide a display for live dark mode.");
                return START_NOT_STICKY;
            }
            overlayContext = createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            projection.registerCallback(callback, main);
            probeThread = new HandlerThread("Nightpane share check");
            probeThread.start();
            probe = ImageReader.newInstance(PROBE_SIZE, PROBE_SIZE, PixelFormat.RGBA_8888, 2);
            probe.setOnImageAvailableListener(reader -> {
                try (Image discarded = reader.acquireLatestImage()) {
                    // The verification surface only needs to keep the capture queue flowing.
                } catch (IllegalStateException ignored) {
                    // A queued callback can arrive during teardown.
                }
            }, new Handler(probeThread.getLooper()));
            virtualDisplay = projection.createVirtualDisplay(getString(R.string.app_name), PROBE_SIZE, PROBE_SIZE,
                    density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, probe.getSurface(), null, main);
            if (virtualDisplay == null) {
                end("Android did not create the live share.");
                return START_NOT_STICKY;
            }
            IntentFilter state = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            state.addAction(Intent.ACTION_SCREEN_ON);
            state.addAction(Intent.ACTION_USER_PRESENT);
            registerReceiver(screenState, state, Context.RECEIVER_NOT_EXPORTED);
            screenReceiverRegistered = true;
            SystemInversion.observe(this, inversionObserver);
            inversionObserverRegistered = true;
            running = this;
            setStatus(CHECKING_SHARE);
            main.postDelayed(verificationTimeout, VERIFY_TIMEOUT_MS);
            NightpaneTile.refresh(this);
            update();
        } catch (RuntimeException error) {
            Log.w("Nightpane", "Could not start live share", error);
            end("Screen sharing could not start. Try starting it from Nightpane again.");
        }
        return START_NOT_STICKY;
    }

    private void update() {
        if (running != this) return;
        if (!Settings.canDrawOverlays(this)) {
            overlayPermissionRequired = true;
            end("Nightpane’s display-over-apps permission is off.");
            return;
        }
        if (SystemInversion.isEnabled(this)) {
            hideOverlay();
            setStatus("Single-app filter suspended while Entire screen is on.");
            return;
        }
        boolean unlocked = getSystemService(PowerManager.class).isInteractive()
                && !getSystemService(KeyguardManager.class).isKeyguardLocked();
        boolean setupInFront = MainActivity.isInFront();
        if (!singleAppVerified && visibilityKnown && unlocked) {
            if (!contentVisible && setupInFront) {
                singleAppVerified = true;
                main.removeCallbacks(verificationTimeout);
                main.removeCallbacks(autoCheckTimeout);
                if (returnAfterCheck && !paused) {
                    returnAfterCheck = false;
                    MainActivity.returnToPreviousApp();
                }
            } else if (contentVisible && !setupInFront && !checkedAutomatically && !paused) {
                checkedAutomatically = true;
                returnAfterCheck = true;
                main.postDelayed(autoCheckTimeout, 4500);
                try {
                    startActivity(new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                } catch (RuntimeException error) {
                    main.removeCallbacks(autoCheckTimeout);
                    autoCheckTimeout.run();
                }
            }
        }

        if (paused || !unlocked || !singleAppVerified || !contentVisible || setupInFront
                || captureWidth <= 0 || captureHeight <= 0) {
            hideOverlay();
            if (paused) {
                setStatus("Filter paused");
            } else if (singleAppVerified) {
                setStatus(showedLiveFrame
                        ? "Ready when the shared app is visible."
                        : "Share confirmed. Return to the shared app.");
            } else {
                setStatus(checkedAutomatically && !returnAfterCheck ? MANUAL_CHECK : CHECKING_SHARE);
            }
            return;
        }
        try {
            WindowManager manager = overlayContext.getSystemService(WindowManager.class);
            Rect bounds = alignedCapture(manager);
            if (bounds == null) {
                hideOverlay();
                setStatus("Live dark mode needs the selected app in full screen.");
                return;
            }
            if (bounds.equals(overlayBounds)) return;
            hideOverlay();
            showOverlay(manager, bounds);
            setStatus("Waiting for the first live frame.");
            main.postDelayed(frameTimeout, 10000);
        } catch (RuntimeException error) {
            Log.w("Nightpane", "Could not attach the live overlay", error);
            end("Android could not display the live filter.");
        }
    }

    private void useManualCheck() {
        returnAfterCheck = false;
        if (!singleAppVerified && !paused && !SystemInversion.isEnabled(this)) setStatus(MANUAL_CHECK);
    }

    private Rect alignedCapture(WindowManager manager) {
        WindowMetrics metrics = manager.getMaximumWindowMetrics();
        Rect display = new Rect(metrics.getBounds());
        if (matchesCapture(display)) return display;
        int insetTypes = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
        Insets insets = metrics.getWindowInsets().getInsets(insetTypes);
        Rect content = new Rect(display);
        content.inset(insets.left, insets.top, insets.right, insets.bottom);
        if (matchesCapture(content)) return content;
        return null;
    }

    private boolean matchesCapture(Rect rect) {
        return Math.abs(rect.width() - captureWidth) <= 1 && Math.abs(rect.height() - captureHeight) <= 1;
    }

    static float overlayOpacity(Context context) {
        return context.getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch() * 0.97f;
    }

    private void showOverlay(WindowManager manager, Rect bounds) {
        float opacity = overlayOpacity(this);
        if (opacity <= 0f) throw new IllegalStateException("Touch-through overlays are disabled.");
        FrameLayout window = new FrameLayout(overlayContext);
        window.setImportantForAccessibility(FrameLayout.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        float scale = Math.min(1f, (float) MAX_CAPTURE_SHORT_EDGE / Math.min(captureWidth, captureHeight));
        int widthToShare = Math.round(captureWidth * scale);
        int heightToShare = Math.round(captureHeight * scale);
        int grayRange = LiveFilterView.FULL_INVERSION;
        LiveFilterView view = new LiveFilterView(overlayContext, widthToShare, heightToShare, opacity, grayRange,
                new LiveFilterView.Callback() {
            @Override
            public void onInputReady(Surface surface) {
                if (overlay != window || virtualDisplay == null) {
                    surface.release();
                    return;
                }
                Surface previous = liveOutput;
                try {
                    virtualDisplay.resize(widthToShare, heightToShare, density);
                    virtualDisplay.setSurface(surface);
                    liveOutput = surface;
                    receivedLiveFrame = false;
                    if (previous != null) previous.release();
                } catch (RuntimeException error) {
                    surface.release();
                    Log.w("Nightpane", "Could not connect the live surface", error);
                    end("Android could not connect the live filter.");
                }
            }

            @Override
            public void onFirstFrame() {
                if (overlay == window && liveOutput != null && !receivedLiveFrame) {
                    receivedLiveFrame = true;
                    showedLiveFrame = true;
                    main.removeCallbacks(frameTimeout);
                    setStatus("Filter is active");
                }
            }

            @Override
            public void onRenderError() {
                if (overlay == window) end("The OpenGL filter could not draw this app.");
            }
        });
        window.addView(view, new FrameLayout.LayoutParams(-1, -1));
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        WindowManager.LayoutParams layout = new WindowManager.LayoutParams(bounds.width(), bounds.height(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.x = bounds.left;
        layout.y = bounds.top;
        layout.setFitInsetsTypes(0);
        layout.alpha = opacity;
        layout.dimAmount = LiveFilterView.dimAmount(grayRange);
        if (layout.dimAmount > 0f) layout.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        layout.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        layout.setTitle("Nightpane live filter");
        overlay = window;
        overlayManager = manager;
        overlayBounds = new Rect(bounds);
        overlayManager.addView(window, layout);
    }

    private void disconnectOutput() {
        if (liveOutput == null) return;
        try {
            if (virtualDisplay != null) {
                virtualDisplay.setSurface(probe.getSurface());
                virtualDisplay.resize(PROBE_SIZE, PROBE_SIZE, density);
            }
        } catch (RuntimeException error) {
            Log.w("Nightpane", "Could not pause the live surface", error);
        } finally {
            liveOutput.release();
            liveOutput = null;
        }
    }

    private void hideOverlay() {
        main.removeCallbacks(frameTimeout);
        if (overlay == null) return;
        FrameLayout view = overlay;
        overlay = null;
        overlayBounds = null;
        receivedLiveFrame = false;
        try {
            disconnectOutput();
            overlayManager.removeViewImmediate(view);
        } catch (IllegalArgumentException ignored) {
            // The window can already be gone if its accessibility token was removed.
        } finally {
            overlayManager = null;
        }
    }

    private Notification notification(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Live dark mode",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, LiveFilterSession.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_nightpane_tile)
                .setContentTitle(getText(R.string.app_name))
                .setContentText(message)
                .setContentIntent(open);
        if (!SystemInversion.isEnabled(this)) {
            PendingIntent pause = PendingIntent.getService(this, 0,
                    new Intent(this, LiveFilterSession.class).setAction(ACTION_TOGGLE_PAUSE), PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null, paused ? "Resume" : "Pause", pause).build());
        }
        return builder.addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true).build();
    }

    private void setStatus(String message) {
        if (message.equals(notice)) return;
        notice = message;
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(message));
        notifyStatusObserver();
    }

    private void end(String message) {
        notice = message;
        release();
        notifyStatusObserver();
        NightpaneTile.refresh(this);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void release() {
        if (running == this) running = null;
        main.removeCallbacks(verificationTimeout);
        main.removeCallbacks(autoCheckTimeout);
        if (inversionObserverRegistered) {
            getContentResolver().unregisterContentObserver(inversionObserver);
            inversionObserverRegistered = false;
        }
        if (screenReceiverRegistered) {
            unregisterReceiver(screenState);
            screenReceiverRegistered = false;
        }
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        hideOverlay();
        overlayContext = null;
        if (probe != null) {
            probe.close();
            probe = null;
        }
        if (probeThread != null) {
            probeThread.quitSafely();
            probeThread = null;
        }
        if (projection != null) {
            projection.unregisterCallback(callback);
            projection.stop();
            projection = null;
        }
    }

    @Override
    public void onDestroy() {
        boolean wasRunning = running == this;
        release();
        if (wasRunning) {
            notice = OFF;
            notifyStatusObserver();
        }
        NightpaneTile.refresh(this);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        hideOverlay();
        update();
    }
}
