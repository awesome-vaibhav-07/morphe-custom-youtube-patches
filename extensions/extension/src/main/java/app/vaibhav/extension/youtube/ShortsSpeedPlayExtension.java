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
import java.util.function.Consumer;

/**
 * Adds Instagram Reels-style 2x speed play with slide-to-lock to the YouTube Shorts player.
 * <ul>
 *     <li>Press and hold on the left or right edge of a Short to play at 2x speed (or custom hold speed).</li>
 *     <li>While holding, slide toward the lock target pill and release to lock at 2x speed.</li>
 *     <li>Tap the locked {@code 2x} pill at any time (or leave Shorts) to restore the previous speed.</li>
 * </ul>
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
    private static final long REAPPLY_LOCKED_DELAY_MS = 150L;
    private static final float EDGE_FRACTION = 0.28f;
    private static final float TOP_EXCLUDE_FRACTION = 0.10f;
    private static final float BOTTOM_EXCLUDE_FRACTION = 0.85f;
    private static final float DEFAULT_HOLD_SPEED = 2.0f;
    private static final float LOCK_THRESHOLD_DP = 48f;
    private static final float UNLOCK_HYSTERESIS_DP = 36f;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean shortsOpen = false;
    private static boolean holdScheduled = false;
    private static boolean holdingSpeed = false;
    private static boolean lockedSpeed = false;
    private static boolean readyToLock = false;
    private static boolean leftEdgeHold = false;
    private static boolean lockTargetBelow = true;

    private static float previousSpeed = 1.0f;
    private static float activeSpeed = DEFAULT_HOLD_SPEED;
    private static float downX = 0f;
    private static float downY = 0f;
    private static long downTime = 0L;
    private static int activePointerId = MotionEvent.INVALID_POINTER_ID;

    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<TextView> statusPillRef = new WeakReference<>(null);
    private static WeakReference<TextView> lockTargetPillRef = new WeakReference<>(null);

    private static Method getActivityMethod;
    private static Method getPlaybackSpeedMethod;
    private static Method setShortsPlaybackSpeedMethod;
    private static Method isLiveStreamMethod;
    private static Method getTapAndHoldSpeedMethod;
    private static Field speedmasterActiveField;
    private static boolean reflectionInitialized = false;
    private static boolean videoObserverRegistered = false;

    private static final Runnable ACTIVATE_HOLD_RUNNABLE = ShortsSpeedPlayExtension::activateHold;
    private static final Runnable REAPPLY_LOCKED_SPEED_RUNNABLE = () -> {
        if (shortsOpen && lockedSpeed && !isLiveStream()) {
            setSpeedmasterActive(true);
            setShortsSpeed(activeSpeed);
        }
    };

    private ShortsSpeedPlayExtension() {
    }

    /**
     * Injection point called at the start of {@code ShortsPlayerState.setOpen(boolean)}.
     */
    public static void onShortsStateChanged(boolean open) {
        shortsOpen = open;
        MAIN_HANDLER.post(() -> {
            if (open) {
                registerVideoChangeObserverIfNeeded();
                installCallbackIfNeeded();
            } else {
                unlockAndReset();
            }
        });
    }

    static void resetIfDisabled() {
        MAIN_HANDLER.post(ShortsSpeedPlayExtension::unlockAndReset);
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

    private static void registerVideoChangeObserverIfNeeded() {
        if (videoObserverRegistered) {
            return;
        }
        try {
            Class<?> videoInfo = Class.forName(VIDEO_INFO_CLASS);
            Field eventField = videoInfo.getField("onVideoIdChange");
            Object eventObj = eventField.get(null);
            if (eventObj != null) {
                Method addObserver = eventObj.getClass().getMethod("addObserver", Consumer.class);
                Consumer<String> observer = videoId -> {
                    if (shortsOpen && lockedSpeed) {
                        MAIN_HANDLER.removeCallbacks(REAPPLY_LOCKED_SPEED_RUNNABLE);
                        MAIN_HANDLER.postDelayed(REAPPLY_LOCKED_SPEED_RUNNABLE, REAPPLY_LOCKED_DELAY_MS);
                    }
                };
                addObserver.invoke(eventObj, observer);
                videoObserverRegistered = true;
            }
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
        if (!shortsOpen || !holdScheduled || holdingSpeed || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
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

        View decorView = window.getDecorView();
        int screenHeight = decorView != null ? decorView.getHeight() : 0;

        if (!lockedSpeed) {
            previousSpeed = getCurrentPlaybackSpeed();
        }
        activeSpeed = getTargetHoldSpeed();
        readyToLock = false;
        lockTargetBelow = screenHeight <= 0 || downY <= screenHeight * 0.68f;

        holdingSpeed = true;
        setSpeedmasterActive(true);
        setShortsSpeed(activeSpeed);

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

        if (decorView != null) {
            decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }

        showHoldingPill(activity, activeSpeed, leftEdgeHold);
        showLockTargetPill(activity, downX, downY, lockTargetBelow);
    }

    private static void handleHoldDrag(Activity activity, float currentY) {
        float deltaY = lockTargetBelow ? (currentY - downY) : (downY - currentY);
        float lockPx = dpFloat(activity, LOCK_THRESHOLD_DP);
        float unlockPx = dpFloat(activity, UNLOCK_HYSTERESIS_DP);

        boolean shouldLock = readyToLock ? (deltaY >= unlockPx) : (deltaY >= lockPx);
        if (shouldLock != readyToLock) {
            readyToLock = shouldLock;
            updateLockTargetStyle(activity, readyToLock);
            View decor = activity.getWindow().getDecorView();
            if (decor != null) {
                decor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private static void releaseHold() {
        cancelScheduledHold();
        activePointerId = MotionEvent.INVALID_POINTER_ID;

        if (!holdingSpeed) {
            return;
        }
        holdingSpeed = false;

        hideLockTargetPill();

        if (readyToLock) {
            // Lock at 2x speed (Instagram Reels style).
            readyToLock = false;
            lockedSpeed = true;
            setSpeedmasterActive(true);
            setShortsSpeed(activeSpeed);
            Activity activity = activityRef.get();
            if (activity != null && !activity.isFinishing()) {
                showLockedPill(activity, activeSpeed);
            }
            return;
        }

        if (lockedSpeed) {
            // Already locked; keep locked speed active.
            Activity activity = activityRef.get();
            if (activity != null && !activity.isFinishing()) {
                showLockedPill(activity, activeSpeed);
            }
            return;
        }

        setSpeedmasterActive(false);
        setShortsSpeed(previousSpeed);
        hideStatusPill();
    }

    private static void unlockAndReset() {
        cancelScheduledHold();
        MAIN_HANDLER.removeCallbacks(REAPPLY_LOCKED_SPEED_RUNNABLE);
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        readyToLock = false;

        boolean wasActive = holdingSpeed || lockedSpeed;
        holdingSpeed = false;
        lockedSpeed = false;

        hideLockTargetPill();
        hideStatusPill();

        if (wasActive) {
            setSpeedmasterActive(false);
            setShortsSpeed(previousSpeed);
        }
    }

    private static void showHoldingPill(Activity activity, float speed, boolean leftEdge) {
        try {
            TextView pill = ensureStatusPill(activity);
            if (pill == null) {
                return;
            }
            String speedText = formatSpeed(speed);
            pill.setText(leftEdge ? ("\u00AB  " + speedText + " speed") : (speedText + " speed  \u00BB"));
            pill.setClickable(false);
            pill.setFocusable(false);
            pill.setOnClickListener(null);
            applyPillBackground(pill, activity, 0xCC000000, 0x00000000, 0);
            pill.setTextColor(Color.WHITE);
            pill.bringToFront();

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

    private static void showLockedPill(Activity activity, float speed) {
        try {
            TextView pill = ensureStatusPill(activity);
            if (pill == null) {
                return;
            }
            String speedText = formatSpeed(speed);
            pill.setText("\uD83D\uDD12  " + speedText + " locked  \u2715");
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setTextColor(Color.WHITE);
            applyPillBackground(pill, activity, 0xE6181818, 0x99FFFFFF, 1);
            pill.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                unlockAndReset();
            });
            pill.bringToFront();

            pill.animate().cancel();
            pill.setVisibility(View.VISIBLE);
            pill.setAlpha(1f);
            pill.setScaleX(1.06f);
            pill.setScaleY(1.06f);
            pill.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120L)
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static TextView ensureStatusPill(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        TextView pill = statusPillRef.get();
        if (pill == null || pill.getParent() != root) {
            pill = new TextView(activity);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setPadding(dp(activity, 14), dp(activity, 7), dp(activity, 14), dp(activity, 7));
            pill.setElevation(dp(activity, 12));
            pill.setVisibility(View.GONE);

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL
            );
            params.topMargin = dp(activity, 56);
            root.addView(pill, params);
            statusPillRef = new WeakReference<>(pill);
        }
        return pill;
    }

    private static void showLockTargetPill(Activity activity, float anchorX, float anchorY, boolean below) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup root)) {
                return;
            }
            TextView target = lockTargetPillRef.get();
            if (target == null || target.getParent() != root) {
                target = new TextView(activity);
                target.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                target.setTypeface(Typeface.DEFAULT_BOLD);
                target.setPadding(dp(activity, 12), dp(activity, 7), dp(activity, 12), dp(activity, 7));
                target.setClickable(false);
                target.setFocusable(false);
                target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                target.setElevation(dp(activity, 12));
                target.setVisibility(View.GONE);

                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.START
                );
                root.addView(target, params);
                lockTargetPillRef = new WeakReference<>(target);
            }

            updateLockTargetStyle(activity, false);
            target.measure(
                    View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(root.getHeight(), View.MeasureSpec.AT_MOST)
            );
            int targetW = target.getMeasuredWidth();
            int targetH = target.getMeasuredHeight();
            int margin = dp(activity, 16);
            int offset = dp(activity, 78);

            float posX = anchorX - targetW / 2f;
            float maxX = Math.max(margin, root.getWidth() - targetW - margin);
            posX = Math.max(margin, Math.min(maxX, posX));

            float posY = below ? (anchorY + offset) : (anchorY - offset - targetH);
            float maxY = Math.max(margin, root.getHeight() - targetH - margin);
            posY = Math.max(margin, Math.min(maxY, posY));

            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) target.getLayoutParams();
            lp.leftMargin = Math.round(posX);
            lp.topMargin = Math.round(posY);
            target.setLayoutParams(lp);
            target.bringToFront();

            target.animate().cancel();
            target.setVisibility(View.VISIBLE);
            target.setAlpha(0f);
            target.setScaleX(0.88f);
            target.setScaleY(0.88f);
            target.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(140L)
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void updateLockTargetStyle(Activity activity, boolean highlighted) {
        TextView target = lockTargetPillRef.get();
        if (target == null) {
            return;
        }
        String speedText = formatSpeed(activeSpeed);
        if (highlighted) {
            target.setText("\uD83D\uDD12  Release to lock " + speedText);
            target.setTextColor(0xFF111111);
            applyPillBackground(target, activity, 0xF0FFFFFF, 0xFFFFFFFF, 1);
            target.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L).start();
        } else {
            String arrow = lockTargetBelow ? "\u2193" : "\u2191";
            target.setText("\uD83D\uDD13  " + arrow + " Lock " + speedText);
            target.setTextColor(Color.WHITE);
            applyPillBackground(target, activity, 0xB8000000, 0x66FFFFFF, 1);
            target.animate().scaleX(1f).scaleY(1f).setDuration(90L).start();
        }
    }

    private static void hideStatusPill() {
        TextView pill = statusPillRef.get();
        if (pill == null) {
            return;
        }
        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setOnClickListener(null);
        pill.animate().cancel();
        pill.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(150L)
                .withEndAction(() -> pill.setVisibility(View.GONE))
                .start();
    }

    private static void hideLockTargetPill() {
        TextView target = lockTargetPillRef.get();
        if (target == null) {
            return;
        }
        target.animate().cancel();
        target.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(120L)
                .withEndAction(() -> target.setVisibility(View.GONE))
                .start();
    }

    private static void applyPillBackground(TextView view, Activity activity, int fillColor, int strokeColor, int strokeDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(dp(activity, 999));
        if (strokeDp > 0) {
            bg.setStroke(dp(activity, strokeDp), strokeColor);
        }
        view.setBackground(bg);
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return Math.round(speed) + "\u00D7";
        }
        return String.format(Locale.US, "%.2f\u00D7", speed)
                .replaceAll("0+\\u00D7$", "\u00D7");
    }

    private static int dp(Activity activity, int value) {
        return Math.round(dpFloat(activity, value));
    }

    private static float dpFloat(Activity activity, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                activity.getResources().getDisplayMetrics()
        );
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
            if (!shortsOpen || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
                if (holdingSpeed || lockedSpeed || holdScheduled) {
                    unlockAndReset();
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
                    cancelScheduledHold();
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
                        handleHoldDrag(activity, event.getRawY());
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
                        releaseHold();
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    boolean wasHolding = holdingSpeed;
                    releaseHold();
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
                releaseHold();
            }
            wrapped.onWindowFocusChanged(hasFocus);
        }

        @Override
        public void onAttachedToWindow() {
            wrapped.onAttachedToWindow();
        }

        @Override
        public void onDetachedFromWindow() {
            if (holdingSpeed || lockedSpeed || holdScheduled) {
                unlockAndReset();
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
