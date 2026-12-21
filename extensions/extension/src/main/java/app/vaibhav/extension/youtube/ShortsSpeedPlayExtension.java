package app.vaibhav.extension.youtube;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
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
import android.view.animation.OvershootInterpolator;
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
 * Instagram Reels-style 2x speed play with slide-to-lock for YouTube Shorts.
 * <ul>
 *     <li>Hold on the left or right edge to play at 2x speed with a minimal frosted top pill
 *         featuring animated double fast-forward arrows (no emojis).</li>
 *     <li>While holding, a sleek circular frosted padlock button appears near your thumb.
 *         Slide onto it until it fills white and snaps closed, then release to lock at 2x.</li>
 *     <li>While locked, a clean frosted {@code [lock] 2x speed | [x]} pill stays at the top;
 *         tap it anytime (or leave Shorts) to unlock and restore the previous speed.</li>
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

    private static final long HOLD_DELAY_MS = 260L;
    private static final long REAPPLY_LOCKED_DELAY_MS = 150L;
    private static final float EDGE_FRACTION = 0.28f;
    private static final float TOP_EXCLUDE_FRACTION = 0.10f;
    private static final float BOTTOM_EXCLUDE_FRACTION = 0.85f;
    private static final float DEFAULT_HOLD_SPEED = 2.0f;
    private static final float LOCK_THRESHOLD_DP = 52f;
    private static final float UNLOCK_HYSTERESIS_DP = 38f;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean shortsOpen = false;
    private static boolean holdScheduled = false;
    private static boolean holdingSpeed = false;
    private static boolean lockedSpeed = false;
    private static boolean readyToLock = false;
    private static boolean lockTargetBelow = true;

    private static float previousSpeed = 1.0f;
    private static float activeSpeed = DEFAULT_HOLD_SPEED;
    private static float downX = 0f;
    private static float downY = 0f;
    private static long downTime = 0L;
    private static int activePointerId = MotionEvent.INVALID_POINTER_ID;

    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static WeakReference<LinearLayout> topPillRef = new WeakReference<>(null);
    private static WeakReference<ImageView> topLockIconRef = new WeakReference<>(null);
    private static WeakReference<TextView> topLabelRef = new WeakReference<>(null);
    private static WeakReference<ImageView> topArrowsRef = new WeakReference<>(null);
    private static WeakReference<View> topDividerRef = new WeakReference<>(null);
    private static WeakReference<ImageView> topCloseRef = new WeakReference<>(null);
    private static WeakReference<FastForwardDrawable> arrowsDrawableRef = new WeakReference<>(null);

    private static WeakReference<LinearLayout> lockGroupRef = new WeakReference<>(null);
    private static WeakReference<ImageView> lockCircleRef = new WeakReference<>(null);
    private static WeakReference<PadlockDrawable> lockCircleDrawableRef = new WeakReference<>(null);
    private static WeakReference<TextView> lockHintRef = new WeakReference<>(null);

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

        showHoldingTopPill(activity, activeSpeed);
        showLockTarget(activity, downX, downY, lockTargetBelow);
    }

    private static void handleHoldDrag(Activity activity, float currentY) {
        float deltaY = lockTargetBelow ? (currentY - downY) : (downY - currentY);
        float lockPx = dpFloat(activity, LOCK_THRESHOLD_DP);
        float unlockPx = dpFloat(activity, UNLOCK_HYSTERESIS_DP);

        boolean shouldLock = readyToLock ? (deltaY >= unlockPx) : (deltaY >= lockPx);
        if (shouldLock != readyToLock) {
            readyToLock = shouldLock;
            updateLockTargetState(activity, readyToLock);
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

        hideLockTarget();

        if (readyToLock) {
            readyToLock = false;
            lockedSpeed = true;
            setSpeedmasterActive(true);
            setShortsSpeed(activeSpeed);
            Activity activity = activityRef.get();
            if (activity != null && !activity.isFinishing()) {
                showLockedTopPill(activity, activeSpeed);
            }
            return;
        }

        if (lockedSpeed) {
            Activity activity = activityRef.get();
            if (activity != null && !activity.isFinishing()) {
                showLockedTopPill(activity, activeSpeed);
            }
            return;
        }

        setSpeedmasterActive(false);
        setShortsSpeed(previousSpeed);
        hideTopPill();
    }

    private static void unlockAndReset() {
        cancelScheduledHold();
        MAIN_HANDLER.removeCallbacks(REAPPLY_LOCKED_SPEED_RUNNABLE);
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        readyToLock = false;

        boolean wasActive = holdingSpeed || lockedSpeed;
        holdingSpeed = false;
        lockedSpeed = false;

        hideLockTarget();
        hideTopPill();

        if (wasActive) {
            setSpeedmasterActive(false);
            setShortsSpeed(previousSpeed);
        }
    }

    // -------------------------------------------------------------------------
    // Instagram Reels-style Top Pill:
    //   Holding:  [ 2x speed  ▸▸ ]
    //   Locked:   [ 🔒  2x speed  |  × ]  (crisp Canvas vectors, zero emojis)
    // -------------------------------------------------------------------------

    private static LinearLayout ensureTopPill(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        LinearLayout pill = topPillRef.get();
        if (pill != null && pill.getParent() == root) {
            return pill;
        }

        pill = new LinearLayout(activity);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(activity, 13), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        pill.setElevation(dp(activity, 14));
        pill.setVisibility(View.GONE);

        // Locked state leading padlock icon (vector Canvas)
        ImageView lockIcon = new ImageView(activity);
        PadlockDrawable topLockDrawable = new PadlockDrawable(Color.WHITE, true, dpFloat(activity, 1.4f));
        lockIcon.setImageDrawable(topLockDrawable);
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(dp(activity, 14), dp(activity, 14));
        lockLp.rightMargin = dp(activity, 6);
        pill.addView(lockIcon, lockLp);

        // Main label ("2x speed")
        TextView label = new TextView(activity);
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setLetterSpacing(0.01f);
        label.setSingleLine(true);
        pill.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // Holding state trailing double fast-forward arrows (animated vector Canvas)
        ImageView arrows = new ImageView(activity);
        FastForwardDrawable arrowsDrawable = new FastForwardDrawable(Color.WHITE);
        arrows.setImageDrawable(arrowsDrawable);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(activity, 18), dp(activity, 12));
        arrowLp.leftMargin = dp(activity, 6);
        pill.addView(arrows, arrowLp);

        // Locked state hairline divider
        View divider = new View(activity);
        divider.setBackgroundColor(0x40FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(activity, 1), dp(activity, 12));
        divLp.leftMargin = dp(activity, 9);
        divLp.rightMargin = dp(activity, 7);
        pill.addView(divider, divLp);

        // Locked state close "X" icon (vector Canvas)
        ImageView closeIcon = new ImageView(activity);
        closeIcon.setImageDrawable(new CloseIconDrawable(0xE6FFFFFF, dpFloat(activity, 1.5f)));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(activity, 13), dp(activity, 13));
        pill.addView(closeIcon, closeLp);

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        params.topMargin = dp(activity, 62);
        root.addView(pill, params);

        topPillRef = new WeakReference<>(pill);
        topLockIconRef = new WeakReference<>(lockIcon);
        topLabelRef = new WeakReference<>(label);
        topArrowsRef = new WeakReference<>(arrows);
        topDividerRef = new WeakReference<>(divider);
        topCloseRef = new WeakReference<>(closeIcon);
        arrowsDrawableRef = new WeakReference<>(arrowsDrawable);
        return pill;
    }

    private static void showHoldingTopPill(Activity activity, float speed) {
        try {
            LinearLayout pill = ensureTopPill(activity);
            if (pill == null) {
                return;
            }
            TextView label = topLabelRef.get();
            ImageView lockIcon = topLockIconRef.get();
            ImageView arrows = topArrowsRef.get();
            View divider = topDividerRef.get();
            ImageView close = topCloseRef.get();
            FastForwardDrawable ff = arrowsDrawableRef.get();

            if (label != null) label.setText(formatSpeed(speed) + " speed");
            if (lockIcon != null) lockIcon.setVisibility(View.GONE);
            if (arrows != null) arrows.setVisibility(View.VISIBLE);
            if (divider != null) divider.setVisibility(View.GONE);
            if (close != null) close.setVisibility(View.GONE);
            if (ff != null) ff.start();

            pill.setClickable(false);
            pill.setFocusable(false);
            pill.setOnClickListener(null);
            pill.setPadding(dp(activity, 14), dp(activity, 6), dp(activity, 12), dp(activity, 6));
            applyPillBg(pill, activity, 0x9E000000, 0x26FFFFFF, 0.75f);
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
                    .setDuration(130L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void showLockedTopPill(Activity activity, float speed) {
        try {
            LinearLayout pill = ensureTopPill(activity);
            if (pill == null) {
                return;
            }
            TextView label = topLabelRef.get();
            ImageView lockIcon = topLockIconRef.get();
            ImageView arrows = topArrowsRef.get();
            View divider = topDividerRef.get();
            ImageView close = topCloseRef.get();
            FastForwardDrawable ff = arrowsDrawableRef.get();

            if (ff != null) ff.stop();
            if (label != null) label.setText(formatSpeed(speed) + " speed");
            if (lockIcon != null) lockIcon.setVisibility(View.VISIBLE);
            if (arrows != null) arrows.setVisibility(View.GONE);
            if (divider != null) divider.setVisibility(View.VISIBLE);
            if (close != null) close.setVisibility(View.VISIBLE);

            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 11), dp(activity, 6));
            applyPillBg(pill, activity, 0xB8000000, 0x38FFFFFF, 0.75f);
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
                    .setDuration(160L)
                    .setInterpolator(new OvershootInterpolator(1.6f))
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void hideTopPill() {
        FastForwardDrawable ff = arrowsDrawableRef.get();
        if (ff != null) {
            ff.stop();
        }
        LinearLayout pill = topPillRef.get();
        if (pill == null) {
            return;
        }
        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setOnClickListener(null);
        pill.animate().cancel();
        pill.animate()
                .alpha(0f)
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(140L)
                .withEndAction(() -> pill.setVisibility(View.GONE))
                .start();
    }

    // -------------------------------------------------------------------------
    // Instagram Reels-style Slide-to-Lock Circular Padlock Target
    // -------------------------------------------------------------------------

    private static LinearLayout ensureLockTarget(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup root)) {
            return null;
        }
        LinearLayout group = lockGroupRef.get();
        if (group != null && group.getParent() == root) {
            return group;
        }

        group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setGravity(Gravity.CENTER_HORIZONTAL);
        group.setClickable(false);
        group.setFocusable(false);
        group.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        group.setElevation(dp(activity, 14));
        group.setVisibility(View.GONE);

        ImageView circle = new ImageView(activity);
        int size = dp(activity, 46);
        int pad = dp(activity, 12);
        circle.setPadding(pad, pad, pad, pad);
        PadlockDrawable drawable = new PadlockDrawable(Color.WHITE, false, dpFloat(activity, 1.7f));
        circle.setImageDrawable(drawable);
        group.addView(circle, new LinearLayout.LayoutParams(size, size));

        TextView hint = new TextView(activity);
        hint.setTextColor(0xE6FFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        hint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hint.setShadowLayer(dpFloat(activity, 4f), 0f, dpFloat(activity, 1f), 0xB3000000);
        hint.setSingleLine(true);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        hintLp.topMargin = dp(activity, 5);
        group.addView(hint, hintLp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START
        );
        root.addView(group, lp);

        lockGroupRef = new WeakReference<>(group);
        lockCircleRef = new WeakReference<>(circle);
        lockCircleDrawableRef = new WeakReference<>(drawable);
        lockHintRef = new WeakReference<>(hint);
        return group;
    }

    private static void showLockTarget(Activity activity, float anchorX, float anchorY, boolean below) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup root)) {
                return;
            }
            LinearLayout group = ensureLockTarget(activity);
            if (group == null) {
                return;
            }

            updateLockTargetState(activity, false);

            group.measure(
                    View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(root.getHeight(), View.MeasureSpec.AT_MOST)
            );
            int w = group.getMeasuredWidth();
            int h = group.getMeasuredHeight();
            int margin = dp(activity, 18);
            int offset = dp(activity, 68);

            float posX = anchorX - w / 2f;
            float maxX = Math.max(margin, root.getWidth() - w - margin);
            posX = Math.max(margin, Math.min(maxX, posX));

            float posY = below ? (anchorY + offset) : (anchorY - offset - h);
            float maxY = Math.max(margin, root.getHeight() - h - margin);
            posY = Math.max(margin, Math.min(maxY, posY));

            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) group.getLayoutParams();
            lp.leftMargin = Math.round(posX);
            lp.topMargin = Math.round(posY);
            group.setLayoutParams(lp);
            group.bringToFront();

            group.animate().cancel();
            group.setVisibility(View.VISIBLE);
            group.setAlpha(0f);
            group.setScaleX(0.76f);
            group.setScaleY(0.76f);
            group.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(170L)
                    .setInterpolator(new OvershootInterpolator(1.3f))
                    .start();
        } catch (Throwable ignored) {
        }
    }

    private static void updateLockTargetState(Activity activity, boolean lockedHighlight) {
        ImageView circle = lockCircleRef.get();
        PadlockDrawable drawable = lockCircleDrawableRef.get();
        TextView hint = lockHintRef.get();
        if (circle == null || drawable == null) {
            return;
        }

        if (lockedHighlight) {
            applyCircleBg(circle, activity, 0xF5FFFFFF, 0xFFFFFFFF, 1f);
            drawable.setState(0xFF111111, true);
            if (hint != null) {
                hint.setText("Release to lock");
                hint.setTextColor(Color.WHITE);
            }
            circle.animate().cancel();
            circle.animate()
                    .scaleX(1.2f)
                    .scaleY(1.2f)
                    .setDuration(110L)
                    .setInterpolator(new OvershootInterpolator(1.8f))
                    .start();
        } else {
            applyCircleBg(circle, activity, 0x8F000000, 0x66FFFFFF, 1f);
            drawable.setState(Color.WHITE, false);
            if (hint != null) {
                hint.setText("Lock " + formatSpeed(activeSpeed));
                hint.setTextColor(0xD9FFFFFF);
            }
            circle.animate().cancel();
            circle.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(110L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    private static void hideLockTarget() {
        LinearLayout group = lockGroupRef.get();
        if (group == null) {
            return;
        }
        group.animate().cancel();
        group.animate()
                .alpha(0f)
                .scaleX(0.76f)
                .scaleY(0.76f)
                .setDuration(120L)
                .withEndAction(() -> group.setVisibility(View.GONE))
                .start();
    }

    private static void applyPillBg(View view, Activity activity, int fillColor, int strokeColor, float strokeDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(fillColor);
        bg.setCornerRadius(dpFloat(activity, 999f));
        if (strokeDp > 0f) {
            bg.setStroke(Math.max(1, Math.round(dpFloat(activity, strokeDp))), strokeColor);
        }
        view.setBackground(bg);
    }

    private static void applyCircleBg(View view, Activity activity, int fillColor, int strokeColor, float strokeDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(fillColor);
        bg.setStroke(Math.max(1, Math.round(dpFloat(activity, strokeDp))), strokeColor);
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

    // -------------------------------------------------------------------------
    // Crisp Anti-Aliased Vector Canvas Drawables (Instagram Reels aesthetic)
    // -------------------------------------------------------------------------

    private static final class FastForwardDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri1 = new Path();
        private final Path tri2 = new Path();
        private ValueAnimator animator;
        private float phase = 0f;
        private int alpha = 255;

        FastForwardDrawable(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }

        void start() {
            stop();
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(680L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setRepeatMode(ValueAnimator.RESTART);
            animator.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidateSelf();
            });
            animator.start();
        }

        void stop() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            phase = 0f;
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            float w = b.width();
            float h = b.height();
            float cy = b.top + h * 0.5f;
            float tw = w * 0.44f;
            float th = h * 0.42f;

            tri1.reset();
            tri1.moveTo(b.left + w * 0.04f, cy - th);
            tri1.lineTo(b.left + w * 0.04f + tw, cy);
            tri1.lineTo(b.left + w * 0.04f, cy + th);
            tri1.close();

            tri2.reset();
            tri2.moveTo(b.left + w * 0.52f, cy - th);
            tri2.lineTo(b.left + w * 0.52f + tw, cy);
            tri2.lineTo(b.left + w * 0.52f, cy + th);
            tri2.close();
        }

        @Override
        public void draw(Canvas canvas) {
            float a1 = 0.45f + 0.55f * (float) (0.5 + 0.5 * Math.sin(phase * Math.PI * 2.0));
            float a2 = 0.45f + 0.55f * (float) (0.5 + 0.5 * Math.sin((phase - 0.3f) * Math.PI * 2.0));

            paint.setAlpha(Math.round(alpha * a1));
            canvas.drawPath(tri1, paint);
            paint.setAlpha(Math.round(alpha * a2));
            canvas.drawPath(tri2, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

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
            shacklePaint.setColor(color);
            shacklePaint.setStyle(Paint.Style.STROKE);
            shacklePaint.setStrokeWidth(strokePx);
            shacklePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setState(int color, boolean locked) {
            this.locked = locked;
            bodyPaint.setColor(color);
            shacklePaint.setColor(color);
            invalidateSelf();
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

            // Lock body
            float bw = w * 0.72f;
            float bh = h * 0.48f;
            float bl = l + (w - bw) / 2f;
            float bt = t + h * 0.44f;
            bodyRect.set(bl, bt, bl + bw, bt + bh);
            canvas.drawRoundRect(bodyRect, w * 0.14f, w * 0.14f, bodyPaint);

            // Shackle arc (closed when locked, raised slightly when unlocked)
            float sw = w * 0.42f;
            float sl = l + (w - sw) / 2f;
            float st = locked ? (t + h * 0.14f) : (t + h * 0.06f);
            float sb = st + h * 0.40f;
            shackleRect.set(sl, st, sl + sw, sb);
            canvas.drawArc(shackleRect, 180f, 180f, false, shacklePaint);

            float stemTop = st + (sb - st) * 0.5f;
            canvas.drawLine(sl, stemTop, sl, bt + 1f, shacklePaint);
            if (locked) {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt + 1f, shacklePaint);
            } else {
                canvas.drawLine(sl + sw, stemTop, sl + sw, bt - h * 0.10f, shacklePaint);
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

    private static final class CloseIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CloseIconDrawable(int color, float strokePx) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokePx);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float inset = Math.min(b.width(), b.height()) * 0.22f;
            canvas.drawLine(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset, paint);
            canvas.drawLine(b.right - inset, b.top + inset, b.left + inset, b.bottom - inset, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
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
