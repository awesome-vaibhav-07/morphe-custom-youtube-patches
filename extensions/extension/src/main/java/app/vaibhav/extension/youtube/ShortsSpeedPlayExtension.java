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
 * Clean from-scratch Instagram Reels-style 2x speed controller for YouTube Shorts.
 *
 * <ul>
 *     <li>Hold left/right edge for 2x speed ({@code 2x speed} top pill +
 *         {@code Slide down to lock 2x} bottom hint).</li>
 *     <li>Slide down and release to lock ({@code Locked at 2x speed} top pill +
 *         {@code Slide down for normal speed} bottom hint).</li>
 *     <li>While locked, swipe down immediately on the edge (no long-press required) OR
 *         hold and slide down until the padlock opens ({@code Release for normal speed}),
 *         then release to return to normal speed ({@code Back to normal speed} top pill).</li>
 *     <li>Tapping the bottom hint directly while locked also unlocks immediately.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class ShortsSpeedPlayExtension {

    private enum State {
        NORMAL,
        HOLDING,
        LOCKED
    }

    private static final String UTILS_CLASS = "app.morphe.extension.shared.Utils";
    private static final String VIDEO_INFO_CLASS =
            "app.morphe.extension.youtube.patches.VideoInformation";
    private static final String CUSTOM_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.CustomPlaybackSpeedPatch";
    private static final String REMEMBER_SPEED_CLASS =
            "app.morphe.extension.youtube.patches.playback.speed.RememberPlaybackSpeedPatch";

    private static final long HOLD_DELAY_MS = 220L;
    private static final long LOCKED_TOAST_MS = 1800L;
    private static final long UNLOCKED_TOAST_MS = 1600L;
    private static final long REAPPLY_LOCKED_MS = 150L;
    private static final long CONFIRM_UNLOCK_MS = 60L;

    private static final float EDGE_FRACTION = 0.30f;
    private static final float TOP_EXCLUDE_FRACTION = 0.08f;
    private static final float BOTTOM_EXCLUDE_FRACTION = 0.88f;
    private static final float DEFAULT_HOLD_SPEED = 2.0f;

    private static final float LOCK_SLIDE_DP = 42f;
    private static final float LOCK_HYSTERESIS_DP = 30f;
    private static final float UNLOCK_SLIDE_DP = 40f;
    private static final float UNLOCK_HYSTERESIS_DP = 26f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean shortsOpen = false;
    private static State state = State.NORMAL;

    // Hold-to-2x / slide-to-lock tracking
    private static boolean holdTimerArmed = false;
    private static boolean willLock = false;

    // Slide-down-to-unlock tracking (active while state == LOCKED)
    private static boolean unlockCandidate = false;
    private static boolean unlockTimerArmed = false;
    private static boolean unlockGestureActive = false;
    private static boolean willUnlock = false;

    // Shared touch origin
    private static float startX = 0f;
    private static float startY = 0f;
    private static long startTime = 0L;
    private static int pointerId = MotionEvent.INVALID_POINTER_ID;

    // Speed bookkeeping
    private static float normalSpeed = 1.0f;
    private static float fastSpeed = DEFAULT_HOLD_SPEED;

    // View references
    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<TextView> topPillRef = new WeakReference<>(null);
    private static WeakReference<LinearLayout> bottomRowRef = new WeakReference<>(null);
    private static WeakReference<PadlockDrawable> bottomLockRef = new WeakReference<>(null);
    private static WeakReference<TextView> bottomTextRef = new WeakReference<>(null);

    // Reflection cache
    private static boolean reflectionReady = false;
    private static boolean videoObserverAdded = false;
    private static Method getActivityMethod;
    private static Method getSpeedMethod;
    private static Method setShortsSpeedMethod;
    private static Method isLiveMethod;
    private static Method getHoldSpeedMethod;
    private static Field speedmasterField;

    private static final Runnable ENTER_HOLD = ShortsSpeedPlayExtension::onHoldTimerFired;
    private static final Runnable ENTER_UNLOCK_HOLD = ShortsSpeedPlayExtension::onUnlockHoldTimerFired;
    private static final Runnable HIDE_TOP_PILL = ShortsSpeedPlayExtension::fadeOutTopPill;
    private static final Runnable CONFIRM_UNLOCK_SPEED = () -> {
        if (state == State.NORMAL && !isLive()) {
            setSpeedmaster(false);
            applySpeed(normalSpeed);
        }
    };
    private static final Runnable REAPPLY_LOCKED_SPEED = () -> {
        if (shortsOpen && state == State.LOCKED && !isLive()) {
            setSpeedmaster(true);
            applySpeed(fastSpeed);
        }
    };

    private ShortsSpeedPlayExtension() {
    }

    /**
     * Injection point called from {@code ShortsPlayerState.setOpen(boolean)}.
     */
    public static void onShortsStateChanged(boolean open) {
        shortsOpen = open;
        MAIN.post(() -> {
            if (open) {
                ensureVideoObserver();
                ensureWindowCallback();
            } else {
                forceReset(false);
            }
        });
    }

    static void resetIfDisabled() {
        MAIN.post(() -> forceReset(false));
    }

    // -------------------------------------------------------------------------
    // Reflection helpers (universal across Morphe versions)
    // -------------------------------------------------------------------------

    private static void initReflection() {
        if (reflectionReady) {
            return;
        }
        reflectionReady = true;

        try {
            getActivityMethod = Class.forName(UTILS_CLASS).getMethod("getActivity");
        } catch (Throwable ignored) {
        }
        try {
            Class<?> info = Class.forName(VIDEO_INFO_CLASS);
            getSpeedMethod = info.getMethod("getPlaybackSpeed");
            setShortsSpeedMethod = info.getMethod("setShortsPlaybackSpeed", float.class);
            isLiveMethod = info.getMethod("isLiveStream");
        } catch (Throwable ignored) {
        }
        try {
            getHoldSpeedMethod = Class.forName(CUSTOM_SPEED_CLASS).getMethod("getTapAndHoldSpeed");
        } catch (Throwable ignored) {
        }
        try {
            Field f = Class.forName(REMEMBER_SPEED_CLASS).getDeclaredField("speedmasterActive");
            f.setAccessible(true);
            speedmasterField = f;
        } catch (Throwable ignored) {
        }
    }

    private static void ensureVideoObserver() {
        if (videoObserverAdded) {
            return;
        }
        try {
            Field field = Class.forName(VIDEO_INFO_CLASS).getField("onVideoIdChange");
            Object event = field.get(null);
            if (event != null) {
                Method add = event.getClass().getMethod("addObserver", Consumer.class);
                Consumer<String> listener = id -> {
                    if (shortsOpen && state == State.LOCKED) {
                        MAIN.removeCallbacks(REAPPLY_LOCKED_SPEED);
                        MAIN.postDelayed(REAPPLY_LOCKED_SPEED, REAPPLY_LOCKED_MS);
                    }
                };
                add.invoke(event, listener);
                videoObserverAdded = true;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void ensureWindowCallback() {
        initReflection();
        try {
            Activity activity = null;
            if (getActivityMethod != null) {
                Object res = getActivityMethod.invoke(null);
                if (res instanceof Activity a) {
                    activity = a;
                }
            }
            if (activity == null) {
                activity = activityRef.get();
            }
            if (activity == null || activity.isFinishing()) {
                return;
            }
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            activityRef = new WeakReference<>(activity);
            Window.Callback current = window.getCallback();
            if (current != null && !(current instanceof InstagramSpeedCallback)) {
                window.setCallback(new InstagramSpeedCallback(current, activity));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isLive() {
        initReflection();
        try {
            return isLiveMethod != null && Boolean.TRUE.equals(isLiveMethod.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static float readCurrentSpeed() {
        initReflection();
        try {
            if (getSpeedMethod != null && getSpeedMethod.invoke(null) instanceof Float f
                    && !Float.isNaN(f) && f > 0f) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        return 1.0f;
    }

    private static float readFastSpeed() {
        initReflection();
        try {
            if (getHoldSpeedMethod != null && getHoldSpeedMethod.invoke(null) instanceof Float f
                    && !Float.isNaN(f) && f > 1.0f && f <= 8.0f) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_HOLD_SPEED;
    }

    private static void applySpeed(float speed) {
        initReflection();
        try {
            if (setShortsSpeedMethod != null) {
                setShortsSpeedMethod.invoke(null, speed);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setSpeedmaster(boolean active) {
        initReflection();
        try {
            if (speedmasterField != null) {
                speedmasterField.setBoolean(null, active);
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // State transitions
    // -------------------------------------------------------------------------

    private static void cancelTimers() {
        if (holdTimerArmed) {
            holdTimerArmed = false;
            MAIN.removeCallbacks(ENTER_HOLD);
        }
        if (unlockTimerArmed) {
            unlockTimerArmed = false;
            MAIN.removeCallbacks(ENTER_UNLOCK_HOLD);
        }
    }

    private static void onHoldTimerFired() {
        if (!shortsOpen || !holdTimerArmed || state != State.NORMAL
                || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
            return;
        }
        holdTimerArmed = false;
        if (isLive()) {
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

        fastSpeed = readFastSpeed();
        float cur = readCurrentSpeed();
        normalSpeed = (cur > 0f && !Float.isNaN(cur) && cur < fastSpeed - 0.05f) ? cur : 1.0f;

        state = State.HOLDING;
        willLock = false;

        MAIN.removeCallbacks(CONFIRM_UNLOCK_SPEED);
        setSpeedmaster(true);
        applySpeed(fastSpeed);

        cancelUnderlyingTouch(window);
        haptic(window, HapticFeedbackConstants.LONG_PRESS);

        String label = formatSpeed(fastSpeed);
        showTopPill(activity, label + " speed", 0L);
        showBottomHint(activity, false, "Slide down to lock " + label, 0.92f, false, false);
    }

    private static void onUnlockHoldTimerFired() {
        if (!shortsOpen || !unlockTimerArmed || state != State.LOCKED
                || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
            return;
        }
        unlockTimerArmed = false;
        if (unlockGestureActive) {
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
        claimUnlockGesture(activity, window);
    }

    private static void claimUnlockGesture(Activity activity, Window window) {
        cancelTimers();
        unlockGestureActive = true;
        willUnlock = false;
        cancelUnderlyingTouch(window);
        haptic(window, HapticFeedbackConstants.CLOCK_TICK);
        showBottomHint(activity, true, "Slide down for normal speed", 1.0f, false, false);
    }

    private static void updateHoldingSlide(Activity activity, float rawY) {
        float down = rawY - startY;
        float lockPx = dpF(activity, LOCK_SLIDE_DP);
        float hystPx = dpF(activity, LOCK_HYSTERESIS_DP);

        boolean next = willLock ? (down >= hystPx) : (down >= lockPx);
        if (next == willLock) {
            return;
        }
        willLock = next;
        haptic(activity.getWindow(), HapticFeedbackConstants.CLOCK_TICK);

        String label = formatSpeed(fastSpeed);
        if (willLock) {
            showBottomHint(activity, true, "Release to lock " + label, 1.0f, true, false);
        } else {
            showBottomHint(activity, false, "Slide down to lock " + label, 0.92f, false, false);
        }
    }

    private static void updateUnlockSlide(Activity activity, float rawY) {
        float down = rawY - startY;
        float unlockPx = dpF(activity, UNLOCK_SLIDE_DP);
        float hystPx = dpF(activity, UNLOCK_HYSTERESIS_DP);

        boolean next = willUnlock ? (down >= hystPx) : (down >= unlockPx);
        if (next == willUnlock) {
            return;
        }
        willUnlock = next;
        haptic(activity.getWindow(), HapticFeedbackConstants.CLOCK_TICK);

        if (willUnlock) {
            showBottomHint(activity, false, "Release for normal speed", 1.0f, true, false);
        } else {
            showBottomHint(activity, true, "Slide down for normal speed", 0.95f, false, false);
        }
    }

    private static void completeHolding(boolean userReleased) {
        cancelTimers();
        pointerId = MotionEvent.INVALID_POINTER_ID;
        if (state != State.HOLDING) {
            return;
        }
        boolean lockNow = userReleased && willLock;
        willLock = false;

        Activity activity = activityRef.get();
        if (lockNow) {
            state = State.LOCKED;
            setSpeedmaster(true);
            applySpeed(fastSpeed);
            if (activity != null && !activity.isFinishing()) {
                showTopPill(activity, "Locked at " + formatSpeed(fastSpeed) + " speed", LOCKED_TOAST_MS);
                showBottomHint(activity, true, "Slide down for normal speed", 0.88f, false, true);
            }
        } else {
            state = State.NORMAL;
            setSpeedmaster(false);
            applySpeed(normalSpeed);
            fadeOutTopPill();
            fadeOutBottomHint();
        }
    }

    private static void completeUnlock(boolean userReleased) {
        cancelTimers();
        pointerId = MotionEvent.INVALID_POINTER_ID;
        unlockCandidate = false;
        boolean wasActive = unlockGestureActive;
        boolean doUnlock = userReleased && willUnlock;
        unlockGestureActive = false;
        willUnlock = false;

        if (!wasActive) {
            return;
        }

        if (doUnlock) {
            forceReset(true);
        } else if (state == State.LOCKED) {
            Activity activity = activityRef.get();
            if (activity != null && !activity.isFinishing()) {
                showBottomHint(activity, true, "Slide down for normal speed", 0.88f, false, true);
            }
        }
    }

    private static void forceReset(boolean showUnlockedPill) {
        cancelTimers();
        MAIN.removeCallbacks(REAPPLY_LOCKED_SPEED);
        pointerId = MotionEvent.INVALID_POINTER_ID;
        willLock = false;
        unlockCandidate = false;
        unlockGestureActive = false;
        willUnlock = false;

        boolean wasActive = state != State.NORMAL;
        state = State.NORMAL;

        fadeOutBottomHint();

        if (wasActive) {
            float restore = (normalSpeed > 0f && !Float.isNaN(normalSpeed) && normalSpeed < fastSpeed - 0.05f)
                    ? normalSpeed
                    : 1.0f;
            normalSpeed = restore;
            setSpeedmaster(false);
            applySpeed(restore);

            // Safety confirmation in case YouTube's internal speed listener overwrote the reset.
            MAIN.removeCallbacks(CONFIRM_UNLOCK_SPEED);
            MAIN.postDelayed(CONFIRM_UNLOCK_SPEED, CONFIRM_UNLOCK_MS);

            Activity activity = activityRef.get();
            if (showUnlockedPill && activity != null && !activity.isFinishing()) {
                haptic(activity.getWindow(), HapticFeedbackConstants.CLOCK_TICK);
                showTopPill(activity, "Back to normal speed", UNLOCKED_TOAST_MS);
                return;
            }
        }
        fadeOutTopPill();
    }

    private static void cancelUnderlyingTouch(Window window) {
        Window.Callback cb = window.getCallback();
        if (cb instanceof InstagramSpeedCallback wrappedCb) {
            long now = SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(startTime, now, MotionEvent.ACTION_CANCEL, startX, startY, 0);
            try {
                wrappedCb.wrapped.dispatchTouchEvent(cancel);
            } finally {
                cancel.recycle();
            }
        }
    }

    private static void haptic(Window window, int type) {
        if (window != null && window.getDecorView() != null) {
            window.getDecorView().performHapticFeedback(type);
        }
    }

    // -------------------------------------------------------------------------
    // Official Instagram Reels UI
    //   Top-center rounded dark box:   "2x speed" / "Locked at 2x speed" / "Back to normal speed"
    //   Bottom-center padlock + text:  "Slide down to lock 2x" / "Slide down for normal speed"
    // -------------------------------------------------------------------------

    private static TextView ensureTopPill(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        TextView pill = topPillRef.get();
        if (pill != null && pill.getParent() == root) {
            return pill;
        }

        pill = new TextView(activity);
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10));
        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setElevation(dp(activity, 14));
        pill.setVisibility(View.GONE);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0x9E1F1F1F);
        bg.setCornerRadius(dpF(activity, 10f));
        pill.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        lp.topMargin = dp(activity, 64);
        root.addView(pill, lp);
        topPillRef = new WeakReference<>(pill);
        return pill;
    }

    private static void showTopPill(Activity activity, String text, long autoHideMs) {
        try {
            MAIN.removeCallbacks(HIDE_TOP_PILL);
            TextView pill = ensureTopPill(activity);
            if (pill == null) {
                return;
            }
            pill.setText(text);
            pill.bringToFront();

            pill.animate().cancel();
            if (pill.getVisibility() != View.VISIBLE || pill.getAlpha() < 0.99f) {
                pill.setVisibility(View.VISIBLE);
                pill.setAlpha(0f);
                pill.animate()
                        .alpha(1f)
                        .setDuration(140L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }

            if (autoHideMs > 0L) {
                MAIN.postDelayed(HIDE_TOP_PILL, autoHideMs);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void fadeOutTopPill() {
        MAIN.removeCallbacks(HIDE_TOP_PILL);
        TextView pill = topPillRef.get();
        if (pill == null || pill.getVisibility() == View.GONE) {
            return;
        }
        pill.animate().cancel();
        pill.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction(() -> pill.setVisibility(View.GONE))
                .start();
    }

    private static LinearLayout ensureBottomRow(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        LinearLayout row = bottomRowRef.get();
        if (row != null && row.getParent() == root) {
            return row;
        }

        row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(activity, 14), dp(activity, 8), dp(activity, 14), dp(activity, 8));
        row.setElevation(dp(activity, 14));
        row.setVisibility(View.GONE);

        ImageView icon = new ImageView(activity);
        PadlockDrawable padlock = new PadlockDrawable(Color.WHITE, true, dpF(activity, 1.4f));
        icon.setImageDrawable(padlock);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(activity, 13), dp(activity, 13));
        iconLp.rightMargin = dp(activity, 6);
        row.addView(icon, iconLp);

        TextView text = new TextView(activity);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setShadowLayer(dpF(activity, 5f), 0f, dpF(activity, 1f), 0xCC000000);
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

        bottomRowRef = new WeakReference<>(row);
        bottomLockRef = new WeakReference<>(padlock);
        bottomTextRef = new WeakReference<>(text);
        return row;
    }

    private static void showBottomHint(
            Activity activity,
            boolean closedLock,
            String message,
            float alpha,
            boolean emphasize,
            boolean tapToUnlock
    ) {
        try {
            LinearLayout row = ensureBottomRow(activity);
            if (row == null) {
                return;
            }
            PadlockDrawable padlock = bottomLockRef.get();
            TextView text = bottomTextRef.get();
            if (padlock != null) {
                padlock.setLocked(closedLock);
            }
            if (text != null) {
                text.setText(message);
            }

            if (tapToUnlock) {
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> forceReset(true));
            } else {
                row.setClickable(false);
                row.setFocusable(false);
                row.setOnClickListener(null);
            }

            float scale = emphasize ? 1.05f : 1.0f;
            row.bringToFront();
            row.animate().cancel();
            if (row.getVisibility() != View.VISIBLE) {
                row.setVisibility(View.VISIBLE);
                row.setAlpha(0f);
                row.setScaleX(1f);
                row.setScaleY(1f);
            }
            row.animate()
                    .alpha(alpha)
                    .scaleX(scale)
                    .scaleY(scale)
                    .setDuration(120L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void fadeOutBottomHint() {
        LinearLayout row = bottomRowRef.get();
        if (row == null || row.getVisibility() == View.GONE) {
            return;
        }
        row.setClickable(false);
        row.setFocusable(false);
        row.setOnClickListener(null);
        row.animate().cancel();
        row.animate()
                .alpha(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .withEndAction(() -> row.setVisibility(View.GONE))
                .start();
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return Math.round(speed) + "x";
        }
        return String.format(Locale.US, "%.2fx", speed).replaceAll("0+x$", "x");
    }

    private static int dp(Activity activity, int value) {
        return Math.round(dpF(activity, value));
    }

    private static float dpF(Activity activity, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                activity.getResources().getDisplayMetrics()
        );
    }

    private static boolean inEdgeZone(View decor, float rawX, float rawY) {
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        boolean sideEdge = rawX <= w * EDGE_FRACTION || rawX >= w * (1f - EDGE_FRACTION);
        boolean verticalBody = rawY >= h * TOP_EXCLUDE_FRACTION && rawY <= h * BOTTOM_EXCLUDE_FRACTION;
        return sideEdge && verticalBody;
    }

    // -------------------------------------------------------------------------
    // Crisp Anti-Aliased Vector Padlock Icon
    // -------------------------------------------------------------------------

    private static final class PadlockDrawable extends Drawable {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shackle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bodyRect = new RectF();
        private final RectF shackleRect = new RectF();
        private boolean locked;
        private int alpha = 255;

        PadlockDrawable(int color, boolean locked, float strokePx) {
            this.locked = locked;
            body.setColor(color);
            body.setStyle(Paint.Style.FILL);
            body.setShadowLayer(strokePx * 2f, 0f, strokePx * 0.6f, 0xB3000000);
            shackle.setColor(color);
            shackle.setStyle(Paint.Style.STROKE);
            shackle.setStrokeWidth(strokePx);
            shackle.setStrokeCap(Paint.Cap.ROUND);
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

            body.setAlpha(alpha);
            shackle.setAlpha(alpha);

            float bw = w * 0.72f;
            float bh = h * 0.48f;
            float bl = l + (w - bw) / 2f;
            float bt = t + h * 0.45f;
            bodyRect.set(bl, bt, bl + bw, bt + bh);
            canvas.drawRoundRect(bodyRect, w * 0.14f, w * 0.14f, body);

            float sw = w * 0.42f;
            float sl = l + (w - sw) / 2f;
            float st = locked ? (t + h * 0.14f) : (t + h * 0.05f);
            float sb = st + h * 0.40f;
            shackleRect.set(sl, st, sl + sw, sb);
            canvas.drawArc(shackleRect, 180f, 180f, false, shackle);

            float stemTop = st + (sb - st) * 0.5f;
            canvas.drawLine(sl, stemTop, sl, bt + 1f, shackle);
            if (locked) {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt + 1f, shackle);
            } else {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt - h * 0.12f, shackle);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            body.setColorFilter(colorFilter);
            shackle.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // -------------------------------------------------------------------------
    // Window.Callback Interceptor
    //   - NORMAL: hold 220ms on edge -> 2x speed; slide down & release -> LOCKED
    //   - LOCKED: instant swipe down on edge (OR hold + slide down) -> UNLOCK
    //             swipe UP stays 100% native so browsing next Short works smoothly
    // -------------------------------------------------------------------------

    private static final class InstagramSpeedCallback implements Window.Callback {
        final Window.Callback wrapped;
        private final WeakReference<Activity> hostRef;
        private final int touchSlop;

        InstagramSpeedCallback(Window.Callback wrapped, Activity activity) {
            this.wrapped = wrapped;
            this.hostRef = new WeakReference<>(activity);
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            if (!shortsOpen || !CustomSettingsExtension.isShortsSpeedPlayEnabled()) {
                if (state != State.NORMAL || holdTimerArmed || unlockTimerArmed) {
                    forceReset(false);
                }
                return wrapped.dispatchTouchEvent(event);
            }

            Activity activity = hostRef.get();
            if (activity == null) {
                return wrapped.dispatchTouchEvent(event);
            }
            Window window = activity.getWindow();
            View decor = window != null ? window.getDecorView() : null;
            if (decor == null) {
                return wrapped.dispatchTouchEvent(event);
            }

            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    cancelTimers();
                    unlockCandidate = false;
                    unlockGestureActive = false;
                    willUnlock = false;

                    float rawX = event.getRawX();
                    float rawY = event.getRawY();
                    if (inEdgeZone(decor, rawX, rawY)) {
                        startX = rawX;
                        startY = rawY;
                        startTime = event.getDownTime();
                        pointerId = event.getPointerId(0);

                        if (state == State.NORMAL) {
                            holdTimerArmed = true;
                            MAIN.postDelayed(ENTER_HOLD, HOLD_DELAY_MS);
                        } else if (state == State.LOCKED) {
                            unlockCandidate = true;
                            unlockTimerArmed = true;
                            MAIN.postDelayed(ENTER_UNLOCK_HOLD, HOLD_DELAY_MS);
                        }
                    }
                    return wrapped.dispatchTouchEvent(event);
                }

                case MotionEvent.ACTION_MOVE -> {
                    if (state == State.HOLDING) {
                        updateHoldingSlide(activity, event.getRawY());
                        return true;
                    }

                    if (unlockGestureActive) {
                        updateUnlockSlide(activity, event.getRawY());
                        return true;
                    }

                    if (holdTimerArmed) {
                        int idx = event.findPointerIndex(pointerId);
                        if (idx >= 0) {
                            float dx = event.getRawX() - startX;
                            float dy = event.getRawY() - startY;
                            if (Math.hypot(dx, dy) > touchSlop) {
                                cancelTimers();
                            }
                        }
                        return wrapped.dispatchTouchEvent(event);
                    }

                    if (unlockCandidate) {
                        int idx = event.findPointerIndex(pointerId);
                        if (idx >= 0) {
                            float dx = event.getRawX() - startX;
                            float dy = event.getRawY() - startY;
                            float absDx = Math.abs(dx);
                            // Immediate downward swipe on edge while locked -> claim unlock gesture
                            // BEFORE YouTube Shorts ViewPager scrolls back to the previous Short.
                            if (dy > touchSlop && dy > absDx * 1.15f) {
                                claimUnlockGesture(activity, window);
                                updateUnlockSlide(activity, event.getRawY());
                                return true;
                            }
                            // Upward swipe or horizontal swipe -> let YouTube handle it normally.
                            if (dy < -touchSlop && Math.abs(dy) > absDx * 1.15f
                                    || absDx > touchSlop * 1.5f) {
                                unlockCandidate = false;
                                cancelTimers();
                            }
                        }
                        return wrapped.dispatchTouchEvent(event);
                    }

                    return wrapped.dispatchTouchEvent(event);
                }

                case MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelTimers();
                    if (state == State.HOLDING) {
                        completeHolding(false);
                    } else if (unlockGestureActive) {
                        completeUnlock(false);
                    }
                    unlockCandidate = false;
                    return wrapped.dispatchTouchEvent(event);
                }

                case MotionEvent.ACTION_UP -> {
                    if (state == State.HOLDING) {
                        completeHolding(true);
                        return true;
                    }
                    if (unlockGestureActive) {
                        completeUnlock(true);
                        return true;
                    }
                    cancelTimers();
                    unlockCandidate = false;
                    return wrapped.dispatchTouchEvent(event);
                }

                case MotionEvent.ACTION_CANCEL -> {
                    if (state == State.HOLDING) {
                        completeHolding(false);
                        return true;
                    }
                    if (unlockGestureActive) {
                        completeUnlock(false);
                        return true;
                    }
                    cancelTimers();
                    unlockCandidate = false;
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
            if (!hasFocus) {
                if (state == State.HOLDING) {
                    completeHolding(false);
                } else if (unlockGestureActive) {
                    completeUnlock(false);
                } else {
                    cancelTimers();
                }
            }
            wrapped.onWindowFocusChanged(hasFocus);
        }

        @Override
        public void onAttachedToWindow() {
            wrapped.onAttachedToWindow();
        }

        @Override
        public void onDetachedFromWindow() {
            if (state != State.NORMAL || holdTimerArmed || unlockTimerArmed) {
                forceReset(false);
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
