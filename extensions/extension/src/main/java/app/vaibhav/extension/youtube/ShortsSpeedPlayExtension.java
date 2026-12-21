package app.vaibhav.extension.youtube;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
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
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Official Instagram Reels-style 2x speed play with slide-down-to-lock and
 * slide-down-to-unlock for YouTube Shorts.
 * <ul>
 *     <li>Hold left/right edge for 2x speed: top pill shows {@code 2x speed},
 *         bottom hint shows {@code [lock] Slide down to lock 2x}.</li>
 *     <li>Slide down and release to lock: top pill shows {@code Locked at 2x speed}
 *         (auto-fades out), bottom hint shows {@code [lock] Slide down for normal speed}.</li>
 *     <li>While locked, hold left/right edge, slide down until the padlock opens
 *         ({@code Release for normal speed}), and release to unlock back to normal speed.
 *         Top pill shows {@code Back to normal speed} (auto-fades out).</li>
 *     <li>Tapping the bottom hint directly while locked also unlocks immediately.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class ShortsSpeedPlayExtension {

    private enum Mode {
        NORMAL,
        HOLDING_TO_LOCK,
        LOCKED,
        HOLDING_TO_UNLOCK
    }

    private static final String UTILS_CLASS = "app.morphe.extension.shared.Utils";
    private static final String VIDEO_INFO_CLASS =
            "app.morphe.extension.youtube.patches.VideoInformation";
    private static final String CUSTOM_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.CustomPlaybackSpeedPatch";
    private static final String REMEMBER_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.RememberPlaybackSpeedPatch";

    private static final long HOLD_DELAY_MS = 240L;
    private static final long REAPPLY_LOCKED_DELAY_MS = 150L;
    private static final long LOCKED_TOAST_DURATION_MS = 1800L;
    private static final long UNLOCKED_TOAST_DURATION_MS = 1600L;

    private static final float EDGE_FRACTION = 0.28f;
    private static final float TOP_EXCLUDE_FRACTION = 0.10f;
    private static final float BOTTOM_EXCLUDE_FRACTION = 0.85f;
    private static final float DEFAULT_HOLD_SPEED = 2.0f;
    private static final float SLIDE_THRESHOLD_DP = 44f;
    private static final float SLIDE_HYSTERESIS_DP = 32f;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean shortsOpen = false;
    private static Mode mode = Mode.NORMAL;
    private static boolean holdScheduled = false;
    private static boolean slideThresholdMet = false;

    private static float previousSpeed = 1.0f;
    private static float activeSpeed = DEFAULT_HOLD_SPEED;
    private static float downX = 0f;
    private static float downY = 0f;
    private static long downTime = 0L;
    private static int activePointerId = MotionEvent.INVALID_POINTER_ID;

    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<TextView> topToastRef = new WeakReference<>(null);
    private static WeakReference<LinearLayout> bottomHintRef = new WeakReference<>(null);
    private static WeakReference<ImageView> bottomLockIconRef = new WeakReference<>(null);
    private static WeakReference<PadlockDrawable> bottomLockDrawableRef = new WeakReference<>(null);
    private static WeakReference<TextView> bottomHintTextRef = new WeakReference<>(null);

    private static Method getActivityMethod;
    private static Method getPlaybackSpeedMethod;
    private static Method setShortsPlaybackSpeedMethod;
    private static Method isLiveStreamMethod;
    private static Method getTapAndHoldSpeedMethod;
    private static Field speedmasterActiveField;
    private static boolean reflectionInitialized = false;
    private static boolean videoObserverRegistered = false;

    private static final Runnable ACTIVATE_HOLD_RUNNABLE = ShortsSpeedPlayExtension::activateHold;
    private static final Runnable AUTO_HIDE_TOP_TOAST_RUNNABLE = ShortsSpeedPlayExtension::hideTopToast;
    private static final Runnable REAPPLY_LOCKED_SPEED_RUNNABLE = () -> {
        if (shortsOpen && isLockedMode() && !isLiveStream()) {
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
                unlockAndReset(false);
            }
        });
    }

    static void resetIfDisabled() {
        MAIN_HANDLER.post(() -> unlockAndReset(false));
    }

    private static boolean isHoldingMode() {
        return mode == Mode.HOLDING_TO_LOCK || mode == Mode.HOLDING_TO_UNLOCK;
    }

    private static boolean isLockedMode() {
        return mode == Mode.LOCKED || mode == Mode.HOLDING_TO_UNLOCK;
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
                    if (shortsOpen && isLockedMode()) {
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
        if (!shortsOpen || !holdScheduled || isHoldingMode() || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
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

        slideThresholdMet = false;

        if (mode == Mode.LOCKED) {
            mode = Mode.HOLDING_TO_UNLOCK;
            sendSyntheticCancel(window);
            performHaptic(window, HapticFeedbackConstants.LONG_PRESS);
            showBottomHint(activity, true, "Slide down for normal speed", 1f, false);
        } else {
            previousSpeed = getCurrentPlaybackSpeed();
            activeSpeed = getTargetHoldSpeed();
            mode = Mode.HOLDING_TO_LOCK;
            setSpeedmasterActive(true);
            setShortsSpeed(activeSpeed);

            sendSyntheticCancel(window);
            performHaptic(window, HapticFeedbackConstants.LONG_PRESS);

            String speedLabel = formatSpeed(activeSpeed);
            showTopToast(activity, speedLabel + " speed", 0L);
            showBottomHint(activity, false, "Slide down to lock " + speedLabel, 0.92f, false);
        }
    }

    private static void handleHoldMove(Activity activity, float currentY) {
        float deltaDown = currentY - downY;
        float lockPx = dpFloat(activity, SLIDE_THRESHOLD_DP);
        float hysteresisPx = dpFloat(activity, SLIDE_HYSTERESIS_DP);

        boolean met = slideThresholdMet ? (deltaDown >= hysteresisPx) : (deltaDown >= lockPx);
        if (met == slideThresholdMet) {
            return;
        }
        slideThresholdMet = met;
        performHaptic(activity.getWindow(), HapticFeedbackConstants.CLOCK_TICK);

        String speedLabel = formatSpeed(activeSpeed);
        if (mode == Mode.HOLDING_TO_LOCK) {
            if (slideThresholdMet) {
                showBottomHint(activity, true, "Release to lock " + speedLabel, 1f, false);
            } else {
                showBottomHint(activity, false, "Slide down to lock " + speedLabel, 0.92f, false);
            }
        } else if (mode == Mode.HOLDING_TO_UNLOCK) {
            if (slideThresholdMet) {
                showBottomHint(activity, false, "Release for normal speed", 1f, false);
            } else {
                showBottomHint(activity, true, "Slide down for normal speed", 1f, false);
            }
        }
    }

    private static void finishHold(boolean fromUserRelease) {
        cancelScheduledHold();
        activePointerId = MotionEvent.INVALID_POINTER_ID;

        if (!isHoldingMode()) {
            return;
        }

        Mode prevMode = mode;
        boolean met = slideThresholdMet;
        slideThresholdMet = false;

        Activity activity = activityRef.get();

        if (prevMode == Mode.HOLDING_TO_LOCK) {
            if (fromUserRelease && met) {
                // Lock at 2x speed (official Instagram Reels style).
                mode = Mode.LOCKED;
                setSpeedmasterActive(true);
                setShortsSpeed(activeSpeed);
                if (activity != null && !activity.isFinishing()) {
                    String speedLabel = formatSpeed(activeSpeed);
                    showTopToast(activity, "Locked at " + speedLabel + " speed", LOCKED_TOAST_DURATION_MS);
                    showBottomHint(activity, true, "Slide down for normal speed", 0.85f, true);
                }
            } else {
                // Normal hold released -> restore previous speed.
                mode = Mode.NORMAL;
                setSpeedmasterActive(false);
                setShortsSpeed(previousSpeed);
                hideTopToast();
                hideBottomHint();
            }
        } else if (prevMode == Mode.HOLDING_TO_UNLOCK) {
            if (fromUserRelease && met) {
                // Slide-down + release while locked -> unlock back to normal speed.
                unlockAndReset(true);
            } else {
                // Released without sliding down -> stay locked.
                mode = Mode.LOCKED;
                if (activity != null && !activity.isFinishing()) {
                    showBottomHint(activity, true, "Slide down for normal speed", 0.85f, true);
                }
            }
        }
    }

    private static void unlockAndReset(boolean showToast) {
        cancelScheduledHold();
        MAIN_HANDLER.removeCallbacks(REAPPLY_LOCKED_SPEED_RUNNABLE);
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        slideThresholdMet = false;

        boolean wasActive = mode != Mode.NORMAL;
        mode = Mode.NORMAL;

        hideBottomHint();

        if (wasActive) {
            setSpeedmasterActive(false);
            setShortsSpeed(previousSpeed);
            Activity activity = activityRef.get();
            if (showToast && activity != null && !activity.isFinishing()) {
                performHaptic(activity.getWindow(), HapticFeedbackConstants.CLOCK_TICK);
                showTopToast(activity, "Back to normal speed", UNLOCKED_TOAST_DURATION_MS);
                return;
            }
        }
        hideTopToast();
    }

    private static void sendSyntheticCancel(Window window) {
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
    }

    private static void performHaptic(Window window, int type) {
        if (window != null && window.getDecorView() != null) {
            window.getDecorView().performHapticFeedback(type);
        }
    }

    // -------------------------------------------------------------------------
    // Official Instagram Reels-style UI:
    //   Top-center rounded dark pill:  "2x speed" / "Locked at 2x speed" / "Back to normal speed"
    //   Bottom-center subtle lock row: "[lock] Slide down to lock 2x" / "Slide down for normal speed"
    // -------------------------------------------------------------------------

    private static TextView ensureTopToast(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        TextView toast = topToastRef.get();
        if (toast != null && toast.getParent() == root) {
            return toast;
        }

        toast = new TextView(activity);
        toast.setTextColor(Color.WHITE);
        toast.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        toast.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        toast.setGravity(Gravity.CENTER);
        toast.setSingleLine(true);
        toast.setPadding(dp(activity, 18), dp(activity, 11), dp(activity, 18), dp(activity, 11));
        toast.setClickable(false);
        toast.setFocusable(false);
        toast.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        toast.setElevation(dp(activity, 12));
        toast.setVisibility(View.GONE);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0x99202020);
        bg.setCornerRadius(dpFloat(activity, 10f));
        toast.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        lp.topMargin = dp(activity, 64);
        root.addView(toast, lp);
        topToastRef = new WeakReference<>(toast);
        return toast;
    }

    private static void showTopToast(Activity activity, String message, long autoHideMs) {
        try {
            MAIN_HANDLER.removeCallbacks(AUTO_HIDE_TOP_TOAST_RUNNABLE);
            TextView toast = ensureTopToast(activity);
            if (toast == null) {
                return;
            }
            toast.setText(message);
            toast.bringToFront();

            toast.animate().cancel();
            if (toast.getVisibility() != View.VISIBLE || toast.getAlpha() < 0.99f) {
                toast.setVisibility(View.VISIBLE);
                toast.setAlpha(0f);
                toast.animate()
                        .alpha(1f)
                        .setDuration(140L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }

            if (autoHideMs > 0L) {
                MAIN_HANDLER.postDelayed(AUTO_HIDE_TOP_TOAST_RUNNABLE, autoHideMs);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hideTopToast() {
        MAIN_HANDLER.removeCallbacks(AUTO_HIDE_TOP_TOAST_RUNNABLE);
        TextView toast = topToastRef.get();
        if (toast == null) {
            return;
        }
        toast.animate().cancel();
        toast.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction(() -> toast.setVisibility(View.GONE))
                .start();
    }

    private static LinearLayout ensureBottomHint(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        LinearLayout row = bottomHintRef.get();
        if (row != null && row.getParent() == root) {
            return row;
        }

        row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(activity, 14), dp(activity, 8), dp(activity, 14), dp(activity, 8));
        row.setElevation(dp(activity, 12));
        row.setVisibility(View.GONE);

        ImageView lockIcon = new ImageView(activity);
        PadlockDrawable drawable = new PadlockDrawable(Color.WHITE, true, dpFloat(activity, 1.4f));
        lockIcon.setImageDrawable(drawable);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(activity, 13), dp(activity, 13));
        iconLp.rightMargin = dp(activity, 6);
        row.addView(lockIcon, iconLp);

        TextView text = new TextView(activity);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setShadowLayer(dpFloat(activity, 5f), 0f, dpFloat(activity, 1f), 0xCC000000);
        text.setSingleLine(true);
        row.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        lp.bottomMargin = dp(activity, 86);
        root.addView(row, lp);

        bottomHintRef = new WeakReference<>(row);
        bottomLockIconRef = new WeakReference<>(lockIcon);
        bottomLockDrawableRef = new WeakReference<>(drawable);
        bottomHintTextRef = new WeakReference<>(text);
        return row;
    }

    private static void showBottomHint(
            Activity activity,
            boolean lockedIcon,
            String message,
            float targetAlpha,
            boolean clickableToUnlock
    ) {
        try {
            LinearLayout row = ensureBottomHint(activity);
            if (row == null) {
                return;
            }
            PadlockDrawable drawable = bottomLockDrawableRef.get();
            TextView text = bottomHintTextRef.get();
            if (drawable != null) {
                drawable.setLocked(lockedIcon);
            }
            if (text != null) {
                text.setText(message);
            }

            if (clickableToUnlock) {
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> unlockAndReset(true));
            } else {
                row.setClickable(false);
                row.setFocusable(false);
                row.setOnClickListener(null);
            }

            row.bringToFront();
            row.animate().cancel();
            if (row.getVisibility() != View.VISIBLE) {
                row.setVisibility(View.VISIBLE);
                row.setAlpha(0f);
            }
            row.animate()
                    .alpha(targetAlpha)
                    .setDuration(140L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void hideBottomHint() {
        LinearLayout row = bottomHintRef.get();
        if (row == null) {
            return;
        }
        row.setClickable(false);
        row.setFocusable(false);
        row.setOnClickListener(null);
        row.animate().cancel();
        row.animate()
                .alpha(0f)
                .setDuration(160L)
                .withEndAction(() -> row.setVisibility(View.GONE))
                .start();
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return Math.round(speed) + "x";
        }
        return String.format(Locale.US, "%.2fx", speed)
                .replaceAll("0+x$", "x");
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

    // -------------------------------------------------------------------------
    // Crisp Anti-Aliased Vector Padlock Icon (matches Instagram bottom hint)
    // -------------------------------------------------------------------------

    private static final class PadlockDrawable extends Drawable {
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shacklePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bodyRect = new RectF();
        private final RectF shackleRect = new RectF();
        private boolean locked;
        private int alpha = 255;

        PadlockDrawable(int color, boolean locked, float strokePx) {
            this.locked = locked;
            bodyPaint.setColor(color);
            bodyPaint.setStyle(Paint.Style.FILL);
            bodyPaint.setShadowLayer(strokePx * 2f, 0f, strokePx * 0.6f, 0xB3000000);
            shacklePaint.setColor(color);
            shacklePaint.setStyle(Paint.Style.STROKE);
            shacklePaint.setStrokeWidth(strokePx);
            shacklePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setLocked(boolean locked) {
            if (this.locked != locked) {
                this.locked = locked;
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float l = b.left;
            float t = b.top;

            bodyPaint.setAlpha(alpha);
            shacklePaint.setAlpha(alpha);

            float bw = w * 0.72f;
            float bh = h * 0.48f;
            float bl = l + (w - bw) / 2f;
            float bt = t + h * 0.45f;
            bodyRect.set(bl, bt, bl + bw, bt + bh);
            canvas.drawRoundRect(bodyRect, w * 0.14f, w * 0.14f, bodyPaint);

            float sw = w * 0.42f;
            float sl = l + (w - sw) / 2f;
            float st = locked ? (t + h * 0.14f) : (t + h * 0.05f);
            float sb = st + h * 0.40f;
            shackleRect.set(sl, st, sl + sw, sb);
            canvas.drawArc(shackleRect, 180f, 180f, false, shacklePaint);

            float stemTop = st + (sb - st) * 0.5f;
            canvas.drawLine(sl, stemTop, sl, bt + 1f, shacklePaint);
            if (locked) {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt + 1f, shacklePaint);
            } else {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt - h * 0.12f, shacklePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            bodyPaint.setColorFilter(colorFilter);
            shacklePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // -------------------------------------------------------------------------
    // Window Callback Wrapper
    // -------------------------------------------------------------------------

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
                if (mode != Mode.NORMAL || holdScheduled) {
                    unlockAndReset(false);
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
                            activePointerId = event.getPointerId(0);
                            holdScheduled = true;
                            MAIN_HANDLER.postDelayed(ACTIVATE_HOLD_RUNNABLE, HOLD_DELAY_MS);
                        }
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (isHoldingMode()) {
                        handleHoldMove(activity, event.getRawY());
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
                    if (isHoldingMode()) {
                        finishHold(false);
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_UP -> {
                    boolean wasHolding = isHoldingMode();
                    finishHold(true);
                    if (wasHolding) {
                        return true;
                    }
                    return wrapped.dispatchTouchEvent(event);
                }
                case MotionEvent.ACTION_CANCEL -> {
                    boolean wasHolding = isHoldingMode();
                    finishHold(false);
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
            if (!hasFocus && (isHoldingMode() || holdScheduled)) {
                finishHold(false);
            }
            wrapped.onWindowFocusChanged(hasFocus);
        }

        @Override
        public void onAttachedToWindow() {
            wrapped.onAttachedToWindow();
        }

        @Override
        public void onDetachedFromWindow() {
            if (mode != Mode.NORMAL || holdScheduled) {
                unlockAndReset(false);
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
