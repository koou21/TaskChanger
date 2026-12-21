package com.homeup.pixel.xposed

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.homeup.pixel.model.PrefsConstants
import com.homeup.pixel.model.TaskChangerConfig
import com.homeup.pixel.model.TaskLayoutType
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

object TaskChangerHook {
    private const val TAG = "HomeUpPixel"
    private const val TAG_CLEAR_ALL_BTN = "homeup_quick_clear_all_btn"
    private const val TAG_ORIG_VISIBILITY = 0x54434809

    private var targetPackage: String = ""
    private val hookedCount = AtomicInteger(0)
    private val receiverRegistered = AtomicBoolean(false)

    @Volatile
    private var activeRecentsViewRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var activeActionsViewRef: WeakReference<ViewGroup>? = null

    private val actionsToRecents = WeakHashMap<View, WeakReference<ViewGroup>>()
    private val cardTransforms = WeakHashMap<View, CardTransform>()
    private val basePageSpacings = WeakHashMap<View, Int>()
    private val savedOverviewProfileValues = WeakHashMap<Any, SavedOverviewProfile>()
    private val savedChipDefaults = WeakHashMap<View, SavedChipMetrics>()
    private val touchStates = WeakHashMap<View, CircularTouchState>()
    private val pendingInitialFocus = WeakHashMap<View, Boolean>()

    // Transition state per RecentsView (prevents Quick Switch & launch glitches)
    private val enterBlends = WeakHashMap<View, Float>()
    private val enterAnimators = WeakHashMap<View, ValueAnimator>()
    private val launchingRecents = WeakHashMap<View, Boolean>()
    private val launchSafetyRunnables = WeakHashMap<View, Runnable>()
    private val inOverviewState = WeakHashMap<View, Boolean>()
    private val guardedActionContainers = WeakHashMap<View, Boolean>()
    private val pendingSideTapLaunch = WeakHashMap<View, Runnable>()

    private var isApplyingLayout = false

    private data class SavedOverviewProfile(
        val rowSpacing: Int,
        val gridSideMargin: Int,
        val taskIconDrawableSizeGridPx: Int,
        val pageSpacing: Int
    )

    private data class SavedChipMetrics(
        val minWidthAllowed: Int,
        val collapsedMenuDefaultWidth: Int,
        val maxWidth: Int
    )

    private data class CircularTouchState(
        var downX: Float = 0f,
        var downY: Float = 0f,
        var startPage: Int = 0,
        var startScrollX: Int = 0,
        var active: Boolean = false
    )

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        targetPackage = lpparam.packageName
        val cl = lpparam.classLoader

        hookRecentsViewLifecycle(cl)
        hookNativeTaskSizing(cl)
        hookLayoutTransformsAndLaunch(cl)
        hookNativeGridMode(cl)
        hookCornerRadius(cl)
        hookCenterRunningApp(cl)
        hookOverviewActions(cl)
        hookCircularScroll(cl)

        XposedBridge.log("$TAG: Installed ${hookedCount.get()} hook groups in $targetPackage")
    }

    // -------------------------------------------------------------------------
    // 1. RecentsView lifecycle, live broadcast config sync & spacing
    // -------------------------------------------------------------------------

    private fun hookRecentsViewLifecycle(cl: ClassLoader) {
        val rvClass = findClass("com.android.quickstep.views.RecentsView", cl) ?: return

        safeHookAll(rvClass, "init", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                activeRecentsViewRef = WeakReference(rv)
                val actionsView = param.args.firstOrNull() as? ViewGroup
                if (actionsView != null) {
                    activeActionsViewRef = WeakReference(actionsView)
                    actionsToRecents[actionsView] = WeakReference(rv)
                    applyOverviewActionsConfig(actionsView)
                }
                ensureReceiverRegistered(rv.context)
            }
        })

        safeHookAll(rvClass, "onAttachedToWindow", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                activeRecentsViewRef = WeakReference(rv)
                ConfigHolder.reloadFromDiskIfStale()
                ensureReceiverRegistered(rv.context)
                val actions = getFieldSafe<ViewGroup>(rv, "mActionsView")
                if (actions != null) {
                    activeActionsViewRef = WeakReference(actions)
                    actionsToRecents[actions] = WeakReference(rv)
                    applyOverviewActionsConfig(actions)
                }
            }
        })

        safeHookAll(rvClass, "onWindowVisibilityChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                val visibility = param.args.firstOrNull() as? Int ?: return
                if (visibility == View.VISIBLE) {
                    ConfigHolder.reloadFromDiskIfStale()
                    rv.post {
                        applyLayoutToRecentsView(rv)
                        getFieldSafe<ViewGroup>(rv, "mActionsView")?.let {
                            applyOverviewActionsConfig(it)
                        }
                    }
                }
            }
        })

        val pvClass = findClass("com.android.launcher3.PagedView", cl)
        if (pvClass != null) {
            safeHook(pvClass, "setPageSpacing", Int::class.javaPrimitiveType, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!rvClass.isInstance(view)) return
                    val incoming = param.args[0] as? Int ?: return
                    basePageSpacings[view] = incoming

                    val cfg = ConfigHolder.current
                    if (!cfg.enabled) return
                    val density = view.resources.displayMetrics.density
                    if (cfg.layoutType == TaskLayoutType.GRID) {
                        val gridGap = (14f * density).roundToInt()
                        val deltaPx = (cfg.cardSpacing * 32f * density).roundToInt()
                        param.args[0] = max((8f * density).roundToInt(), gridGap + deltaPx)
                        return
                    }
                    // For MINI, give a crisp uniform distance between compact cards (18dp baseline + slider)
                    val base = if (cfg.layoutType == TaskLayoutType.MINI) {
                        max(incoming, (18f * density).roundToInt())
                    } else {
                        incoming
                    }
                    val deltaPx = (cfg.cardSpacing * 84f * density).roundToInt()
                    val adjusted = max((6f * density).roundToInt(), base + deltaPx)
                    param.args[0] = adjusted
                }
            })
        }

        hookedCount.incrementAndGet()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun ensureReceiverRegistered(context: Context) {
        if (!receiverRegistered.compareAndSet(false, true)) return
        try {
            val appCtx = context.applicationContext ?: context
            val filter = IntentFilter().apply {
                addAction(PrefsConstants.ACTION_CONFIG_UPDATED)
                addAction(PrefsConstants.ACTION_PING)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    when (action) {
                        PrefsConstants.ACTION_PING -> {
                            val pong = Intent(PrefsConstants.ACTION_PONG).apply {
                                setPackage(PrefsConstants.PACKAGE_NAME)
                                putExtra(PrefsConstants.EXTRA_LAUNCHER_PACKAGE, targetPackage)
                                putExtra(PrefsConstants.EXTRA_HOOK_COUNT, hookedCount.get())
                            }
                            runCatching { appCtx.sendBroadcast(pong) }
                        }

                        PrefsConstants.ACTION_CONFIG_UPDATED -> {
                            val prev = ConfigHolder.current
                            ConfigHolder.updateFromBroadcast(intent)
                            val next = ConfigHolder.current
                            val rv = activeRecentsViewRef?.get()
                            rv?.post {
                                refreshRecentsLive(rv, prev, next)
                            }
                            val actions = activeActionsViewRef?.get()
                                ?: rv?.let { getFieldSafe<ViewGroup>(it, "mActionsView") }
                            actions?.post {
                                applyOverviewActionsConfig(actions)
                            }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        } catch (t: Throwable) {
            receiverRegistered.set(false)
            XposedBridge.log("$TAG: Failed registering BroadcastReceiver: ${t.message}")
        }
    }

    private fun refreshRecentsLive(
        rv: ViewGroup,
        prev: TaskChangerConfig,
        next: TaskChangerConfig
    ) {
        try {
            val wasGrid = prev.enabled && prev.layoutType == TaskLayoutType.GRID
            val isGrid = next.enabled && next.layoutType == TaskLayoutType.GRID
            val currentlyInOverview = inOverviewState[rv] == true

            clearLaunchingState(rv)
            cancelPendingSideTap(rv)
            enterAnimators.remove(rv)?.cancel()
            enterBlends[rv] = if (currentlyInOverview) 1f else 0f

            // Re-apply spacing
            basePageSpacings[rv]?.let { callMethodSafe(rv, "setPageSpacing", it) }

            if (wasGrid != isGrid) {
                // Only enable mOverviewGridEnabled immediately if we are actively viewing Overview!
                callMethodSafe(rv, "setOverviewGridEnabled", isGrid && currentlyInOverview)
                if (!isGrid) {
                    callMethodSafe(rv, "setGridProgress", 0f)
                    for (i in 0 until rv.childCount) {
                        val child = rv.getChildAt(i) ?: continue
                        if (isTaskView(child)) {
                            callMethodSafe(child, "setGridProgress", 0f)
                            callMethodSafe(child, "setGridTranslationX", 0f)
                            callMethodSafe(child, "setGridTranslationY", 0f)
                            callMethodSafe(child, "setNonGridScale", 1f)
                            callMethodSafe(child, "setNonGridTranslationX", 0f)
                            callMethodSafe(child, "setBoxTranslationY", 0f)
                            restoreAppChipsOnTaskView(child)
                        }
                    }
                } else if (currentlyInOverview) {
                    callMethodSafe(rv, "setGridProgress", 1f)
                }
            }

            clearAllCardTransforms(rv)

            getDeviceProfileFromRecents(rv)?.let {
                tuneOverviewProfileForPhoneGrid(it, rv.resources.displayMetrics.density)
            }

            callMethodSafe(rv, "updateSizeAndPadding")
            callMethodSafe(rv, "updateTaskViewsSnapshotRadius")
            if (isGrid) {
                callMethodSafe(rv, "updateGridProperties")
                clampAllGridAppChips(rv)
            }
            callMethodSafe(rv, "updateCurveProperties")
            applyLayoutToRecentsView(rv)
            rv.requestLayout()
            rv.invalidate()

            // Re-sync page scroll position after layout so switching into Grid or Mini never starts off-center!
            rv.post {
                callMethodSafe(rv, "updateCurrentPageScroll")
                if (isGrid) {
                    clampAllGridAppChips(rv)
                }
                applyLayoutToRecentsView(rv)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: refreshRecentsLive error: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // 2. Native Task Sizing (Mini Mode & Card Scale baked into calculateTaskSize!)
    //    Preserves exact screen aspect ratio so getFullScreenScaleAndPivot maps
    //    pixel-for-pixel during Quick Switch, swipe-up, and app launch!
    // -------------------------------------------------------------------------

    private fun hookNativeTaskSizing(cl: ClassLoader) {
        val bciClass = findClass("com.android.quickstep.BaseContainerInterface", cl) ?: return

        safeHookAll(bciClass, "calculateTaskSize", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return

                val ctx = param.args.getOrNull(0) as? Context ?: return
                val dp = param.args.getOrNull(1) ?: return
                val outRect = param.args.getOrNull(2) as? Rect ?: return
                if (outRect.isEmpty) return

                val props = getFieldSafe<Any>(dp, "mDeviceProperties")
                val isLargeScreen = props?.let { getFieldSafe<Boolean>(it, "isLargeScreen") } ?: false

                // In Grid mode on a phone, align mLastComputedTaskSize with calculateLargeTileSize
                // (just like tablets!) so both rows sit symmetrically centered AND Quick Switch
                // still scales smoothly via nonGridScale!
                if (cfg.layoutType == TaskLayoutType.GRID && !isLargeScreen) {
                    val density = ctx.resources.displayMetrics.density
                    tuneOverviewProfileForPhoneGrid(dp, density)
                    callMethodSafe(param.thisObject, "calculateLargeTileSize", ctx, dp, outRect)
                    return
                }

                // Compute native scale factor for Mini Mode and/or custom Card Scale slider
                val baseScale = if (cfg.layoutType == TaskLayoutType.MINI) 0.74f else 1.0f
                val targetScale = (baseScale * cfg.cardScale).coerceIn(0.56f, 1.12f)

                if (abs(targetScale - 1.0f) > 0.005f) {
                    val cx = outRect.centerX()
                    val cy = outRect.centerY()
                    val screenW = props?.let { getFieldSafe<Int>(it, "widthPx") } ?: 0
                    val screenH = props?.let { getFieldSafe<Int>(it, "heightPx") } ?: 0
                    val newW = (outRect.width() * targetScale).roundToInt().coerceAtLeast(100)
                    val newH = if (screenW > 0 && screenH > 0) {
                        (newW.toFloat() * screenH.toFloat() / screenW.toFloat()).roundToInt().coerceAtLeast(160)
                    } else {
                        (outRect.height() * targetScale).roundToInt().coerceAtLeast(160)
                    }
                    outRect.set(
                        cx - newW / 2,
                        cy - newH / 2,
                        cx + newW / 2,
                        cy + newH / 2
                    )
                }

                // In Mini Mode, gently shift cards lower into the thumb-reachable zone
                if (cfg.layoutType == TaskLayoutType.MINI && props != null) {
                    val screenH = getFieldSafe<Int>(props, "heightPx") ?: 0
                    val insets = getFieldSafe<Rect>(props, "insets")
                    val bottomInset = insets?.bottom ?: 0
                    val ov = getFieldSafe<Any>(dp, "overviewProfile")
                    val actionsH = ov?.let { getFieldSafe<Int>(it, "actionsHeight") } ?: 0
                    val actionsMargin = ov?.let { getFieldSafe<Int>(it, "actionsTopMarginPx") } ?: 0
                    val density = ctx.resources.displayMetrics.density
                    val reservedBottom = bottomInset + actionsH + actionsMargin + (24f * density).roundToInt()
                    val desiredShift = (screenH * 0.055f).roundToInt()
                    val maxAllowedShift = max(0, (screenH - reservedBottom) - outRect.bottom)
                    val shiftY = min(desiredShift, maxAllowedShift)
                    if (shiftY > 0) {
                        outRect.offset(0, shiftY)
                    }
                }
            }
        })

        hookedCount.incrementAndGet()
    }

    // -------------------------------------------------------------------------
    // 3. Per-frame layout engine + silky Enter, Quick Switch & Launch handoff
    // -------------------------------------------------------------------------

    private fun hookLayoutTransformsAndLaunch(cl: ClassLoader) {
        val rvClass = findClass("com.android.quickstep.views.RecentsView", cl) ?: return
        val tvClass = findClass("com.android.quickstep.views.TaskView", cl) ?: return
        val tvuClass = findClass("com.android.quickstep.TaskViewUtils", cl)

        safeHookAll(rvClass, "updateCurveProperties", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                applyLayoutToRecentsView(rv)
            }
        })

        safeHookAll(rvClass, "onScrollChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                applyLayoutToRecentsView(rv)
            }
        })

        safeHookAll(rvClass, "onLayout", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                applyLayoutToRecentsView(rv)
                val cfg = ConfigHolder.current
                if (cfg.enabled && cfg.layoutType == TaskLayoutType.GRID) {
                    clampAllGridAppChips(rv)
                }
            }
        })

        safeHookAll(rvClass, "reset", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                clearLaunchingState(rv)
                cancelPendingSideTap(rv)
                inOverviewState[rv] = false
                enterAnimators.remove(rv)?.cancel()
                enterBlends[rv] = 0f
                setRemoteHandlesAlpha(rv, 1f)
                clearAllCardTransforms(rv)
                restoreCardsAlpha(rv)
                pendingInitialFocus.remove(rv)
            }
        })

        safeHookAll(rvClass, "onTaskLaunchAnimationEnd", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                clearLaunchingState(rv)
                restoreCardsAlpha(rv)
            }
        })

        safeHookAll(rvClass, "resetTaskVisuals", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return
                if (inOverviewState[rv] == true && launchingRecents[rv] != true) {
                    if (needsStaticTileInOverview(cfg.layoutType)) {
                        setRemoteHandlesAlpha(rv, 0f)
                    }
                    applyLayoutToRecentsView(rv)
                }
            }
        })

        safeHookAll(rvClass, "onDismissAnimationEnds", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return
                if (inOverviewState[rv] == true && launchingRecents[rv] != true) {
                    if (needsStaticTileInOverview(cfg.layoutType)) {
                        setRemoteHandlesAlpha(rv, 0f)
                    }
                    if (cfg.layoutType == TaskLayoutType.GRID) {
                        clampAllGridAppChips(rv)
                    }
                    applyLayoutToRecentsView(rv)
                }
            }
        })

        safeHook(tvClass, "applyScale", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                val parent = tv.parent as? View
                if (parent != null && launchingRecents[parent] == true) return
                val t = cardTransforms[tv] ?: return
                if (t.scale != 1f) {
                    val s = tv.scaleX * t.scale
                    tv.scaleX = s
                    tv.scaleY = s
                }
            }
        })

        safeHook(tvClass, "applyTranslationX", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                val parent = tv.parent as? ViewGroup ?: return
                if (launchingRecents[parent] == true) return

                // During dismiss spring reflow, RecentsDismissUtils animates dismissTranslationX
                // frame-by-frame without moving rv.scrollX or child.left. Recompute this card's
                // transform along the curve using its live visual X so neighbors glide smoothly
                // into the exact stack/tilt/carousel slot with zero overshoot or end-of-dismiss jump!
                if (!isApplyingLayout && inOverviewState[parent] == true) {
                    val cfg = ConfigHolder.current
                    if (cfg.enabled &&
                        (cfg.layoutType == TaskLayoutType.STACK ||
                            cfg.layoutType == TaskLayoutType.TILT_STACK ||
                            cfg.layoutType == TaskLayoutType.CAROUSEL)
                    ) {
                        val dismissTx = getFieldSafe<Float>(tv, "dismissTranslationX") ?: 0f
                        val offsetTx = getFieldSafe<Float>(tv, "taskOffsetTranslationX") ?: 0f
                        if (abs(dismissTx) > 0.5f || abs(offsetTx) > 0.5f) {
                            updateCardTransformDuringReflow(parent, tv, cfg, dismissTx + offsetTx)
                        }
                    }
                }

                val t = cardTransforms[tv] ?: return
                if (t.transX != 0f) {
                    tv.translationX = tv.translationX + t.transX
                }
            }
        })

        safeHook(tvClass, "applyTranslationY", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                val parent = tv.parent as? View
                if (parent != null && launchingRecents[parent] == true) return
                val t = cardTransforms[tv] ?: return
                if (t.transY != 0f) {
                    tv.translationY = tv.translationY + t.transY
                }
            }
        })

        safeHookAll(tvClass, "onFullscreenProgressChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                val parent = tv.parent as? ViewGroup ?: return
                if (launchingRecents[parent] == true) return
                if (rvClass.isInstance(parent)) {
                    applyLayoutToRecentsView(parent)
                }
            }
        })

        safeHook(tvClass, "resetViewTransforms", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                cardTransforms.remove(tv)
                tv.rotation = 0f
                tv.rotationY = 0f
            }
        })

        safeHook(tvClass, "onRecycle", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                cardTransforms.remove(tv)
                tv.rotation = 0f
                tv.rotationY = 0f
                tv.translationZ = 0f
            }
        })

        // ENTER RECENTS / QUICK SWITCH:
        // On gesture start (both swipe-up AND navbar Quick Switch), restore live-tile alpha = 1f,
        // keep overlap at 0f, and clear all custom transforms so navbar Quick Switch is 100% stock!
        safeHookAll(rvClass, "onGestureAnimationStart", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                clearLaunchingState(rv)
                cancelPendingSideTap(rv)
                inOverviewState[rv] = false
                pendingInitialFocus[rv] = true
                enterAnimators.remove(rv)?.cancel()
                enterBlends[rv] = 0f
                setRemoteHandlesAlpha(rv, 1f)
                clearAllCardTransforms(rv)
            }
        })

        safeHookAll(rvClass, "onGestureAnimationEnd", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                // CRITICAL: RecentsView.onGestureAnimationEnd clears mCurrentGestureEndTarget = null
                // at the end of the method! Capture it BEFORE the original method runs.
                val rv = param.thisObject as? ViewGroup ?: return
                param.setObjectExtra("endTarget", getFieldSafe<Any>(rv, "mCurrentGestureEndTarget"))
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return

                val endTarget = param.getObjectExtra("endTarget")
                if (endTarget?.toString() != "RECENTS") {
                    // Quick Switch (NEW_TASK / LAST_TASK) or HOME: stay completely hands-off!
                    inOverviewState[rv] = false
                    enterBlends[rv] = 0f
                    setRemoteHandlesAlpha(rv, 1f)
                    clearAllCardTransforms(rv)
                    return
                }

                inOverviewState[rv] = true

                // Switch running task to static screenshot (WITHOUT finishRecentsAnimation!)
                // and hide the behind-Recents live-tile SurfaceFlinger layer for ALL layouts
                // where cards overlap, tilt, or shift into Grid rows (fixes Grid ghost-behind bug!).
                val needsStaticTile = needsStaticTileInOverview(cfg.layoutType)

                val liveTile = getFieldSafe<Boolean>(rv, "mEnableDrawingLiveTile") ?: false
                if (needsStaticTile && liveTile) {
                    enterBlends[rv] = 0f
                    try {
                        XposedHelpers.callMethod(rv, "switchToScreenshot", Runnable {
                            rv.post {
                                if (inOverviewState[rv] != true || launchingRecents[rv] == true) return@post
                                setRemoteHandlesAlpha(rv, 0f)
                                if (cfg.layoutType == TaskLayoutType.GRID) {
                                    enterBlends[rv] = 1f
                                    clampAllGridAppChips(rv)
                                } else {
                                    startEnterBlendAnimator(rv)
                                }
                            }
                        })
                    } catch (_: Throwable) {
                        rv.post { startEnterBlendAnimator(rv) }
                    }
                } else {
                    rv.post {
                        enterBlends[rv] = 1f
                        applyLayoutToRecentsView(rv)
                    }
                }

                // Apply initial running-app centering preference once settled into Overview
                rv.post { applyInitialTaskFocus(rv, cfg) }
            }
        })

        // Tapping an edge/side card in Stack / Tilt Stack / Carousel:
        // Flat 2D SurfaceFlinger windows cannot match 3D-tilted overlapping cards tucked behind
        // the center card. Smoothly glide the tapped side card to center (~165ms) and then launch
        // it cleanly from center — zero blinking, zero clipping in front of the center card!
        safeHook(tvClass, "onClick", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return
                val layout = cfg.layoutType
                if (layout != TaskLayoutType.STACK &&
                    layout != TaskLayoutType.TILT_STACK &&
                    layout != TaskLayoutType.CAROUSEL
                ) return

                val tv = param.thisObject as? View ?: return
                val rv = (callMethodSafe(tv, "getRecentsView") as? ViewGroup) ?: return
                if (launchingRecents[rv] == true) return
                if ((callMethodSafe(rv, "isSplitSelectionActive") as? Boolean) == true) return
                val modalness = getFieldSafe<Float>(rv, "mTaskModalness") ?: 0f
                if (modalness > 0.05f) return

                val idx = rv.indexOfChild(tv)
                if (idx < 0) return
                val curPage = (callMethodSafe(rv, "getCurrentPage") as? Int) ?: idx
                val pageSpacing = getFieldSafe<Int>(rv, "mPageSpacing") ?: 0
                val stride = max(tv.width + pageSpacing, 1).toFloat()
                val rvCenterX = rv.scrollX + rv.width / 2f
                val childCenterX = (tv.left + tv.right) / 2f
                val absDelta = abs((childCenterX - rvCenterX) / stride)

                if (idx != curPage || absDelta > 0.14f) {
                    cancelPendingSideTap(rv)
                    // Smoothly glide card out of the stack to center, then launch cleanly!
                    try {
                        XposedHelpers.callMethod(rv, "snapToPage", idx, 165)
                    } catch (_: Throwable) {
                        callMethodSafe(rv, "snapToPage", idx)
                    }
                    val launchRunnable = Runnable {
                        pendingSideTapLaunch.remove(rv)
                        if (!rv.isAttachedToWindow || inOverviewState[rv] != true) return@Runnable
                        if (launchingRecents[rv] == true) return@Runnable
                        val isDragging = (callMethodSafe(rv, "isHandlingTouch") as? Boolean) ?: false
                        if (isDragging) return@Runnable
                        val nowPage = (callMethodSafe(rv, "getCurrentPage") as? Int) ?: -1
                        if (nowPage == idx) {
                            callMethodSafe(tv, "launchWithAnimation")
                        }
                    }
                    pendingSideTapLaunch[rv] = launchRunnable
                    rv.postDelayed(launchRunnable, 175L)
                    param.result = null
                }
            }
        })

        // Lock launch state IMMEDIATELY when launchWithAnimation starts (50-150ms before
        // composeRecentsLaunchAnimator arrives from WM Shell!) so onStateTransitionStart(NORMAL)
        // never resets our Stack/Tilt/Carousel cards back to Pixel List or lets the left card
        // pop in front of the centered card!
        safeHook(tvClass, "launchWithAnimation", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return
                val tv = param.thisObject as? View ?: return
                val rv = (callMethodSafe(tv, "getRecentsView") as? ViewGroup) ?: return
                cancelPendingSideTap(rv)
                markLaunchingState(rv)
                enterAnimators.remove(rv)?.cancel()

                val layout = cfg.layoutType
                if (layout == TaskLayoutType.STACK ||
                    layout == TaskLayoutType.TILT_STACK ||
                    layout == TaskLayoutType.CAROUSEL
                ) {
                    // Guarantee the launched card stays strictly in front of ALL neighbors
                    // (especially the left neighbor, which has a higher ViewGroup child index!)
                    val density = rv.resources.displayMetrics.density
                    tv.translationZ = 40f * density
                    callMethodSafe(tv, "setColorTint", 0f, Color.BLACK)
                }
            }
        })

        // Restore live-tile alpha right before launchAsLiveTile so tapping the open app
        // uses Pixel Launcher's 100% native live-tile zoom!
        // In Grid mode, TaskViewSimulator.setDp() ALREADY configured mIsGridTask = true
        // with mFullTaskSize = GridTaskSize (so mPositionHelper's matrix already matches the Grid cell!).
        // Simply clear mIsAnimatingToCarousel = false & carouselScale = 1f so getFullScreenScale()
        // zooms 1:1 from the exact Grid cell to fullscreen with ZERO over-zoom!
        safeHookAll(tvClass, "launchAsLiveTile", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val tv = param.thisObject as? View ?: return
                val rv = (callMethodSafe(tv, "getRecentsView") as? ViewGroup) ?: return
                markLaunchingState(rv)
                val cfg = ConfigHolder.current
                if (cfg.enabled &&
                    cfg.layoutType == TaskLayoutType.GRID &&
                    ((callMethodSafe(rv, "showAsGrid") as? Boolean) == true)
                ) {
                    val isLarge = (callMethodSafe(tv, "isLargeTile") as? Boolean) ?: false
                    val handles = callMethodSafe(rv, "getRemoteTargetHandles") as? Array<*>
                    if (handles != null && !isLarge) {
                        for (h in handles) {
                            if (h == null) continue
                            val sim = callMethodSafe(h, "getTaskViewSimulator") ?: continue
                            val alreadyGrid = getFieldSafe<Boolean>(sim, "mIsGridTask") ?: false
                            if (!alreadyGrid) {
                                XposedHelpers.setBooleanField(sim, "mIsGridTask", true)
                                XposedHelpers.setBooleanField(sim, "mLayoutValid", false)
                                callMethodSafe(sim, "calculateTaskSize")
                            }
                            XposedHelpers.setBooleanField(sim, "mIsAnimatingToCarousel", false)
                            getFieldSafe<Any>(sim, "carouselScale")?.let { af ->
                                XposedHelpers.setFloatField(af, "value", 1f)
                            }
                        }
                    }
                }
                setRemoteHandlesAlpha(rv, 1f)
            }
        })

        safeHookAll(rvClass, "createAdjacentPageAnimForTaskLaunch", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val rv = param.thisObject as? ViewGroup ?: return
                val launchedTv = param.args.firstOrNull() as? View ?: return
                val animSet = param.result as? AnimatorSet ?: return
                val cfg = ConfigHolder.current
                if (!cfg.enabled) return

                prepareLaunchAnimation(rv, launchedTv, animSet)
            }
        })

        if (tvuClass != null) {
            safeHookAll(tvuClass, "initTaskViewSimulatorsForRemoteTargetHandles", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled) return

                    val handles = param.args.getOrNull(0) as? List<*> ?: return
                    val rv = param.args.getOrNull(2) as? ViewGroup ?: return
                    val tv = param.args.getOrNull(3) as? View ?: return
                    val pendingAnim = param.args.getOrNull(4)

                    val isGridNow = cfg.layoutType == TaskLayoutType.GRID &&
                        ((callMethodSafe(rv, "showAsGrid") as? Boolean) == true)
                    val t = cardTransforms[tv]

                    val animatedFloatValueProp = runCatching {
                        val afCls = findClass("com.android.launcher3.anim.AnimatedFloat", cl)
                        afCls?.let { XposedHelpers.getStaticObjectField(it, "VALUE") }
                    }.getOrNull()
                    val touchResponseInterp = runCatching {
                        val iCls = findClass("com.android.app.animation.Interpolators", cl)
                        iCls?.let { XposedHelpers.getStaticObjectField(it, "TOUCH_RESPONSE") }
                    }.getOrNull()

                    val snapView = (callMethodSafe(tv, "getSnapshotViews") as? Array<*>)
                        ?.firstOrNull() as? View
                    val snapRectPts = if (isGridNow) measureViewInRootCoords(snapView ?: tv, cl) else null

                    for (handle in handles) {
                        if (handle == null) continue
                        val sim = callMethodSafe(handle, "getTaskViewSimulator") ?: continue

                        if (isGridNow) {
                            val isLarge = (callMethodSafe(tv, "isLargeTile") as? Boolean) ?: false
                            if (!isLarge) {
                                val alreadyGrid = getFieldSafe<Boolean>(sim, "mIsGridTask") ?: false
                                if (!alreadyGrid) {
                                    XposedHelpers.setBooleanField(sim, "mIsGridTask", true)
                                    XposedHelpers.setBooleanField(sim, "mLayoutValid", false)
                                    callMethodSafe(sim, "calculateTaskSize")
                                }
                                XposedHelpers.setBooleanField(sim, "mIsAnimatingToCarousel", false)
                                getFieldSafe<Any>(sim, "carouselScale")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", 1f)
                                }
                            }

                            // Align the launching app surface pixel-for-pixel onto the exact tapped Grid cell
                            // (top-left, top-right, bottom-left, bottom-right, scrolled anywhere!) using
                            // screen-space taskGridTranslationX/Y -> 0f, and zero out the phone scroll offset!
                            val taskRect = getFieldSafe<Rect>(sim, "mTaskRect")
                            if (snapRectPts != null && taskRect != null && !taskRect.isEmpty) {
                                val dx = (snapRectPts[0] + snapRectPts[2]) / 2f - taskRect.exactCenterX()
                                val dy = (snapRectPts[1] + snapRectPts[3]) / 2f - taskRect.exactCenterY()

                                getFieldSafe<Any>(sim, "recentsViewScroll")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", 0f)
                                }
                                getFieldSafe<Any>(sim, "taskPrimaryTranslation")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", 0f)
                                }
                                getFieldSafe<Any>(sim, "taskSecondaryTranslation")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", 0f)
                                }

                                getFieldSafe<Any>(sim, "taskGridTranslationX")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", dx)
                                    if (abs(dx) > 0.5f &&
                                        pendingAnim != null &&
                                        animatedFloatValueProp != null &&
                                        touchResponseInterp != null
                                    ) {
                                        callMethodSafe(pendingAnim, "setFloat", af, animatedFloatValueProp, 0f, touchResponseInterp)
                                    }
                                }
                                getFieldSafe<Any>(sim, "taskGridTranslationY")?.let { af ->
                                    XposedHelpers.setFloatField(af, "value", dy)
                                    if (abs(dy) > 0.5f &&
                                        pendingAnim != null &&
                                        animatedFloatValueProp != null &&
                                        touchResponseInterp != null
                                    ) {
                                        callMethodSafe(pendingAnim, "setFloat", af, animatedFloatValueProp, 0f, touchResponseInterp)
                                    }
                                }
                            }
                        } else if (t != null && !t.isIdentity) {
                            if (abs(t.transX) > 1f) {
                                getFieldSafe<Any>(sim, "taskPrimaryTranslation")?.let { af ->
                                    val cur = getFieldSafe<Float>(af, "value") ?: 0f
                                    XposedHelpers.setFloatField(af, "value", cur + t.transX)
                                    if (pendingAnim != null && animatedFloatValueProp != null && touchResponseInterp != null) {
                                        callMethodSafe(pendingAnim, "setFloat", af, animatedFloatValueProp, 0f, touchResponseInterp)
                                    }
                                }
                            }
                            if (abs(t.transY) > 1f) {
                                getFieldSafe<Any>(sim, "taskSecondaryTranslation")?.let { af ->
                                    val cur = getFieldSafe<Float>(af, "value") ?: 0f
                                    XposedHelpers.setFloatField(af, "value", cur + t.transY)
                                    if (pendingAnim != null && animatedFloatValueProp != null && touchResponseInterp != null) {
                                        callMethodSafe(pendingAnim, "setFloat", af, animatedFloatValueProp, 0f, touchResponseInterp)
                                    }
                                }
                            }
                        }
                    }
                }
            })

            safeHookAll(tvuClass, "createRecentsWindowAnimator", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val rv = param.args.getOrNull(0) as? ViewGroup ?: return
                    val tv = param.args.getOrNull(1) as? View ?: return
                    val pendingAnim = param.args.getOrNull(9) ?: return
                    if ((callMethodSafe(rv, "showAsGrid") as? Boolean) != true) return
                    if ((callMethodSafe(tv, "isRunningTask") as? Boolean) != true) return
                    if ((callMethodSafe(tv, "isLargeTile") as? Boolean) == true) return

                    val handles = callMethodSafe(rv, "getRemoteTargetHandles") as? Array<*> ?: return
                    val afValueProp = runCatching {
                        findClass("com.android.launcher3.anim.AnimatedFloat", cl)
                            ?.let { XposedHelpers.getStaticObjectField(it, "VALUE") }
                    }.getOrNull() ?: return
                    val touchResp = runCatching {
                        findClass("com.android.app.animation.Interpolators", cl)
                            ?.let { XposedHelpers.getStaticObjectField(it, "TOUCH_RESPONSE") }
                    }.getOrNull() ?: return

                    // Smoothly zero any scrolled Grid offset / row Y offset as the running task expands to fullscreen!
                    for (h in handles) {
                        if (h == null) continue
                        val sim = callMethodSafe(h, "getTaskViewSimulator") ?: continue
                        for (fieldName in arrayOf(
                            "recentsViewScroll",
                            "taskGridTranslationX",
                            "taskGridTranslationY",
                            "taskPrimaryTranslation",
                            "taskSecondaryTranslation"
                        )) {
                            getFieldSafe<Any>(sim, fieldName)?.let { af ->
                                val v = getFieldSafe<Float>(af, "value") ?: 0f
                                if (abs(v) > 0.5f) {
                                    callMethodSafe(pendingAnim, "setFloat", af, afValueProp, 0f, touchResp)
                                }
                            }
                        }
                    }
                }
            })

            safeHookAll(tvuClass, "composeRecentsLaunchAnimator", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    // Mark launching BEFORE composeRecentsLaunchAnimator calls dispatchOnStart() ->
                    // onStateTransitionStart(NORMAL) so cards NEVER snap back to stock Pixel List!
                    val rv = param.args.getOrNull(7) as? ViewGroup ?: return
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled) return
                    markLaunchingState(rv)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val animSet = param.args.getOrNull(0) as? AnimatorSet ?: return
                    val rv = param.args.getOrNull(7) as? ViewGroup ?: return
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled) return
                    val launchedView = param.args.getOrNull(1) as? View
                    prepareLaunchAnimation(rv, launchedView, animSet)
                }
            })
        }

        hookedCount.incrementAndGet()
    }

    private fun markLaunchingState(rv: ViewGroup) {
        launchingRecents[rv] = true
        launchSafetyRunnables.remove(rv)?.let { rv.removeCallbacks(it) }
        val safety = Runnable {
            launchSafetyRunnables.remove(rv)
            if (launchingRecents.remove(rv) == true) {
                restoreCardsAlpha(rv)
            }
        }
        launchSafetyRunnables[rv] = safety
        rv.postDelayed(safety, 1200L)
    }

    private fun clearLaunchingState(rv: ViewGroup) {
        launchingRecents.remove(rv)
        launchSafetyRunnables.remove(rv)?.let { rv.removeCallbacks(it) }
    }

    private fun cancelPendingSideTap(rv: ViewGroup) {
        pendingSideTapLaunch.remove(rv)?.let { rv.removeCallbacks(it) }
    }

    private fun prepareLaunchAnimation(rv: ViewGroup, launchedTv: View?, animSet: AnimatorSet) {
        markLaunchingState(rv)
        enterAnimators.remove(rv)?.cancel()

        if (launchedTv != null && isTaskView(launchedTv)) {
            val density = rv.resources.displayMetrics.density
            val layout = ConfigHolder.current.layoutType
            if (layout == TaskLayoutType.STACK ||
                layout == TaskLayoutType.TILT_STACK ||
                layout == TaskLayoutType.CAROUSEL
            ) {
                launchedTv.translationZ = 40f * density
            }
            if (launchedTv.rotationY != 0f) {
                animSet.play(ObjectAnimator.ofFloat(launchedTv, View.ROTATION_Y, launchedTv.rotationY, 0f).setDuration(140))
            }
            if (launchedTv.rotation != 0f) {
                animSet.play(ObjectAnimator.ofFloat(launchedTv, View.ROTATION, launchedTv.rotation, 0f).setDuration(140))
            }
            callMethodSafe(launchedTv, "setColorTint", 0f, Color.BLACK)
        }

        val layout = ConfigHolder.current.layoutType
        if (layout == TaskLayoutType.STACK ||
            layout == TaskLayoutType.TILT_STACK ||
            layout == TaskLayoutType.CAROUSEL ||
            layout == TaskLayoutType.GRID
        ) {
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i) ?: continue
                if (!isTaskView(child) || child === launchedTv) continue
                animSet.play(ObjectAnimator.ofFloat(child, View.ALPHA, child.alpha, 0f).setDuration(140))
            }
        }

        animSet.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                clearLaunchingState(rv)
                restoreCardsAlpha(rv)
            }

            override fun onAnimationCancel(animation: Animator) {
                clearLaunchingState(rv)
                restoreCardsAlpha(rv)
            }
        })
    }

    private fun restoreCardsAlpha(rv: ViewGroup) {
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (isTaskView(child) && child.alpha < 1f) {
                child.alpha = 1f
            }
        }
    }

    private fun setRemoteHandlesAlpha(rv: ViewGroup, alpha: Float) {
        try {
            val handles = callMethodSafe(rv, "getRemoteTargetHandles") as? Array<*> ?: return
            for (h in handles) {
                if (h == null) continue
                val tp = callMethodSafe(h, "getTransformParams") ?: continue
                val sim = callMethodSafe(h, "getTaskViewSimulator") ?: continue
                callMethodSafe(tp, "setTargetAlpha", alpha)
                callMethodSafe(sim, "apply", tp)
            }
        } catch (_: Throwable) {
        }
    }

    private fun startEnterBlendAnimator(rv: ViewGroup) {
        if (launchingRecents[rv] == true || inOverviewState[rv] != true) return
        val cur = enterBlends[rv] ?: 0f
        if (cur >= 0.99f) {
            enterBlends[rv] = 1f
            applyLayoutToRecentsView(rv)
            return
        }
        enterAnimators.remove(rv)?.cancel()
        val anim = ValueAnimator.ofFloat(cur, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { va ->
                if (launchingRecents[rv] == true || inOverviewState[rv] != true) {
                    va.cancel()
                    return@addUpdateListener
                }
                enterBlends[rv] = va.animatedValue as Float
                applyLayoutToRecentsView(rv)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    enterAnimators.remove(rv)
                }
            })
        }
        enterAnimators[rv] = anim
        anim.start()
    }

    private fun applyLayoutToRecentsView(rv: ViewGroup) {
        if (isApplyingLayout) return
        if (launchingRecents[rv] == true) return

        val cfg = ConfigHolder.current
        if (!cfg.enabled ||
            cfg.layoutType == TaskLayoutType.GRID ||
            cfg.layoutType == TaskLayoutType.LIST ||
            cfg.layoutType == TaskLayoutType.MINI
        ) {
            if (cardTransforms.isNotEmpty()) {
                isApplyingLayout = true
                try {
                    clearAllCardTransforms(rv)
                } finally {
                    isApplyingLayout = false
                }
            }
            return
        }

        val width = rv.width
        val height = rv.height
        if (width <= 0 || height <= 0) return

        isApplyingLayout = true
        try {
            rv.clipChildren = false
            rv.clipToPadding = false

            val density = rv.resources.displayMetrics.density
            val rvCenterX = rv.scrollX + width / 2f
            val pageSpacing = getFieldSafe<Int>(rv, "mPageSpacing") ?: 0
            val modalness = getFieldSafe<Float>(rv, "mTaskModalness") ?: 0f
            val splitActive = (callMethodSafe(rv, "isSplitSelectionActive") as? Boolean) ?: false
            val gestureActive = (callMethodSafe(rv, "isGestureActive") as? Boolean) ?: false
            val runningHidden = getFieldSafe<Boolean>(rv, "mRunningTaskTileHidden") ?: false
            val adjOffset = abs(getFieldSafe<Float>(rv, "mAdjacentPageHorizontalOffset") ?: 0f)
            val rvFullscreen = getFieldSafe<Float>(rv, "mFullscreenProgress") ?: 0f
            val detachProgress = getFieldSafe<Float>(rv, "mDesktopCarouselDetachProgress") ?: 0f
            val isQuickSwitchOrFullscreen = rv.scaleX > 1.03f || rvFullscreen > 0.02f || detachProgress > 0.02f

            // Default blend to 0f unless we are explicitly in Overview state (so Quick Switch NEVER gets transforms!)
            val blend = if (inOverviewState[rv] == true) (enterBlends[rv] ?: 1f) else 0f

            val globalWeight = if (gestureActive || runningHidden || splitActive || isQuickSwitchOrFullscreen) {
                0f
            } else {
                blend * (1f - modalness).coerceIn(0f, 1f) * (1f - adjOffset).coerceIn(0f, 1f)
            }

            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i) ?: continue
                if (!isTaskView(child)) continue
                if (child.width <= 0) continue

                val fullscreenProgress = getFieldSafe<Float>(child, "fullscreenProgress") ?: 0f
                val dismissTy = getFieldSafe<Float>(child, "dismissTranslationY") ?: 0f
                val isDismissing = (getFieldSafe<Boolean>(child, "isBeingDismissed") ?: false) ||
                    (getFieldSafe<Boolean>(child, "isBeingDraggedForDismissal") ?: false) ||
                    abs(dismissTy) > 2f

                val effectWeight = globalWeight * (1f - fullscreenProgress).coerceIn(0f, 1f)

                val dismissTx = getFieldSafe<Float>(child, "dismissTranslationX") ?: 0f
                val offsetTx = getFieldSafe<Float>(child, "taskOffsetTranslationX") ?: 0f
                val childCenterX = (child.left + child.right) / 2f + dismissTx + offsetTx
                val stride = max(child.width + pageSpacing, 1).toFloat()
                val delta = (childCenterX - rvCenterX) / stride

                val t = LayoutMath.compute(
                    config = cfg,
                    delta = delta,
                    stride = stride,
                    density = density,
                    effectWeight = effectWeight,
                    isDismissing = isDismissing
                )

                val prev = cardTransforms[child]
                if (t.isIdentity) {
                    if (prev != null && !prev.isIdentity) {
                        cardTransforms.remove(child)
                        child.rotation = 0f
                        child.rotationY = 0f
                        child.translationZ = 0f
                        callMethodSafe(child, "setColorTint", 0f, Color.BLACK)
                        reapplyTaskViewTransform(child)
                    }
                    continue
                }

                cardTransforms[child] = t

                if (t.rotationY != 0f) {
                    child.cameraDistance = 12000f * density
                }
                if (fullscreenProgress < 0.02f && !isDismissing) {
                    child.pivotX = child.width / 2f
                    child.pivotY = child.height / 2f
                }
                child.rotationY = t.rotationY
                child.rotation = t.rotation
                child.translationZ = t.translationZ

                if (!splitActive && modalness < 0.01f && !isDismissing) {
                    callMethodSafe(child, "setColorTint", t.tintAlpha, Color.BLACK)
                }

                reapplyTaskViewTransform(child)
            }
        } finally {
            isApplyingLayout = false
        }
    }

    private fun clearAllCardTransforms(rv: ViewGroup) {
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (!isTaskView(child)) continue
            val hadTransform = cardTransforms.remove(child) != null
            child.rotation = 0f
            child.rotationY = 0f
            child.translationZ = 0f
            if (hadTransform) {
                callMethodSafe(child, "setColorTint", 0f, Color.BLACK)
                reapplyTaskViewTransform(child)
            }
        }
    }

    private fun reapplyTaskViewTransform(tv: View) {
        callMethodSafe(tv, "applyScale")
        callMethodSafe(tv, "applyTranslationX")
        callMethodSafe(tv, "applyTranslationY")
    }

    private fun needsStaticTileInOverview(layout: TaskLayoutType): Boolean =
        layout == TaskLayoutType.STACK ||
            layout == TaskLayoutType.TILT_STACK ||
            layout == TaskLayoutType.CAROUSEL ||
            layout == TaskLayoutType.GRID

    private fun updateCardTransformDuringReflow(
        rv: ViewGroup,
        tv: View,
        cfg: TaskChangerConfig,
        reflowOffsetX: Float
    ) {
        if (isApplyingLayout || tv.width <= 0 || rv.width <= 0) return
        isApplyingLayout = true
        try {
            val density = rv.resources.displayMetrics.density
            val rvCenterX = rv.scrollX + rv.width / 2f
            val pageSpacing = getFieldSafe<Int>(rv, "mPageSpacing") ?: 0
            val modalness = getFieldSafe<Float>(rv, "mTaskModalness") ?: 0f
            val splitActive = (callMethodSafe(rv, "isSplitSelectionActive") as? Boolean) ?: false
            val fullscreenProgress = getFieldSafe<Float>(tv, "fullscreenProgress") ?: 0f
            val dismissTy = getFieldSafe<Float>(tv, "dismissTranslationY") ?: 0f
            val isDismissing = (getFieldSafe<Boolean>(tv, "isBeingDismissed") ?: false) ||
                (getFieldSafe<Boolean>(tv, "isBeingDraggedForDismissal") ?: false) ||
                abs(dismissTy) > 2f

            val blend = enterBlends[rv] ?: 1f
            val effectWeight = blend *
                (1f - modalness).coerceIn(0f, 1f) *
                (1f - fullscreenProgress).coerceIn(0f, 1f)

            val childCenterX = (tv.left + tv.right) / 2f + reflowOffsetX
            val stride = max(tv.width + pageSpacing, 1).toFloat()
            val delta = (childCenterX - rvCenterX) / stride

            val t = LayoutMath.compute(
                config = cfg,
                delta = delta,
                stride = stride,
                density = density,
                effectWeight = effectWeight,
                isDismissing = isDismissing
            )

            if (t.isIdentity) {
                cardTransforms.remove(tv)
                tv.rotation = 0f
                tv.rotationY = 0f
                tv.translationZ = 0f
                callMethodSafe(tv, "setColorTint", 0f, Color.BLACK)
            } else {
                cardTransforms[tv] = t
                if (t.rotationY != 0f) {
                    tv.cameraDistance = 12000f * density
                }
                if (fullscreenProgress < 0.02f && !isDismissing) {
                    tv.pivotX = tv.width / 2f
                    tv.pivotY = tv.height / 2f
                }
                tv.rotationY = t.rotationY
                tv.rotation = t.rotation
                tv.translationZ = t.translationZ
                if (!splitActive && modalness < 0.01f && !isDismissing) {
                    callMethodSafe(tv, "setColorTint", t.tintAlpha, Color.BLACK)
                }
            }
            callMethodSafe(tv, "applyScale")
            callMethodSafe(tv, "applyTranslationY")
        } finally {
            isApplyingLayout = false
        }
    }

    private fun measureViewInRootCoords(view: View, cl: ClassLoader): FloatArray? {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return null
        val pts = floatArrayOf(0f, 0f, w, h)
        try {
            val utilsCls = findClass("com.android.launcher3.Utilities", cl)
            val root = view.rootView
            if (utilsCls != null && root != null) {
                XposedHelpers.callStaticMethod(
                    utilsCls,
                    "getDescendantCoordRelativeToAncestor",
                    view,
                    root,
                    pts,
                    false,
                    false
                )
                return pts
            }
        } catch (_: Throwable) {
        }
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return floatArrayOf(loc[0].toFloat(), loc[1].toFloat(), loc[0] + w, loc[1] + h)
    }

    // -------------------------------------------------------------------------
    // 4. Native 2-Row Grid Mode (state-aware so Quick Switch stays 100% native!)
    // -------------------------------------------------------------------------

    private fun hookNativeGridMode(cl: ClassLoader) {
        val overviewStateClass = findClass("com.android.launcher3.uioverrides.states.OverviewState", cl)
        val rvClass = findClass("com.android.quickstep.views.RecentsView", cl)
        val tvClass = findClass("com.android.quickstep.views.TaskView", cl)
        val bciClass = findClass("com.android.quickstep.BaseContainerInterface", cl)
        val chipClass = findClass("com.android.quickstep.views.IconAppChipView", cl)
        val tvsClass = findClass("com.android.quickstep.util.TaskViewSimulator", cl)

        // Native tablet Grid pipeline for TaskViewSimulator:
        // 1) setDp(): mark non-desktop tasks as mIsGridTask = true so mFullTaskSize = GridTaskSize
        //    and mCarouselTaskSize = LargeTileSize (exact Pixel tablet architecture!).
        // 2) addAppToCarouselAnim(): set mIsAnimatingToCarousel = true & carouselScale = carouselW / gridW
        //    so Quick Switch & initial swipe-up stay 100% fullscreen, and RecentsViewUtils.onPrepareGestureEndAnimation
        //    natively shrinks & glides the live app seamlessly straight into its Grid cell!
        if (tvsClass != null) {
            safeHookAll(tvsClass, "setDp", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val dp = param.args.firstOrNull() ?: return
                    val props = getFieldSafe<Any>(dp, "mDeviceProperties")
                    val isLargeScreen = props?.let { getFieldSafe<Boolean>(it, "isLargeScreen") } ?: false
                    if (isLargeScreen) return
                    val isDesktop = getFieldSafe<Boolean>(param.thisObject, "mIsDesktopTask") ?: false
                    if (isDesktop) return

                    val ctx = getFieldSafe<Context>(param.thisObject, "mContext")
                    val density = ctx?.resources?.displayMetrics?.density
                        ?: android.content.res.Resources.getSystem().displayMetrics.density
                    tuneOverviewProfileForPhoneGrid(dp, density)

                    XposedHelpers.setBooleanField(param.thisObject, "mIsGridTask", true)
                    XposedHelpers.setBooleanField(param.thisObject, "mLayoutValid", false)
                    callMethodSafe(param.thisObject, "calculateTaskSize")
                }
            })

            safeHookAll(tvsClass, "addAppToCarouselAnim", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val dp = getFieldSafe<Any>(param.thisObject, "mDp") ?: return
                    val props = getFieldSafe<Any>(dp, "mDeviceProperties")
                    val isLargeScreen = props?.let { getFieldSafe<Boolean>(it, "isLargeScreen") } ?: false
                    if (isLargeScreen) return
                    val isDesktop = param.args.getOrNull(2) as? Boolean ?: false
                    if (isDesktop) return
                    val isGridTask = getFieldSafe<Boolean>(param.thisObject, "mIsGridTask") ?: false
                    if (!isGridTask) return

                    val carouselRect = getFieldSafe<Rect>(param.thisObject, "mCarouselTaskSize") ?: return
                    val fullRect = getFieldSafe<Rect>(param.thisObject, "mFullTaskSize") ?: return
                    if (fullRect.width() <= 0 || carouselRect.width() <= 0) return

                    XposedHelpers.setBooleanField(param.thisObject, "mIsAnimatingToCarousel", true)
                    getFieldSafe<Any>(param.thisObject, "carouselScale")?.let { af ->
                        val ratio = carouselRect.width().toFloat() / fullRect.width().toFloat()
                        XposedHelpers.setFloatField(af, "value", ratio)
                    }
                }
            })
        }

        // Hook ONLY OverviewState.displayOverviewTasksAsGrid (NOT BackgroundAppState / QuickSwitchState!)
        // RecentsView.showAsGrid() natively delegates to this, so Overview uses Grid while
        // navbar Quick Switch stays 100% fullscreen horizontal!
        if (overviewStateClass != null) {
            safeHookAll(overviewStateClass, "displayOverviewTasksAsGrid", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (cfg.enabled && cfg.layoutType == TaskLayoutType.GRID) {
                        param.result = true
                    }
                }
            })
        }

        if (rvClass != null) {
            // Let Pixel Launcher's native showAsGrid() decide via OverviewState.displayOverviewTasksAsGrid,
            // with an extra safety guard so Quick Switch / fullscreen scaling NEVER enter Grid mode!
            safeHook(rvClass, "showAsGrid", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val rv = param.thisObject as? ViewGroup ?: return

                    val endTarget = getFieldSafe<Any>(rv, "mCurrentGestureEndTarget")
                    if (endTarget != null) {
                        param.result = endTarget.toString() == "RECENTS"
                        return
                    }

                    val detach = getFieldSafe<Float>(rv, "mDesktopCarouselDetachProgress") ?: 0f
                    val rvFs = getFieldSafe<Float>(rv, "mFullscreenProgress") ?: 0f
                    if (detach > 0.02f || rvFs > 0.5f || rv.scaleX > 1.08f) {
                        param.result = false
                    }
                }
            })

            safeHook(rvClass, "getDestinationPage", Int::class.javaPrimitiveType, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val rv = param.thisObject as? ViewGroup ?: return
                    val isInit = (callMethodSafe(rv, "isPageScrollsInitialized") as? Boolean) ?: false
                    if (!isInit) return
                    val scrolls = getFieldSafe<IntArray>(rv, "mPageScrolls") ?: return
                    val targetScroll = param.args[0] as? Int ?: return
                    val disallowClearAll = getFieldSafe<Boolean>(rv, "mDisallowScrollToClearAll") ?: false

                    var bestIdx = -1
                    var bestDist = Int.MAX_VALUE
                    val count = minOf(rv.childCount, scrolls.size)
                    for (i in 0 until count) {
                        val child = rv.getChildAt(i) ?: continue
                        val simple = child.javaClass.simpleName
                        if (simple == "AddDesktopButton") continue
                        if (disallowClearAll && simple == "ClearAllButton") continue
                        val dist = abs(scrolls[i] - targetScroll)
                        if (dist < bestDist) {
                            bestDist = dist
                            bestIdx = i
                        }
                    }
                    if (bestIdx >= 0) {
                        param.result = bestIdx
                    }
                }
            })

            // Keep Grid rows cleanly balanced so an odd number of apps ALWAYS puts the lone
            // card on the TOP row (even after dismissing a top-row task!).
            if (tvClass != null) {
                safeHook(rvClass, "updateGridProperties", tvClass, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = ConfigHolder.current
                        if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                        val rv = param.thisObject as? ViewGroup ?: return
                        rebalanceGridTopRowIfNeeded(rv)
                    }
                })
            }
        }

        if (tvClass != null) {
            safeHook(tvClass, "isGridTask", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val rv = callMethodSafe(param.thisObject, "getRecentsView") ?: return
                    if ((callMethodSafe(rv, "showAsGrid") as? Boolean) != true) return
                    val isLarge = (callMethodSafe(param.thisObject, "isLargeTile") as? Boolean) ?: false
                    param.result = !isLarge
                }
            })

            safeHook(tvClass, "updatePivots", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val tv = param.thisObject as? View ?: return
                    if (getFieldSafe<Any>(tv, "modalPivot") != null) return
                    val isRtl = tv.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    tv.pivotX = if (isRtl) 0f else (tv.right - tv.left).toFloat()
                    tv.pivotY = 0f
                    param.result = null
                }
            })

            safeHook(
                tvClass,
                "updateTaskSize",
                Rect::class.java,
                Rect::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = ConfigHolder.current
                        if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                        val tv = param.thisObject as? View ?: return
                        val taskSize = param.args[0] as? Rect ?: return
                        val gridTaskSize = param.args[1] as? Rect ?: return
                        if (gridTaskSize.width() <= 0 || gridTaskSize.height() <= 0) return

                        val container = callMethodSafe(tv, "getContainer") ?: return
                        val dp = callMethodSafe(container, "getDeviceProfile") ?: return
                        val props = getFieldSafe<Any>(dp, "mDeviceProperties")
                        val isLargeScreen = props?.let { getFieldSafe<Boolean>(it, "isLargeScreen") } ?: false
                        if (isLargeScreen) return

                        val isLargeTile = (callMethodSafe(tv, "isLargeTile") as? Boolean) ?: false
                        val w = if (isLargeTile) taskSize.width() else gridTaskSize.width()
                        val h = if (isLargeTile) taskSize.height() else gridTaskSize.height()
                        val nonGridScale = if (w > 0) taskSize.width().toFloat() / w.toFloat() else 1f
                        val boxTransY = (h - taskSize.height()) / 2f

                        callMethodSafe(tv, "setNonGridScale", nonGridScale)
                        callMethodSafe(tv, "setBoxTranslationY", boxTransY)
                        val lp = tv.layoutParams
                        if (lp != null) {
                            lp.width = w
                            lp.height = h
                            tv.layoutParams = lp
                        }
                        callMethodSafe(tv, "updateThumbnailSize")
                        clampAppChipsOnTaskView(tv, w)
                        param.result = null
                    }
                }
            )
        }

        if (bciClass != null) {
            safeHookAll(bciClass, "calculateGridSize", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val dp = param.args.firstOrNull() ?: return
                    val density = activeRecentsViewRef?.get()?.resources?.displayMetrics?.density
                        ?: android.content.res.Resources.getSystem().displayMetrics.density
                    tuneOverviewProfileForPhoneGrid(dp, density)
                }
            })

            safeHookAll(bciClass, "calculateGridTaskSize", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val ctx = param.args.getOrNull(0) as? Context
                    val dp = param.args.getOrNull(1) ?: return
                    val density = ctx?.resources?.displayMetrics?.density
                        ?: android.content.res.Resources.getSystem().displayMetrics.density
                    tuneOverviewProfileForPhoneGrid(dp, density)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val outRect = param.args.getOrNull(2) as? Rect ?: return
                    if (outRect.isEmpty) return

                    val gridScale = cfg.cardScale.coerceIn(0.84f, 1.04f)
                    if (abs(gridScale - 1f) > 0.005f) {
                        val newW = (outRect.width() * gridScale).roundToInt().coerceAtLeast(80)
                        val newH = (outRect.height() * gridScale).roundToInt().coerceAtLeast(120)
                        val dx = (outRect.width() - newW) / 2
                        outRect.set(
                            outRect.left + dx,
                            outRect.top,
                            outRect.left + dx + newW,
                            outRect.top + newH
                        )
                    }
                }
            })
        }

        if (chipClass != null) {
            safeHookAll(chipClass, "setIconOrientation", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val chip = param.thisObject as? View ?: return
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) {
                        restoreChipMetrics(chip)
                        return
                    }
                    val cardWidth = findParentTaskViewWidth(chip)
                    if (cardWidth > 0) {
                        clampSingleChip(chip, cardWidth)
                    }
                }
            })

            safeHook(chipClass, "setMaxWidth", Int::class.javaPrimitiveType, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val chip = param.thisObject as? View ?: return
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.layoutType != TaskLayoutType.GRID) return
                    val cardWidth = findParentTaskViewWidth(chip)
                    if (cardWidth > 0) {
                        val density = chip.resources.displayMetrics.density
                        val maxAllowed = max((56f * density).roundToInt(), cardWidth - (6f * density).roundToInt())
                        saveChipDefaultsIfNeeded(chip)
                        val minW = getFieldSafe<Int>(chip, "minWidthAllowed") ?: maxAllowed
                        if (minW > maxAllowed) {
                            XposedHelpers.setIntField(chip, "minWidthAllowed", maxAllowed)
                        }
                        val collapsedW = getFieldSafe<Int>(chip, "collapsedMenuDefaultWidth") ?: maxAllowed
                        if (collapsedW > maxAllowed) {
                            XposedHelpers.setIntField(chip, "collapsedMenuDefaultWidth", maxAllowed)
                        }
                        val incoming = param.args[0] as? Int ?: maxAllowed
                        param.args[0] = min(incoming, maxAllowed)
                    }
                }
            })
        }

        hookedCount.incrementAndGet()
    }

    private fun rebalanceGridTopRowIfNeeded(rv: ViewGroup) {
        try {
            val anyDismissed = getFieldSafe<Boolean>(rv, "mAnyTaskHasBeenDismissed") ?: false
            if (!anyDismissed) return
            val topRowSet = getFieldSafe<Any>(rv, "mTopRowIdSet") ?: return
            var topCount = 0
            var bottomCount = 0
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i) ?: continue
                if (!isTaskView(child)) continue
                val isLarge = (callMethodSafe(child, "isLargeTile") as? Boolean) ?: false
                if (isLarge) continue
                val taskViewId = (callMethodSafe(child, "getTaskViewId") as? Int) ?: continue
                val inTop = (callMethodSafe(topRowSet, "contains", taskViewId) as? Boolean) ?: false
                if (inTop) topCount++ else bottomCount++
            }
            if (bottomCount > topCount || (topCount - bottomCount) > 1) {
                getFieldSafe<Any>(topRowSet, "mArray")?.let { arr ->
                    XposedHelpers.setIntField(arr, "mSize", 0)
                }
                XposedHelpers.setBooleanField(rv, "mAnyTaskHasBeenDismissed", false)
            }
        } catch (_: Throwable) {
        }
    }

    private fun tuneOverviewProfileForPhoneGrid(dp: Any, density: Float) {
        try {
            val ov = getFieldSafe<Any>(dp, "overviewProfile") ?: return
            val props = getFieldSafe<Any>(dp, "mDeviceProperties") ?: return
            val isLargeScreen = getFieldSafe<Boolean>(props, "isLargeScreen") ?: false
            if (isLargeScreen) return

            val cfg = ConfigHolder.current
            if (cfg.enabled && cfg.layoutType == TaskLayoutType.GRID) {
                if (!savedOverviewProfileValues.containsKey(ov)) {
                    savedOverviewProfileValues[ov] = SavedOverviewProfile(
                        rowSpacing = getFieldSafe<Int>(ov, "rowSpacing") ?: 0,
                        gridSideMargin = getFieldSafe<Int>(ov, "gridSideMargin") ?: 0,
                        taskIconDrawableSizeGridPx = getFieldSafe<Int>(ov, "taskIconDrawableSizeGridPx") ?: 0,
                        pageSpacing = getFieldSafe<Int>(ov, "pageSpacing") ?: 0
                    )
                }

                val rowSpacingPx = (54f * density).roundToInt()
                val sideMarginPx = (16f * density).roundToInt()
                val gridIconPx = (24f * density).roundToInt()
                val gridPageSpacingPx = (14f * density).roundToInt()

                XposedHelpers.setIntField(ov, "rowSpacing", rowSpacingPx)
                XposedHelpers.setIntField(ov, "gridSideMargin", sideMarginPx)
                XposedHelpers.setIntField(ov, "taskIconDrawableSizeGridPx", gridIconPx)
                XposedHelpers.setIntField(ov, "pageSpacing", gridPageSpacingPx)
            } else {
                savedOverviewProfileValues.remove(ov)?.let { orig ->
                    XposedHelpers.setIntField(ov, "rowSpacing", orig.rowSpacing)
                    XposedHelpers.setIntField(ov, "gridSideMargin", orig.gridSideMargin)
                    XposedHelpers.setIntField(ov, "taskIconDrawableSizeGridPx", orig.taskIconDrawableSizeGridPx)
                    XposedHelpers.setIntField(ov, "pageSpacing", orig.pageSpacing)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun clampAllGridAppChips(rv: ViewGroup) {
        val gridRect = getFieldSafe<Rect>(rv, "mLastComputedGridTaskSize")
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (!isTaskView(child)) continue
            val w = child.layoutParams?.width?.takeIf { it > 0 }
                ?: gridRect?.width()?.takeIf { it > 0 }
                ?: child.width
            if (w > 0) clampAppChipsOnTaskView(child, w)
        }
    }

    private fun clampAppChipsOnTaskView(tv: View, cardWidth: Int) {
        val vg = tv as? ViewGroup ?: return
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) ?: continue
            if (c.javaClass.name == "com.android.quickstep.views.IconAppChipView") {
                clampSingleChip(c, cardWidth)
            }
        }
    }

    private fun restoreAppChipsOnTaskView(tv: View) {
        val vg = tv as? ViewGroup ?: return
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) ?: continue
            if (c.javaClass.name == "com.android.quickstep.views.IconAppChipView") {
                restoreChipMetrics(c)
            }
        }
    }

    private fun saveChipDefaultsIfNeeded(chip: View) {
        if (!savedChipDefaults.containsKey(chip)) {
            savedChipDefaults[chip] = SavedChipMetrics(
                minWidthAllowed = getFieldSafe<Int>(chip, "minWidthAllowed") ?: 0,
                collapsedMenuDefaultWidth = getFieldSafe<Int>(chip, "collapsedMenuDefaultWidth") ?: 0,
                maxWidth = getFieldSafe<Int>(chip, "maxWidth") ?: 0
            )
        }
    }

    private fun clampSingleChip(chip: View, cardWidth: Int) {
        try {
            saveChipDefaultsIfNeeded(chip)
            val density = chip.resources.displayMetrics.density
            val targetW = max((56f * density).roundToInt(), cardWidth - (8f * density).roundToInt())
            val orig = savedChipDefaults[chip]
            val clampedMin = min(orig?.minWidthAllowed ?: targetW, targetW)
            val clampedCollapsed = min(orig?.collapsedMenuDefaultWidth ?: targetW, targetW)

            XposedHelpers.setIntField(chip, "minWidthAllowed", clampedMin)
            XposedHelpers.setIntField(chip, "collapsedMenuDefaultWidth", clampedCollapsed)
            XposedHelpers.setIntField(chip, "maxWidth", targetW)

            getFieldSafe<TextView>(chip, "appTitle")?.let { title ->
                title.maxLines = 1
                title.ellipsize = TextUtils.TruncateAt.END
            }
            callMethodSafe(chip, "updateChipSize")
        } catch (_: Throwable) {
        }
    }

    private fun restoreChipMetrics(chip: View) {
        val orig = savedChipDefaults.remove(chip) ?: return
        try {
            XposedHelpers.setIntField(chip, "minWidthAllowed", orig.minWidthAllowed)
            XposedHelpers.setIntField(chip, "collapsedMenuDefaultWidth", orig.collapsedMenuDefaultWidth)
            XposedHelpers.setIntField(chip, "maxWidth", orig.maxWidth)
            callMethodSafe(chip, "updateChipSize")
        } catch (_: Throwable) {
        }
    }

    private fun findParentTaskViewWidth(view: View): Int {
        var p = view.parent
        while (p is View) {
            if (isTaskView(p)) {
                return p.layoutParams?.width?.takeIf { it > 0 } ?: p.width
            }
            p = p.parent
        }
        val rv = activeRecentsViewRef?.get()
        return rv?.let { getFieldSafe<Rect>(it, "mLastComputedGridTaskSize")?.width() } ?: 0
    }

    // -------------------------------------------------------------------------
    // 5. Custom Card Corner Radius (FullscreenDrawParams)
    // -------------------------------------------------------------------------

    private fun hookCornerRadius(cl: ClassLoader) {
        val fdpClass = findClass("com.android.quickstep.FullscreenDrawParams", cl) ?: return

        safeHookAll(fdpClass, "updateCornerRadius", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled || cfg.cornerRadiusDp < 0) return
                val ctx = param.args.firstOrNull() as? Context ?: return
                val customPx = cfg.cornerRadiusDp * ctx.resources.displayMetrics.density
                XposedHelpers.setFloatField(param.thisObject, "taskCornerRadius", customPx)
            }
        })

        safeHook(
            fdpClass,
            "setProgress",
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || cfg.cornerRadiusDp < 0) return
                    val rv = activeRecentsViewRef?.get() ?: return
                    val customPx = cfg.cornerRadiusDp * rv.resources.displayMetrics.density
                    XposedHelpers.setFloatField(param.thisObject, "taskCornerRadius", customPx)
                }
            }
        )

        hookedCount.incrementAndGet()
    }

    // -------------------------------------------------------------------------
    // 6. State Tracking (Overview vs QuickSwitch) & Center Running App
    // -------------------------------------------------------------------------

    private fun hookCenterRunningApp(cl: ClassLoader) {
        val lrvClass = findClass("com.android.quickstep.views.LauncherRecentsView", cl)
        val launcherStateClass = findClass("com.android.launcher3.LauncherState", cl)
        if (lrvClass != null && launcherStateClass != null) {
            safeHook(lrvClass, "onStateTransitionStart", launcherStateClass, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val rv = param.thisObject as? ViewGroup ?: return
                    val state = param.args.firstOrNull() ?: return
                    val isOverview = isExactOverviewState(state)
                    val cfg = ConfigHolder.current
                    if (cfg.enabled && cfg.layoutType == TaskLayoutType.GRID) {
                        callMethodSafe(rv, "setOverviewGridEnabled", isOverview)
                    }
                    if (!isOverview) {
                        inOverviewState[rv] = false
                        cancelPendingSideTap(rv)
                        enterAnimators.remove(rv)?.cancel()
                        enterBlends[rv] = 0f
                        // CRITICAL: Do NOT clear card transforms while launching an app from Recents!
                        // composeRecentsLaunchAnimator calls dispatchOnStart() -> onStateTransitionStart(NORMAL)
                        // BEFORE the launch zoom plays; clearing here would snap cards back to stock Pixel List
                        // and let the left card (higher ViewGroup index) jump in front of the centered card!
                        if (launchingRecents[rv] != true) {
                            clearAllCardTransforms(rv)
                        }
                    } else if (cfg.enabled) {
                        // Entering Overview from Home screen (Hint -> Overview) has no live-tile app:
                        // enable blend = 1f IMMEDIATELY so cards slide in directly into Stack/Tilt/Carousel
                        // synchronized with mAdjacentPageHorizontalOffset (1 -> 0) with zero extra delay!
                        val gestureActive = (callMethodSafe(rv, "isGestureActive") as? Boolean) ?: false
                        val liveTile = getFieldSafe<Boolean>(rv, "mEnableDrawingLiveTile") ?: false
                        val runningHidden = getFieldSafe<Boolean>(rv, "mRunningTaskTileHidden") ?: false
                        if (!gestureActive && !liveTile && !runningHidden) {
                            inOverviewState[rv] = true
                            enterAnimators.remove(rv)?.cancel()
                            enterBlends[rv] = 1f
                        }
                    }
                }
            })

            safeHook(lrvClass, "onStateTransitionComplete", launcherStateClass, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val rv = param.thisObject as? ViewGroup ?: return
                    val state = param.args.firstOrNull() ?: return
                    val isOverview = isExactOverviewState(state)
                    val cfg = ConfigHolder.current
                    if (cfg.enabled && cfg.layoutType == TaskLayoutType.GRID) {
                        callMethodSafe(rv, "setOverviewGridEnabled", isOverview)
                    }
                    if (!isOverview) {
                        inOverviewState[rv] = false
                        cancelPendingSideTap(rv)
                        pendingInitialFocus.remove(rv)
                        enterBlends[rv] = 0f
                        if (launchingRecents[rv] != true) {
                            clearAllCardTransforms(rv)
                        }
                        return
                    }
                    inOverviewState[rv] = true
                    if (!cfg.enabled) return
                    val gestureActive = (callMethodSafe(rv, "isGestureActive") as? Boolean) ?: false
                    val liveTile = getFieldSafe<Boolean>(rv, "mEnableDrawingLiveTile") ?: false
                    if (!gestureActive && !liveTile && (enterBlends[rv] ?: 0f) < 1f) {
                        startEnterBlendAnimator(rv)
                    }
                    if (pendingInitialFocus[rv] == false) return
                    pendingInitialFocus[rv] = false
                    rv.post { applyInitialTaskFocus(rv, cfg) }
                }
            })
        }

        hookedCount.incrementAndGet()
    }

    private fun isExactOverviewState(state: Any): Boolean {
        val clsName = state.javaClass.simpleName
        if (clsName == "OverviewState") return true
        // Fallback: OverviewState's toString is "Overview" (QuickSwitchState is "QuickSwitch", BackgroundAppState is "Background")
        val s = state.toString()
        return s.equals("Overview", ignoreCase = true)
    }

    private fun applyInitialTaskFocus(rv: ViewGroup, cfg: TaskChangerConfig) {
        try {
            val taskCount = (callMethodSafe(rv, "getTaskViewCount") as? Int) ?: 0
            if (taskCount < 1) return

            val runningIdx = (callMethodSafe(rv, "getRunningTaskIndex") as? Int) ?: -1
            val currentPage = (callMethodSafe(rv, "getCurrentPage") as? Int) ?: 0

            if (cfg.centerRunningApp) {
                if (runningIdx in 0 until rv.childCount && currentPage != runningIdx) {
                    callMethodSafe(rv, "snapToPage", runningIdx)
                }
            } else {
                val targetBase = if (runningIdx >= 0) runningIdx else 0
                val prevIdx = findNextTaskViewIndex(rv, targetBase)
                if (prevIdx >= 0 && currentPage == targetBase) {
                    callMethodSafe(rv, "snapToPage", prevIdx)
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: applyInitialTaskFocus error: ${t.message}")
        }
    }

    private fun findNextTaskViewIndex(rv: ViewGroup, startIdx: Int): Int {
        for (i in (startIdx + 1) until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (isTaskView(child)) return i
        }
        return -1
    }

    // -------------------------------------------------------------------------
    // 7. Quick Clear All Button + Hide Overview Actions
    // -------------------------------------------------------------------------

    private fun hookOverviewActions(cl: ClassLoader) {
        val oavClass = findClass("com.android.quickstep.views.OverviewActionsView", cl) ?: return

        val reApplyHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? ViewGroup ?: return
                applyOverviewActionsConfig(view)
            }
        }

        safeHookAll(oavClass, "onFinishInflate", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? ViewGroup ?: return
                activeActionsViewRef = WeakReference(view)
                applyOverviewActionsConfig(view)
            }
        })

        safeHookAll(oavClass, "updateActionButtonsVisibility", reApplyHook)
        safeHookAll(oavClass, "updateHiddenFlags", reApplyHook)
        safeHookAll(oavClass, "updateDisabledFlags", reApplyHook)
        safeHookAll(oavClass, "updateSplitButtonHiddenFlags", reApplyHook)
        safeHookAll(oavClass, "updateForGroupedTask", reApplyHook)
        safeHookAll(oavClass, "updateFor3pLauncher", reApplyHook)
        safeHookAll(oavClass, "setCallbacks", reApplyHook)

        // Pixel Launcher's NexusOverviewActionsView asynchronously unhides the Select button
        // via NexusOverviewActionsView.c() when AiAi content suggestions finish analyzing a card.
        // Intercept it BEFORE it sets visibility or requests layout so zero glitch frames occur!
        val nexusOavClass = findClass(
            "com.google.android.apps.nexuslauncher.overview.NexusOverviewActionsView",
            cl
        )
        if (nexusOavClass != null) {
            safeHook(nexusOavClass, "c", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = ConfigHolder.current
                    if (!cfg.enabled || !cfg.hideOverviewActions) return
                    val view = param.thisObject as? ViewGroup ?: return
                    getFieldSafe<View>(view, "g")?.let { selectBtn ->
                        if (selectBtn.visibility != View.GONE) {
                            selectBtn.visibility = View.GONE
                        }
                    }
                    param.result = null
                }
            })
            safeHookAll(nexusOavClass, "updateDisabledFlags", reApplyHook)
        }

        hookedCount.incrementAndGet()
    }

    private fun ensureActionButtonsPreDrawGuard(actionsView: ViewGroup, container: LinearLayout) {
        if (guardedActionContainers[container] == true) return
        guardedActionContainers[container] = true
        container.viewTreeObserver.addOnPreDrawListener {
            val cfg = ConfigHolder.current
            if (cfg.enabled && cfg.hideOverviewActions) {
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i) ?: continue
                    if (child.tag == TAG_CLEAR_ALL_BTN) continue
                    // Only hide genuinely VISIBLE stock buttons — NEVER fight View.INVISIBLE
                    // and NEVER return false (returning false drops frames of the entire launcher window!).
                    if (child.visibility == View.VISIBLE) {
                        if (child.getTag(TAG_ORIG_VISIBILITY) == null) {
                            child.setTag(TAG_ORIG_VISIBILITY, child.visibility)
                        }
                        child.animate().cancel()
                        child.visibility = View.GONE
                    }
                }
                val saveAppPair = getFieldSafe<View>(actionsView, "mSaveAppPairButton")
                if (saveAppPair != null && saveAppPair.visibility == View.VISIBLE) {
                    saveAppPair.visibility = View.GONE
                }
            }
            true
        }
    }

    private fun applyOverviewActionsConfig(actionsView: ViewGroup) {
        try {
            val cfg = ConfigHolder.current
            val container = getFieldSafe<LinearLayout>(actionsView, "mActionButtons") ?: return
            val saveAppPair = getFieldSafe<View>(actionsView, "mSaveAppPairButton")

            ensureActionButtonsPreDrawGuard(actionsView, container)

            val hideStock = cfg.enabled && cfg.hideOverviewActions
            val showQuickClear = cfg.enabled && cfg.quickClearAll

            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i) ?: continue
                if (child.tag == TAG_CLEAR_ALL_BTN) continue
                if (hideStock) {
                    if (child.getTag(TAG_ORIG_VISIBILITY) == null) {
                        child.setTag(TAG_ORIG_VISIBILITY, child.visibility)
                    }
                    child.animate().cancel()
                    child.visibility = View.GONE
                } else {
                    val orig = child.getTag(TAG_ORIG_VISIBILITY) as? Int
                    if (orig != null) {
                        child.visibility = orig
                        child.setTag(TAG_ORIG_VISIBILITY, null)
                    }
                }
            }

            if (saveAppPair != null && hideStock) {
                saveAppPair.visibility = View.GONE
            }

            val existingBtn = container.findViewWithTag<View>(TAG_CLEAR_ALL_BTN)
            if (showQuickClear) {
                val btn = (existingBtn as? Button) ?: createQuickClearAllButton(actionsView).also {
                    container.addView(it)
                }
                btn.visibility = View.VISIBLE
                styleQuickClearAllButton(btn, actionsView.context)
            } else {
                existingBtn?.visibility = View.GONE
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: applyOverviewActionsConfig error: ${t.message}")
        }
    }

    private fun createQuickClearAllButton(actionsView: ViewGroup): Button {
        val ctx = actionsView.context
        val density = ctx.resources.displayMetrics.density

        return Button(ctx).apply {
            tag = TAG_CLEAR_ALL_BTN
            text = "Close all"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = (40f * density).roundToInt()
            minimumHeight = (40f * density).roundToInt()
            minWidth = 0
            minimumWidth = 0
            setPadding(
                (20f * density).roundToInt(),
                (8f * density).roundToInt(),
                (20f * density).roundToInt(),
                (8f * density).roundToInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (40f * density).roundToInt()
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                val margin = (6f * density).roundToInt()
                marginStart = margin
                marginEnd = margin
            }
            elevation = 0f
            stateListAnimator = null
            setOnClickListener { clicked ->
                clicked.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val rv = actionsToRecents[actionsView]?.get() ?: activeRecentsViewRef?.get()
                if (rv != null) {
                    triggerDismissAllTasks(rv, clicked)
                }
            }
        }
    }

    private fun triggerDismissAllTasks(rv: ViewGroup, clicked: View) {
        cancelPendingSideTap(rv)
        enterAnimators.remove(rv)?.cancel()

        // 1. Primary path (Android 16/17 Pixel Launcher): public RecentsDismissUtils.dismissAllTasks()
        val dismissUtils = getFieldSafe<Any>(rv, "mDismissUtils")
        if (dismissUtils != null) {
            try {
                XposedHelpers.callMethod(dismissUtils, "dismissAllTasks")
                return
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: mDismissUtils.dismissAllTasks failed: ${t.message}")
            }
        }

        // 2. Fallback: private RecentsView.dismissAllTasks(View) declared on superclass
        try {
            var cls: Class<*>? = rv.javaClass
            while (cls != null) {
                val method = runCatching {
                    cls.getDeclaredMethod("dismissAllTasks", View::class.java)
                }.getOrNull()
                if (method != null) {
                    method.isAccessible = true
                    method.invoke(rv, clicked)
                    return
                }
                cls = cls.superclass
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: dismissAllTasks(View) reflection failed: ${t.message}")
        }

        // 3. Final fallback: click the native ClearAllButton directly
        try {
            val clearAll = getFieldSafe<View>(rv, "mClearAllButton")
            if (clearAll != null) {
                clearAll.performClick()
                return
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: mClearAllButton.performClick failed: ${t.message}")
        }
        XposedBridge.log("$TAG: Could not trigger dismissAllTasks on ${rv.javaClass.name}")
    }

    private fun styleQuickClearAllButton(btn: Button, ctx: Context) {
        val isNight = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val bgColor = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ctx.getColor(
                    if (isNight) android.R.color.system_neutral1_800
                    else android.R.color.system_neutral1_50
                )
            } else {
                if (isNight) 0xE6282A2E.toInt() else 0xF2F3F4F8.toInt()
            }
        }.getOrElse {
            if (isNight) 0xE6282A2E.toInt() else 0xF2F3F4F8.toInt()
        }

        val textColor = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ctx.getColor(
                    if (isNight) android.R.color.system_accent1_100
                    else android.R.color.system_accent1_700
                )
            } else {
                if (isNight) Color.WHITE else 0xFF1F1F1F.toInt()
            }
        }.getOrElse {
            if (isNight) Color.WHITE else 0xFF1F1F1F.toInt()
        }

        val rippleColor = if (isNight) 0x33FFFFFF else 0x22000000
        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(bgColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(Color.WHITE)
        }
        btn.background = RippleDrawable(ColorStateList.valueOf(rippleColor), pill, mask)
        btn.setTextColor(textColor)
    }

    // -------------------------------------------------------------------------
    // 8. Circular / Looping Scroll
    // -------------------------------------------------------------------------

    private fun hookCircularScroll(cl: ClassLoader) {
        val rvClass = findClass("com.android.quickstep.views.RecentsView", cl) ?: return

        safeHook(rvClass, "onTouchEvent", MotionEvent::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled || !cfg.circularScroll) return
                val rv = param.thisObject as? ViewGroup ?: return
                if (!isCircularScrollAllowed(rv)) {
                    touchStates[rv]?.active = false
                    return
                }
                val ev = param.args[0] as? MotionEvent ?: return

                val state = touchStates.getOrPut(rv) { CircularTouchState() }
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    state.downX = ev.x
                    state.downY = ev.y
                    state.startPage = (callMethodSafe(rv, "getCurrentPage") as? Int) ?: 0
                    state.startScrollX = rv.scrollX
                    state.active = true
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val cfg = ConfigHolder.current
                if (!cfg.enabled || !cfg.circularScroll) return
                val rv = param.thisObject as? ViewGroup ?: return
                val state = touchStates[rv] ?: return
                if (!isCircularScrollAllowed(rv)) {
                    state.active = false
                    return
                }
                val ev = param.args[0] as? MotionEvent ?: return

                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    state.active = false
                    return
                }
                if (ev.actionMasked != MotionEvent.ACTION_UP || !state.active) return
                state.active = false

                val dx = ev.x - state.downX
                val dy = ev.y - state.downY
                val touchSlop = ViewConfiguration.get(rv.context).scaledTouchSlop
                val wrapThreshold = max(touchSlop * 2f, rv.width * 0.11f)

                if (abs(dx) < wrapThreshold || abs(dx) < abs(dy) * 1.25f) return

                val taskIndices = collectTaskViewIndices(rv)
                if (taskIndices.size < 2) return

                val firstIdx = taskIndices.first()
                val lastIdx = taskIndices.last()

                val scrollFirst = (callMethodSafe(rv, "getScrollForPage", firstIdx) as? Int) ?: return
                val scrollLast = (callMethodSafe(rv, "getScrollForPage", lastIdx) as? Int) ?: return
                if (scrollFirst == scrollLast) return

                val dirToFirst = sign((scrollFirst - scrollLast).toFloat())
                val dragTowardFirst = (-dx) * dirToFirst
                val dragTowardLast = -dragTowardFirst

                val atFirst = state.startPage == firstIdx ||
                    ((rv.scrollX - scrollFirst) * dirToFirst >= -touchSlop)
                val atLast = state.startPage == lastIdx ||
                    ((rv.scrollX - scrollLast) * (-dirToFirst) >= -touchSlop)

                if (atFirst && dragTowardFirst > wrapThreshold) {
                    rv.post {
                        callMethodSafe(rv, "abortScrollerAnimation", false)
                        rv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        callMethodSafe(rv, "snapToPage", lastIdx)
                    }
                } else if (atLast && dragTowardLast > wrapThreshold) {
                    rv.post {
                        callMethodSafe(rv, "abortScrollerAnimation", false)
                        rv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        callMethodSafe(rv, "snapToPage", firstIdx)
                    }
                }
            }
        })

        hookedCount.incrementAndGet()
    }

    private fun isCircularScrollAllowed(rv: ViewGroup): Boolean {
        if (inOverviewState[rv] != true) return false
        if (launchingRecents[rv] == true) return false
        if ((callMethodSafe(rv, "showAsGrid") as? Boolean) == true) return false
        if ((callMethodSafe(rv, "isGestureActive") as? Boolean) == true) return false
        if ((callMethodSafe(rv, "isSplitSelectionActive") as? Boolean) == true) return false
        val rvFs = getFieldSafe<Float>(rv, "mFullscreenProgress") ?: 0f
        if (rv.scaleX > 1.03f || rvFs > 0.02f) return false
        return true
    }

    private fun collectTaskViewIndices(rv: ViewGroup): List<Int> {
        val result = ArrayList<Int>(rv.childCount)
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i) ?: continue
            if (isTaskView(child)) result.add(i)
        }
        return result
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun getDeviceProfileFromRecents(rv: ViewGroup): Any? {
        val container = getFieldSafe<Any>(rv, "mContainer") ?: return null
        return callMethodSafe(container, "getDeviceProfile")
    }

    private fun isTaskView(view: View?): Boolean {
        if (view == null) return false
        var c: Class<*>? = view.javaClass
        while (c != null) {
            if (c.name == "com.android.quickstep.views.TaskView") return true
            c = c.superclass
        }
        return false
    }

    private fun findClass(name: String, cl: ClassLoader): Class<*>? {
        val cls = XposedHelpers.findClassIfExists(name, cl)
        if (cls == null) {
            XposedBridge.log("$TAG: Class not found: $name")
        }
        return cls
    }

    private fun safeHook(cls: Class<*>, methodName: String, vararg paramsAndCallback: Any?) {
        try {
            XposedHelpers.findAndHookMethod(cls, methodName, *paramsAndCallback)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Could not hook ${cls.simpleName}.$methodName: ${t.message}")
        }
    }

    private fun safeHookAll(cls: Class<*>, methodName: String, callback: XC_MethodHook) {
        try {
            val hooks = XposedBridge.hookAllMethods(cls, methodName, callback)
            if (hooks.isEmpty()) {
                XposedBridge.log("$TAG: No overloads found for ${cls.simpleName}.$methodName")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Could not hookAll ${cls.simpleName}.$methodName: ${t.message}")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getFieldSafe(obj: Any, fieldName: String): T? =
        try {
            XposedHelpers.getObjectField(obj, fieldName) as? T
        } catch (_: Throwable) {
            null
        }

    private fun callMethodSafe(obj: Any, methodName: String, vararg args: Any?): Any? =
        try {
            XposedHelpers.callMethod(obj, methodName, *args)
        } catch (_: Throwable) {
            null
        }
}
