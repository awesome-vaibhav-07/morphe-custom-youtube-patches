package app.vaibhav.extension.youtube;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Adds Instagram Reels-style speed play to the YouTube Shorts player.
 * <p>
 * Press and hold on the left or right edge of a Short to play temporarily at 2x speed
 * (or the user's configured tap-and-hold speed if higher than 1x). Releasing restores
 * the previous playback speed without changing saved Shorts defaults.
 */
@SuppressWarnings("unused")
public final class ShortsSpeedPlayExtension {

    private static final String UTILS_CLASS = "app.morphe.extension.shared.Utils";
    private static final String VIDEO_INFO_CLASS =
            "app.morphe.extension.youtube.patches.VideoInformation";
    private static final String CUSTOM_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.CustomPlaybackSpeedPatch";
    private static final String REMEMBER_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.RememberPlaybackSpeedPatch";

    private static final long HOLD_DELAY_MS = 280L;
    private static final float EDGE_FRACTION = 0.28f;
    private static final float TOP_EXCLUDE_FRACTION = 0.10f;
    private static final float BOTTOM_EXCLUDE_FRACTION = 0.85f;
    private static final float DEFAULT_HOLD_SPEED = 2.0f;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean shortsOpen = false;
    private static boolean holdScheduled = false;
    private static boolean holdingSpeed = false;
    private static boolean leftEdgeHold = false;
    private static float previousSpeed = 1.0f;
    private static float downX = 0f;
    private static float downY = 0f;
    private static long downTime = 0L;
    private static int activePointerId = MotionEvent.INVALID_POINTER_ID;

    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<TextView> pillRef = new WeakReference<>(null);

    private static Method getActivityMethod;
    private static Method getPlaybackSpeedMethod;
    private static Method setShortsPlaybackSpeedMethod;
    private static Method isLiveStreamMethod;
    private static Method getTapAndHoldSpeedMethod;
    private static Field speedmasterActiveField;
    private static boolean reflectionInitialized = false;

    private static final Runnable ACTIVATE_HOLD_RUNNABLE = ShortsSpeedPlayExtension::activateHold;

    private ShortsSpeedPlayExtension() {
    }

    /**
     * Injection point called at the start of {@code ShortsPlayerState.setOpen(boolean)}.
     */
    public static void onShortsStateChanged(boolean open) {
        shortsOpen = open;
        MAIN_HANDLER.post(() -> {
            if (open) {
                installCallbackIfNeeded();
            } else {
                endHold();
            }
        });
    }

    private static void initReflection() {
        if (reflectionInitialized) {
            return;
        }
        reflectionInitialized = true;

        try {
            Class<?> utils = Class.forName(UTILS_CLASS);
            getActivityMethod = utils.getMethod("getActivity");
        } catch (Throwable ignored) {
        }

        try {
            Class<?> videoInfo = Class.forName(VIDEO_INFO_CLASS);
            getPlaybackSpeedMethod = videoInfo.getMethod("getPlaybackSpeed");
            setShortsPlaybackSpeedMethod = videoInfo.getMethod("setShortsPlaybackSpeed", float.class);
            isLiveStreamMethod = videoInfo.getMethod("isLiveStream");
        } catch (Throwable ignored) {
        }

        try {
            Class<?> customSpeed = Class.forName(CUSTOM_SPEED_CLASS);
            getTapAndHoldSpeedMethod = customSpeed.getMethod("getTapAndHoldSpeed");
        } catch (Throwable ignored) {
        }

        try {
            Class<?> rememberSpeed = Class.forName(REMEMBER_SPEED_CLASS);
            Field field = rememberSpeed.getDeclaredField("speedmasterActive");
            field.setAccessible(true);
            speedmasterActiveField = field;
        } catch (Throwable ignored) {
        }
    }

    private static Activity resolveActivity() {
        initReflection();
        try {
            if (getActivityMethod != null) {
                Object result = getActivityMethod.invoke(null);
                if (result instanceof Activity activity) {
                    return activity;
                }
            }
        } catch (Throwable ignored) {
        }
        return activityRef.get();
    }

    private static void installCallbackIfNeeded() {
        try {
            Activity activity = resolveActivity();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            activityRef = new WeakReference<>(activity);
            Window.Callback current = window.getCallback();
            if (current != null && !(current instanceof ShortsSpeedWindowCallback)) {
                window.setCallback(new ShortsSpeedWindowCallback(current, activity));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isLiveStream() {
        initReflection();
        try {
            if (isLiveStreamMethod != null) {
                Object res = isLiveStreamMethod.invoke(null);
                return Boolean.TRUE.equals(res);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static float getCurrentPlaybackSpeed() {
        initReflection();
        try {
            if (getPlaybackSpeedMethod != null) {
                Object res = getPlaybackSpeedMethod.invoke(null);
                if (res instanceof Float f && !Float.isNaN(f) && f > 0f) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return 1.0f;
    }

    private static float getTargetHoldSpeed() {
        initReflection();
        try {
            if (getTapAndHoldSpeedMethod != null) {
                Object res = getTapAndHoldSpeedMethod.invoke(null);
                if (res instanceof Float f && !Float.isNaN(f) && f > 1.0f && f <= 8.0f) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_HOLD_SPEED;
    }

    private static void setShortsSpeed(float speed) {
        initReflection();
        try {
            if (setShortsPlaybackSpeedMethod != null) {
                setShortsPlaybackSpeedMethod.invoke(null, speed);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setSpeedmasterActive(boolean active) {
        initReflection();
        try {
            if (speedmasterActiveField != null) {
                speedmasterActiveField.setBoolean(null, active);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void cancelScheduledHold() {
        if (holdScheduled) {
            holdScheduled = false;
            MAIN_HANDLER.removeCallbacks(ACTIVATE_HOLD_RUNNABLE);
        }
    }

    private static void activateHold() {
        if (!shortsOpen || !holdScheduled || holdingSpeed) {
            return;
        }
        holdScheduled = false;

        if (isLiveStream()) {
            return;
        }

        Activity activity = activityRef.get();
        if (activity == null || activity.isFinishing()) {
            return;
        }

        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        previousSpeed = getCurrentPlaybackSpeed();
        float targetSpeed = getTargetHoldSpeed();

        holdingSpeed = true;
        setSpeedmasterActive(true);
        setShortsSpeed(targetSpeed);

        // Cancel any ongoing tap/click/long-press on underlying YouTube views.
        Window.Callback callback = window.getCallback();
        if (callback instanceof ShortsSpeedWindowCallback wrappedCallback) {
            long now = SystemClock.uptimeMillis();
            MotionEvent cancelEvent = MotionEvent.obtain(
                    downTime, now, MotionEvent.ACTION_CANCEL, downX, downY, 0
            );
            try {
                wrappedCallback.wrapped.dispatchTouchEvent(cancelEvent);
            } finally {
                cancelEvent.recycle();
            }
        }

        View decorView = window.getDecorView();
        if (decorView != null) {
            decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }

        showPill(activity, targetSpeed, leftEdgeHold);
    }

    private static void endHold() {
        cancelScheduledHold();
        activePointerId = MotionEvent.INVALID_POINTER_ID;

        if (!holdingSpeed) {
            return;
        }
        holdingSpeed = false;

        setSpeedmasterActive(false);
        setShortsSpeed(previousSpeed);
        hidePill();
    }

    private static void showPill(Activity activity, float speed, boolean leftEdge) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup root)) {
                return;
            }

            TextView pill = pillRef.get();
            if (pill == null || pill.getParent() != root) {
                pill = createPill(activity);
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL
                );
                params.topMargin = dp(activity, 56);
                root.addView(pill, params);
                pillRef = new WeakReference<>(pill);
            }

            String speedText = formatSpeed(speed);
            pill.setText(leftEdge ? ("\u00AB  " + speedText + " speed") : (speedText + " speed  \u00BB"));
            pill.animate().cancel();
            pill.setVisibility(View.VISIBLE);
            pill.setAlpha(0f);
            pill.setScaleX(0.92f);
            pill.setScaleY(0.92f);
            pill.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120L)
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void hidePill() {
        TextView pill = pillRef.get();
        if (pill == null) {
            return;
        }
        pill.animate().cancel();
        pill.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(150L)
                .withEndAction(() -> pill.setVisibility(View.GONE))
                .start();
    }

    private static TextView createPill(Activity activity) {
        TextView tv = new TextView(activity);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(activity, 14), dp(activity, 7), dp(activity, 14), dp(activity, 7));
        tv.setClickable(false);
        tv.setFocusable(false);
        tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tv.setElevation(dp(activity, 8));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC000000);
        bg.setCornerRadius(dp(activity, 999));
        tv.setBackground(bg);
        tv.setVisibility(View.GONE);
        return tv;
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return Math.round(speed) + "\u00D7";
        }
        return String.format(Locale.US, "%.2f\u00D7", speed)
                .replaceAll("0+\\u00D7$", "\u00D7");
    }

    private static int dp(Activity activity, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                activity.getResources().getDisplayMetrics()
        ));
    }

    private static final class ShortsSpeedWindowCallback implements Window.Callback {
        final Window.Callback wrapped;
        private final WeakReference<Activity> hostRef;
        private final int touchSlop;

        ShortsSpeedWindowCallback(Window.Callback wrapped, Activity activity) {
            this.wrapped = wrapped;
            this.hostRef = new WeakReference<>(activity);
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            if (!shortsOpen) {
                if (holdingSpeed || holdScheduled) {
                    endHold();
                }
                return wrapped.dispatchTouchEvent(event);
            }

            Activity activity = hostRef.get();
            if (activity == null) {
                return wrapped.dispatchTouchEvent(event);
            }

            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    endHold();
                    View decor = activity.getWindow().getDecorView();
                    int width = decor.getWidth();
                    int height = decor.getHeight();
                    if (width > 0 && height > 0) {
                        float x = event.getRawX();
                        float y = event.getRawY();
                        boolean inLeftEdge = x <= width * EDGE_FRACTION;
                        boolean inRightEdge = x >= width * (1f - EDGE_FRACTION);
                        boolean inPlayArea = y >= height * TOP_EXCLUDE_FRACTION
                                && y <= height * BOTTOM_EXCLUDE_FRACTION;

                        if ((inLeftEdge || inRightEdge) && inPlayArea) {
                            downX = x;
                            downY = y;
                            downTime = event.getDownTime();
                            leftEdgeHold = inLeftEdge;
                            activePointerId = event.getPointerId(0);
                            holdScheduled = true;
                            MAIN_HANDLER.postDelayed(ACTIVATE_HOLD_RUNNABLE, HOLD_DELAY_MS);
                        }
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (holdingSpeed) {
                        return true;
                    }
                    if (holdScheduled) {
                        int idx = event.findPointerIndex(activePointerId);
                        if (idx >= 0) {
                            float dx = event.getRawX() - downX;
                            float dy = event.getRawY() - downY;
                            if (Math.hypot(dx, dy) > touchSlop) {
                                cancelScheduledHold();
                            }
                        }
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelScheduledHold();
                    if (holdingSpeed) {
                        endHold();
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    boolean wasHolding = holdingSpeed;
                    endHold();
                    if (wasHolding) {
                        return true;
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                default -> {
                    return wrapped.dispatchTouchEvent(event);
                }
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return wrapped.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchKeyShortcutEvent(KeyEvent event) {
            return wrapped.dispatchKeyShortcutEvent(event);
        }

        @Override
        public boolean dispatchTrackballEvent(MotionEvent event) {
            return wrapped.dispatchTrackballEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return wrapped.dispatchGenericMotionEvent(event);
        }

        @Override
        public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) {
            return wrapped.dispatchPopulateAccessibilityEvent(event);
        }

        @Override
        public View onCreatePanelView(int featureId) {
            return wrapped.onCreatePanelView(featureId);
        }

        @Override
        public boolean onCreatePanelMenu(int featureId, Menu menu) {
            return wrapped.onCreatePanelMenu(featureId, menu);
        }

        @Override
        public boolean onPreparePanel(int featureId, View view, Menu menu) {
            return wrapped.onPreparePanel(featureId, view, menu);
        }

        @Override
        public boolean onMenuOpened(int featureId, Menu menu) {
            return wrapped.onMenuOpened(featureId, menu);
        }

        @Override
        public boolean onMenuItemSelected(int featureId, MenuItem item) {
            return wrapped.onMenuItemSelected(featureId, item);
        }

        @Override
        public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) {
            wrapped.onWindowAttributesChanged(attrs);
        }

        @Override
        public void onContentChanged() {
            wrapped.onContentChanged();
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            if (!hasFocus && (holdingSpeed || holdScheduled)) {
                endHold();
            }
            wrapped.onWindowFocusChanged(hasFocus);
        }

        @Override
        public void onAttachedToWindow() {
            wrapped.onAttachedToWindow();
        }

        @Override
        public void onDetachedFromWindow() {
            if (holdingSpeed || holdScheduled) {
                endHold();
            }
            wrapped.onDetachedFromWindow();
        }

        @Override
        public void onPanelClosed(int featureId, Menu menu) {
            wrapped.onPanelClosed(featureId, menu);
        }

        @Override
        public boolean onSearchRequested() {
            return wrapped.onSearchRequested();
        }

        @Override
        public boolean onSearchRequested(SearchEvent searchEvent) {
            return wrapped.onSearchRequested(searchEvent);
        }

        @Override
        public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) {
            return wrapped.onWindowStartingActionMode(callback);
        }

        @Override
        public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) {
            return wrapped.onWindowStartingActionMode(callback, type);
        }

        @Override
        public void onActionModeStarted(ActionMode mode) {
            wrapped.onActionModeStarted(mode);
        }

        @Override
        public void onActionModeFinished(ActionMode mode) {
            wrapped.onActionModeFinished(mode);
        }
    }
}
