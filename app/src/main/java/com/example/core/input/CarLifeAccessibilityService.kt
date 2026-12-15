package com.example.core.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Multi-touch pointer coordinate scaled to the target display.
 */
data class ScaledTouchPointer(
    val pointerId: Int,
    val x: Float,
    val y: Float
)

/**
 * Result of mapping a Head Unit `(rawX, rawY)` touch coordinate to the physical phone screen,
 * including whether the touch landed inside the active projected area (vs pillarbox/letterbox margins).
 */
data class MappedPhysicalTouch(
    val x: Float,
    val y: Float,
    val isInsideActiveArea: Boolean,
    val isLandscape: Boolean,
    val screenWidth: Int,
    val screenHeight: Int
)

/**
 * AccessibilityService для передачи касаний (тапы, свайпы, перетаскивание карты) с тачскрина ГУ
 * (Baidu CarLife канал `0x0006`) в любые приложения смартфона в режиме зеркалирования экрана
 * (`MediaProjection`) и на `VirtualDisplay`, а также выполнения глобальных действий Back / Home.
 */
class CarLifeAccessibilityService : AccessibilityService() {

    private var touchStartX: Float = 0f
    private var touchStartY: Float = 0f
    private var touchDownUptimeMs: Long = 0L
    private var isTrackingGesture: Boolean = false
    private val movementPoints = ArrayList<Pair<Float, Float>>(64)
    private var lastDispatchedTapElapsedMs: Long = 0L
    private var lastDispatchedTapX: Float = Float.NaN
    private var lastDispatchedTapY: Float = Float.NaN

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoConfirmInProgress = AtomicBoolean(false)

    @Volatile
    var currentForegroundPackage: String? = null
        internal set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isServiceEnabled.value = true
        resetGestureState()
        Log.i(TAG, "CarLifeAccessibilityService connected (canPerformGestures=true, autoConfirmReady=true)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkgName = event.packageName?.toString().orEmpty()
        val clsName = event.className?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            val isConsentOpen = isMediaProjectionConsentEvent(pkgName, clsName) ||
                (!pkgName.equals(applicationContext?.packageName, ignoreCase = true) &&
                    hasActiveMediaProjectionConsentWindowInTree())
            _isMediaProjectionDialogOpen.value = isConsentOpen
            if (!isConsentOpen && pkgName.isNotBlank() && !isTransientSystemWindowPackage(pkgName)) {
                currentForegroundPackage = pkgName
                _currentForegroundPackageFlow.value = pkgName
                _isYouTubeForegroundActive.value = isYouTubePackage(pkgName)
            }
        }
        if (!isAutoConfirmMediaProjectionArmed()) return
        if (!isMediaProjectionDialogPackage(pkgName, clsName)) return

        if (!autoConfirmInProgress.compareAndSet(false, true)) return
        val tapDelayMs = resolveAutoConfirmDelayMs()
        mainHandler.postDelayed({
            try {
                runCatching { attemptAutoConfirmMediaProjectionWindow() }
                    .onFailure { e ->
                        Log.w(TAG, "Auto-confirm MediaProjection window error: ${e.message}")
                    }
            } finally {
                autoConfirmInProgress.set(false)
            }
        }, tapDelayMs)
    }

    private fun attemptAutoConfirmMediaProjectionWindow() {
        if (!isAutoConfirmMediaProjectionArmed()) return
        val roots = buildList {
            runCatching { rootInActiveWindow }.getOrNull()?.let { add(it) }
            runCatching { windows }.getOrNull()?.forEach { w ->
                runCatching { w.root }.getOrNull()?.let { r ->
                    if (none { it === r }) add(r)
                }
            }
        }
        if (roots.isEmpty()) return

        for (root in roots) {
            val rootPkg = root.packageName?.toString().orEmpty()
            if (!isMediaProjectionDialogPackage(rootPkg, "")) continue

            // Step 1: If Android 14–16 shows a "Single app / Entire screen" spinner dropdown, select "Entire screen" first.
            val singleAppNode = findFirstMatchingNode(root) { node ->
                isSingleAppSelectorLabel(node.text?.toString()) ||
                    isSingleAppSelectorLabel(node.contentDescription?.toString())
            }
            if (singleAppNode != null) {
                val entireScreenOption = findFirstMatchingNode(root) { node ->
                    isEntireScreenOptionLabel(node.text?.toString()) ||
                        isEntireScreenOptionLabel(node.contentDescription?.toString())
                }
                if (entireScreenOption != null) {
                    clickNodeOrParent(entireScreenOption)
                    return
                } else {
                    clickNodeOrParent(singleAppNode)
                    return
                }
            }

            // Step 2: If a dropdown popup is open showing "Весь экран" / "Entire screen", pick it before clicking Start.
            val entireScreenItem = findFirstMatchingNode(root) { node ->
                val clickableOrCheckable = node.isClickable || node.isCheckable || node.parent?.isClickable == true
                @Suppress("DEPRECATION")
                val alreadyChecked = node.isChecked
                clickableOrCheckable && !node.isSelected && !alreadyChecked &&
                    (isEntireScreenOptionLabel(node.text?.toString()) ||
                        isEntireScreenOptionLabel(node.contentDescription?.toString()))
            }
            if (entireScreenItem != null &&
                findConfirmButtonNode(root) == null
            ) {
                clickNodeOrParent(entireScreenItem)
                return
            }

            // Step 3: Click the positive confirm button ("Начать" / "Start now" / android:id/button1).
            val confirmBtn = findConfirmButtonNode(root)
            if (confirmBtn != null && confirmBtn.isEnabled) {
                val clicked = clickNodeOrParent(confirmBtn)
                val tapped = if (!clicked) tapNodeBoundsFallback(confirmBtn) else true
                if (clicked || tapped) {
                    disarmAutoConfirmMediaProjection()
                    Log.i(TAG, "Auto-confirmed MediaProjection full-screen consent (actionClick=$clicked, gestureTap=$tapped)")
                    return
                }
            }
        }
    }

    private fun findConfirmButtonNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (viewId in POSITIVE_BUTTON_VIEW_IDS) {
            val byId = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull().orEmpty()
            val candidate = byId.firstOrNull { it.isVisibleToUser && it.isEnabled }
            if (candidate != null) return candidate
        }
        return findFirstMatchingNode(root) { node ->
            node.isVisibleToUser &&
                node.isEnabled &&
                (node.isClickable || node.parent?.isClickable == true) &&
                (isPositiveConfirmButtonLabel(node.text?.toString()) ||
                    isPositiveConfirmButtonLabel(node.contentDescription?.toString()))
        }
    }

    private fun findFirstMatchingNode(
        root: AccessibilityNodeInfo,
        maxTraverseNodes: Int = MAX_TRAVERSE_NODES,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxTraverseNodes) {
            val current = queue.removeFirst()
            visited++
            if (predicate(current)) return current
            val count = current.childCount
            for (i in 0 until count) {
                val child = current.getChild(i) ?: continue
                queue.add(child)
            }
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        var depth = 0
        while (target != null && depth < 4) {
            if (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            target = target.parent
            depth++
        }
        return false
    }

    private fun clickSmallHeaderNodeOrParent(
        node: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        val maxW = (screenWidth.coerceAtLeast(1) * 0.48f).toInt()
        val maxH = (screenHeight.coerceAtLeast(1) * 0.24f).toInt()
        var target: AccessibilityNodeInfo? = node
        var depth = 0
        val bounds = Rect()
        while (target != null && depth < 4) {
            val id = runCatching { target.viewIdResourceName }.getOrNull().orEmpty().lowercase()
            if (id.contains("task_view") ||
                id.contains("snapshot") ||
                id.contains("thumbnail") ||
                id.contains("task_card")
            ) {
                break
            }
            target.getBoundsInScreen(bounds)
            val fitsHeader = bounds.width() in 1..maxW && bounds.height() in 1..maxH
            if (target.isClickable && fitsHeader && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            target = target.parent
            depth++
        }
        return false
    }

    private fun clickMenuItemNodeOrParent(
        node: AccessibilityNodeInfo,
        screenHeight: Int
    ): Boolean {
        val maxH = (screenHeight.coerceAtLeast(1) * 0.25f).toInt()
        var target: AccessibilityNodeInfo? = node
        var depth = 0
        val bounds = Rect()
        while (target != null && depth < 4) {
            target.getBoundsInScreen(bounds)
            val fitsMenu = bounds.height() in 1..maxH
            if (target.isClickable && fitsMenu && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            target = target.parent
            depth++
        }
        return false
    }

    private fun tapNodeBoundsFallback(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return injectTap(
            displayId = Display.DEFAULT_DISPLAY,
            x = rect.exactCenterX(),
            y = rect.exactCenterY(),
            durationMs = DEFAULT_TAP_DURATION_MS
        )
    }

    fun resetGestureState() {
        touchStartX = 0f
        touchStartY = 0f
        touchDownUptimeMs = 0L
        isTrackingGesture = false
        movementPoints.clear()
    }

    @VisibleForTesting
    internal fun resetTapDeduplicationForTesting() {
        lastDispatchedTapElapsedMs = 0L
        lastDispatchedTapX = Float.NaN
        lastDispatchedTapY = Float.NaN
    }

    private fun recordTapDispatch(x: Float, y: Float) {
        lastDispatchedTapElapsedMs = SystemClock.elapsedRealtime()
        lastDispatchedTapX = x
        lastDispatchedTapY = y
    }

    private fun isDuplicateTrailingSyntheticTap(x: Float, y: Float): Boolean =
        isDuplicateTrailingTap(
            lastTapElapsedMs = lastDispatchedTapElapsedMs,
            lastTapX = lastDispatchedTapX,
            lastTapY = lastDispatchedTapY,
            candidateX = x,
            candidateY = y,
            nowElapsedMs = SystemClock.elapsedRealtime()
        )

    override fun onInterrupt() {
        resetGestureState()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        _isServiceEnabled.value = false
        _isYouTubeForegroundActive.value = false
        currentForegroundPackage = null
        mainHandler.removeCallbacksAndMessages(null)
        autoConfirmInProgress.set(false)
        resetGestureState()
        resetTapDeduplicationForTesting()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isServiceEnabled.value = false
        _isYouTubeForegroundActive.value = false
        currentForegroundPackage = null
        mainHandler.removeCallbacksAndMessages(null)
        autoConfirmInProgress.set(false)
        resetGestureState()
        resetTapDeduplicationForTesting()
        super.onDestroy()
    }

    /**
     * Returns current physical screen dimensions (`width x height`) via `WindowManager.currentWindowMetrics.bounds`
     * (automatically updated for current portrait / landscape orientation).
     */
    fun getPhysicalScreenSize(): Pair<Int, Int> = computePhysicalScreenSize(this)

    private fun clampScreenCoordinate(x: Float, y: Float): Pair<Float, Float>? {
        if (!x.isFinite() || !y.isFinite()) return null
        val (w, h) = runCatching { getPhysicalScreenSize() }.getOrDefault(0 to 0)
        val clampedX = if (w > 1) x.coerceIn(0f, (w - 1).toFloat()) else x.coerceAtLeast(0f)
        val clampedY = if (h > 1) y.coerceIn(0f, (h - 1).toFloat()) else y.coerceAtLeast(0f)
        return clampedX to clampedY
    }

    private fun createDiagnosticGestureCallback(kind: String): GestureResultCallback =
        object : GestureResultCallback() {
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "dispatchGesture cancelled ($kind)")
            }
        }

    /**
     * Synthesizes a single tap gesture (configured via [TouchSettingsPreferences], default `50 ms`) at `(x, y)` on [displayId].
     */
    fun injectTap(
        displayId: Int = Display.DEFAULT_DISPLAY,
        x: Float,
        y: Float,
        durationMs: Long = TouchSettingsPreferences.config.value.tapDurationMs
    ): Boolean {
        val (safeX, safeY) = clampScreenCoordinate(x, y) ?: return false
        val path = Path().apply {
            moveTo(safeX, safeY)
        }
        val clampedDuration = durationMs.coerceIn(
            TouchSensitivityConfig.MIN_TAP_DURATION_MS,
            TouchSensitivityConfig.MAX_TAP_DURATION_MS
        )
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val builder = GestureDescription.Builder().addStroke(stroke)
        applyTargetDisplayId(builder, displayId)
        return runCatching {
            dispatchGesture(builder.build(), createDiagnosticGestureCallback("tap"), mainHandler)
        }.onFailure { e ->
            Log.w(TAG, "injectTap failed: ${e.message}")
        }.getOrDefault(false)
    }

    /**
     * Synthesizes a long-press gesture (configured via [TouchSettingsPreferences], default `550 ms`) at `(x, y)` on [displayId].
     */
    fun injectLongPress(
        displayId: Int = Display.DEFAULT_DISPLAY,
        x: Float,
        y: Float,
        durationMs: Long = TouchSettingsPreferences.config.value.longPressDurationMs
    ): Boolean {
        val (safeX, safeY) = clampScreenCoordinate(x, y) ?: return false
        val path = Path().apply {
            moveTo(safeX, safeY)
        }
        val clampedDuration = durationMs.coerceIn(
            TouchSensitivityConfig.MIN_LONG_PRESS_DURATION_MS,
            MAX_SWIPE_DURATION_MS
        )
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val builder = GestureDescription.Builder().addStroke(stroke)
        applyTargetDisplayId(builder, displayId)
        return runCatching {
            dispatchGesture(builder.build(), createDiagnosticGestureCallback("longPress"), mainHandler)
        }.onFailure { e ->
            Log.w(TAG, "injectLongPress failed: ${e.message}")
        }.getOrDefault(false)
    }

    /**
     * Synthesizes a double-tap gesture (two taps separated by an interval) at `(x, y)`.
     */
    fun injectDoubleTap(
        displayId: Int = Display.DEFAULT_DISPLAY,
        x: Float,
        y: Float
    ): Boolean {
        val (safeX, safeY) = clampScreenCoordinate(x, y) ?: return false
        val tapDuration = TouchSettingsPreferences.config.value.tapDurationMs
        val firstOk = injectTap(displayId = displayId, x = safeX, y = safeY, durationMs = tapDuration)
        if (!firstOk) return false
        mainHandler.postDelayed(
            {
                runCatching {
                    injectTap(displayId = displayId, x = safeX, y = safeY, durationMs = tapDuration)
                }
            },
            DOUBLE_TAP_INTERVAL_MS
        )
        return true
    }

    /**
     * Synthesizes a continuous drag/swipe path gesture (e.g. scrolling lists or dragging 2GIS/Navigator maps)
     * with duration clamped to `50..1500 ms`.
     */
    fun injectPathGesture(
        displayId: Int = Display.DEFAULT_DISPLAY,
        points: List<Pair<Float, Float>>,
        durationMs: Long = 150L
    ): Boolean {
        if (points.isEmpty()) return false
        val sanitized = ArrayList<Pair<Float, Float>>(points.size)
        for (pt in points) {
            val clamped = clampScreenCoordinate(pt.first, pt.second) ?: continue
            val prev = sanitized.lastOrNull()
            if (prev == null ||
                kotlin.math.abs(clamped.first - prev.first) >= 0.5f ||
                kotlin.math.abs(clamped.second - prev.second) >= 0.5f
            ) {
                sanitized.add(clamped)
            }
        }
        if (sanitized.isEmpty()) return false
        if (sanitized.size == 1) {
            return injectTap(
                displayId = displayId,
                x = sanitized[0].first,
                y = sanitized[0].second,
                durationMs = TouchSettingsPreferences.config.value.tapDurationMs
            )
        }
        val first = sanitized.first()
        val path = Path().apply {
            moveTo(first.first, first.second)
            for (i in 1 until sanitized.size) {
                val pt = sanitized[i]
                lineTo(pt.first, pt.second)
            }
        }
        val clampedDuration = durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val builder = GestureDescription.Builder().addStroke(stroke)
        applyTargetDisplayId(builder, displayId)
        return runCatching {
            dispatchGesture(builder.build(), createDiagnosticGestureCallback("path"), mainHandler)
        }.onFailure { e ->
            Log.w(TAG, "injectPathGesture failed: ${e.message}")
        }.getOrDefault(false)
    }

    /**
     * Synthesizes a multi-touch gesture (e.g. two-finger pinch/zoom on maps) on [displayId].
     */
    fun injectMultiTouchGesture(
        displayId: Int = Display.DEFAULT_DISPLAY,
        startPointers: List<ScaledTouchPointer>,
        endPointers: List<ScaledTouchPointer>,
        durationMs: Long = 160L
    ): Boolean {
        val count = minOf(startPointers.size, endPointers.size).coerceAtMost(GestureDescription.getMaxStrokeCount())
        if (count <= 0) return false
        val builder = GestureDescription.Builder()
        val clampedDuration = durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
        var addedStrokes = 0
        for (i in 0 until count) {
            val s = clampScreenCoordinate(startPointers[i].x, startPointers[i].y) ?: continue
            val e = clampScreenCoordinate(endPointers[i].x, endPointers[i].y) ?: continue
            val p = Path().apply {
                moveTo(s.first, s.second)
                lineTo(e.first, e.second)
            }
            builder.addStroke(GestureDescription.StrokeDescription(p, 0L, clampedDuration))
            addedStrokes++
        }
        if (addedStrokes == 0) return false
        applyTargetDisplayId(builder, displayId)
        return runCatching {
            dispatchGesture(builder.build(), createDiagnosticGestureCallback("multiTouch"), mainHandler)
        }.onFailure { e ->
            Log.w(TAG, "injectMultiTouchGesture failed: ${e.message}")
        }.getOrDefault(false)
    }

    /**
     * Processes raw CarLife channel `0x0006` (`MSG_TOUCH_ACTION`) stream (`ACTION_DOWN=0`, `ACTION_MOVE=2`,
     * `ACTION_UP=1`) and dispatches:
     * - Short tap (`40–60 ms`) when displacement between `DOWN` and `UP` is negligible,
     * - Accumulated `android.graphics.Path` swipe with real duration `(upTime - downTime).coerceIn(50L, 1500L)`
     *   for scrolling and dragging maps.
     */
    fun handleMotionStream(
        displayId: Int = Display.DEFAULT_DISPLAY,
        action: Int,
        x: Float,
        y: Float,
        synthesizeClickUp: Boolean = false,
        isDoubleClick: Boolean = false,
        isLongPress: Boolean = false
    ): Boolean {
        val (safeX, safeY) = clampScreenCoordinate(x, y) ?: run {
            resetGestureState()
            return false
        }
        val touchCfg = TouchSettingsPreferences.config.value

        if (isDoubleClick) {
            resetGestureState()
            return injectDoubleTap(displayId = displayId, x = safeX, y = safeY)
        }
        if (isLongPress) {
            resetGestureState()
            return injectLongPress(
                displayId = displayId,
                x = safeX,
                y = safeY,
                durationMs = touchCfg.longPressDurationMs
            )
        }
        if (synthesizeClickUp) {
            resetGestureState()
            if (isDuplicateTrailingSyntheticTap(safeX, safeY)) {
                Log.d(
                    TAG,
                    "0x0006 skipped duplicate trailing SINGLE_CLICK at (${safeX.toInt()},${safeY.toInt()})"
                )
                return false
            }
            val tapped = injectTap(
                displayId = displayId,
                x = safeX,
                y = safeY,
                durationMs = touchCfg.tapDurationMs
            )
            recordTapDispatch(safeX, safeY)
            return tapped
        }

        val nowUptimeMs = SystemClock.uptimeMillis()
        if (isTrackingGesture &&
            touchDownUptimeMs > 0L &&
            (nowUptimeMs - touchDownUptimeMs) > STALE_GESTURE_TIMEOUT_MS
        ) {
            Log.w(TAG, "Resetting stale 0x0006 gesture after ${nowUptimeMs - touchDownUptimeMs}ms without ACTION_UP")
            resetGestureState()
        }

        return when (action) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = safeX
                touchStartY = safeY
                touchDownUptimeMs = nowUptimeMs
                movementPoints.clear()
                movementPoints.add(safeX to safeY)
                isTrackingGesture = true
                true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isTrackingGesture) {
                    touchStartX = safeX
                    touchStartY = safeY
                    touchDownUptimeMs = nowUptimeMs
                    movementPoints.clear()
                    movementPoints.add(safeX to safeY)
                    isTrackingGesture = true
                }
                val lastPt = movementPoints.lastOrNull()
                val deadzoneSq = touchCfg.moveDeadzonePxSq
                val shouldAppend = lastPt == null ||
                    ((safeX - lastPt.first) * (safeX - lastPt.first) + (safeY - lastPt.second) * (safeY - lastPt.second) >= deadzoneSq)
                if (shouldAppend) {
                    if (movementPoints.size >= MAX_PATH_POINTS) {
                        // Keep start point and decimate interior points smoothly for long map drags
                        val compacted = ArrayList<Pair<Float, Float>>(MAX_PATH_POINTS / 2 + 2)
                        compacted.add(movementPoints.first())
                        for (i in 2 until movementPoints.size step 2) {
                            compacted.add(movementPoints[i])
                        }
                        movementPoints.clear()
                        movementPoints.addAll(compacted)
                    }
                    movementPoints.add(safeX to safeY)
                }
                true
            }

            MotionEvent.ACTION_UP -> {
                if (!isTrackingGesture) {
                    val tapped = injectTap(
                        displayId = displayId,
                        x = safeX,
                        y = safeY,
                        durationMs = touchCfg.tapDurationMs
                    )
                    recordTapDispatch(safeX, safeY)
                    tapped
                } else {
                    isTrackingGesture = false
                    movementPoints.add(safeX to safeY)
                    val upTimeMs = nowUptimeMs
                    val elapsedMs = (upTimeMs - touchDownUptimeMs).coerceAtLeast(0L)
                    val isTap = isShortTapGesture(
                        startX = touchStartX,
                        startY = touchStartY,
                        endX = safeX,
                        endY = safeY,
                        points = movementPoints,
                        tapSlopPx = touchCfg.tapSlopPx
                    )
                    val result = if (isTap) {
                        val tapped = injectTap(
                            displayId = displayId,
                            x = safeX,
                            y = safeY,
                            durationMs = touchCfg.tapDurationMs
                        )
                        recordTapDispatch(safeX, safeY)
                        tapped
                    } else {
                        val swipeDurationMs = computeSwipeDurationMs(
                            downTimeMs = touchDownUptimeMs,
                            upTimeMs = upTimeMs,
                            swipeSpeedFactor = touchCfg.swipeSpeedFactor
                        )
                        injectPathGesture(
                            displayId = displayId,
                            points = movementPoints.toList(),
                            durationMs = swipeDurationMs
                        )
                    }
                    resetGestureState()
                    Log.d(
                        TAG,
                        "0x0006 gesture dispatched (${if (isTap) "TAP ${touchCfg.tapDurationMs}ms" else "SWIPE ${elapsedMs}ms×${touchCfg.swipeSpeedFactor}"}) -> display=$displayId (${safeX.toInt()},${safeY.toInt()}) ok=$result"
                    )
                    result
                }
            }

            else -> {
                resetGestureState()
                false
            }
        }
    }

    fun isSplitScreenActive(): Boolean {
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        if (windowList.any { it.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER }) {
            return true
        }
        val appRects = ArrayList<Pair<String, Rect>>()
        var hasDockedNonLauncherWindow = false
        var hasChooserOrLauncherWindow = false
        val (screenW, screenH) = runCatching { getPhysicalScreenSize() }.getOrDefault(0 to 0)
        for (win in windowList) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString().orEmpty()
            if (pkg.isBlank() || isTransientSystemWindowPackage(pkg)) continue
            val bounds = Rect()
            runCatching { win.getBoundsInScreen(bounds) }
            if (bounds.width() > 0 && bounds.height() > 0) {
                appRects.add(pkg to bounds)
                if (matchesRecentsPackage(pkg)) {
                    hasChooserOrLauncherWindow = true
                } else if (screenW > 0 && screenH > 0 && isDockedSplitWindowBounds(bounds, screenW, screenH)) {
                    hasDockedNonLauncherWindow = true
                }
            }
        }
        if (hasDockedNonLauncherWindow && hasChooserOrLauncherWindow) {
            return true
        }
        if (appRects.size < 2) return false
        for (i in 0 until appRects.size) {
            for (j in i + 1 until appRects.size) {
                val (pkgA, rectA) = appRects[i]
                val (pkgB, rectB) = appRects[j]
                if (!pkgA.equals(pkgB, ignoreCase = true) && !Rect.intersects(rectA, rectB)) {
                    if (screenW <= 0 || screenH <= 0 ||
                        (isDockedSplitWindowBounds(rectA, screenW, screenH) &&
                            isDockedSplitWindowBounds(rectB, screenW, screenH))
                    ) {
                        return true
                    }
                }
            }
        }
        return false
    }

    fun isPackageInForeground(packageName: String): Boolean {
        val target = packageName.trim()
        if (target.isEmpty()) return false
        if (currentForegroundPackage.equals(target, ignoreCase = true)) return true
        val activeRootPkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (activeRootPkg.equals(target, ignoreCase = true)) return true
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        return windowList.any { win ->
            win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                runCatching { win.root?.packageName?.toString() }.getOrNull()
                    .equals(target, ignoreCase = true)
        }
    }

    suspend fun awaitForegroundPackage(
        packageName: String,
        timeoutMs: Long = 1_600L
    ): Boolean {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(100L)
        while (SystemClock.elapsedRealtime() < deadline) {
            if (isPackageInForeground(cleanPkg)) return true
            delay(50L)
        }
        return isPackageInForeground(cleanPkg)
    }

    fun performBackAction(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    fun performHomeAction(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)

    fun performRecentsAction(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_RECENTS) }.getOrDefault(false)

    fun performToggleSplitScreenAction(): Boolean {
        val toggled = runCatching { performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) }.getOrDefault(false)
        if (toggled && isSplitScreenActive()) return true
        val openedRecents = runCatching { performGlobalAction(GLOBAL_ACTION_RECENTS) }.getOrDefault(false)
        if (!openedRecents) return false
        mainHandler.postDelayed({
            runCatching {
                val splitNode = findVisibleSplitScreenMenuNode(collectAccessibleRoots())
                if (splitNode != null) {
                    clickNodeOrParent(splitNode)
                }
            }
        }, 260L)
        return true
    }

    /**
     * Reliably activates system Split-Screen on Android 12–16 / Samsung One UI:
     * 1) Returns `true` immediately if split-screen is already active.
     * 2) Tries `GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN` and verifies split-screen actually engaged.
     * 3) Opens Recents, clicks a direct split action OR clicks the Samsung One UI task app icon
     *    (with long-click fallback on centered card) to open the task menu and tap Split-Screen.
     * 4) Closes Recents with Back on failure so Recents does not stay stranded on screen.
     */
    suspend fun performToggleSplitScreenSuspend(
        targetPackage: String = "",
        targetLabel: String = "",
        targetAliases: List<String> = emptyList()
    ): Boolean {
        if (isSplitScreenActive()) return true

        val directAccepted = runCatching {
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        }.getOrDefault(false)
        if (directAccepted && awaitSplitScreenActivated(timeoutMs = 150L)) {
            return true
        }

        val openedRecents = runCatching {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
        }.getOrDefault(false)
        if (!openedRecents) return false

        var recentsRoots: List<AccessibilityNodeInfo> = emptyList()
        repeat(12) {
            delay(55L)
            val roots = collectAccessibleRoots()
            val hasRecentsUi = roots.any { matchesRecentsPackage(it.packageName?.toString()) } ||
                findVisibleSplitScreenMenuNode(roots) != null
            if (hasRecentsUi) {
                delay(110L)
                recentsRoots = collectAccessibleRoots()
                return@repeat
            }
        }
        if (recentsRoots.isEmpty()) {
            recentsRoots = collectAccessibleRoots()
        }

        // Case A: Split-screen chip/button is directly exposed in Recents
        var splitMenuNode = findVisibleSplitScreenMenuNode(recentsRoots)
        val (screenW, screenH) = runCatching { getPhysicalScreenSize() }.getOrDefault(1080 to 2340)
        if (splitMenuNode != null) {
            if (clickMenuItemNodeOrParent(splitMenuNode, screenH) || tapNodeBoundsFallback(splitMenuNode)) {
                if (awaitSplitScreenActivated(timeoutMs = 1_200L)) return true
            }
        }

        val resolvedAliases = buildList {
            if (targetLabel.isNotBlank()) add(targetLabel.trim())
            targetAliases.forEach { alias ->
                val clean = alias.trim()
                if (clean.isNotEmpty() && none { it.equals(clean, ignoreCase = true) }) {
                    add(clean)
                }
            }
        }
        val targetIsSelf = targetPackage.isNotBlank() && targetPackage == packageName
        val excludedAppLabels = if (targetIsSelf ||
            resolvedAliases.any { it.contains("jetta", ignoreCase = true) || it.contains("carlife", ignoreCase = true) }
        ) {
            emptyList()
        } else {
            listOf("jetta connect", "carlife bridge", "jetta mirror")
        }

        // Case B: Samsung One UI Recents — tap ONLY the target app's header/app icon (never JETTA Connect!).
        // On One UI landscape Recents, the just-opened app is often parked one card to the right of JETTA Connect;
        // if no matching target icon is clearly visible yet, swipe Recents horizontally left to bring it to center.
        var iconMatch = findRecentsTaskMenuTriggerWithScore(
            roots = recentsRoots,
            targetLabel = targetLabel,
            targetAliases = resolvedAliases,
            excludedLabels = excludedAppLabels,
            screenWidth = screenW,
            screenHeight = screenH
        )
        val iconRect = Rect()
        val needsScrollToRightCard = resolvedAliases.isNotEmpty() && (
            iconMatch == null ||
                iconMatch.score < 1000 ||
                run {
                    iconMatch.node.getBoundsInScreen(iconRect)
                    iconRect.centerX() > (screenW * 0.84f).toInt()
                }
            )
        if (needsScrollToRightCard) {
            val startX = (screenW * 0.58f).coerceAtLeast(10f)
            val endX = (screenW * 0.20f).coerceAtLeast(10f)
            val midY = (screenH * 0.48f).coerceAtLeast(10f)
            val swiped = injectPathGesture(
                displayId = Display.DEFAULT_DISPLAY,
                points = listOf(startX to midY, endX to midY),
                durationMs = 180L
            )
            if (swiped) {
                delay(180L)
                recentsRoots = collectAccessibleRoots()
                val afterSwipe = findRecentsTaskMenuTriggerWithScore(
                    roots = recentsRoots,
                    targetLabel = targetLabel,
                    targetAliases = resolvedAliases,
                    excludedLabels = excludedAppLabels,
                    screenWidth = screenW,
                    screenHeight = screenH
                )
                if (afterSwipe != null && (iconMatch == null || afterSwipe.score >= iconMatch.score)) {
                    iconMatch = afterSwipe
                }
            }
        }

        val iconTrigger = iconMatch?.node
        if (iconTrigger != null) {
            val clickedHeader = clickSmallHeaderNodeOrParent(iconTrigger, screenW, screenH)
            if (clickedHeader) {
                repeat(5) {
                    delay(60L)
                    splitMenuNode = findVisibleSplitScreenMenuNode(collectAccessibleRoots())
                    if (splitMenuNode != null) return@repeat
                }
            }
            if (splitMenuNode == null) {
                val tappedIcon = tapNodeBoundsFallback(iconTrigger)
                if (tappedIcon) {
                    repeat(6) {
                        delay(60L)
                        splitMenuNode = findVisibleSplitScreenMenuNode(collectAccessibleRoots())
                        if (splitMenuNode != null) return@repeat
                    }
                }
            }
        }

        // Case C: Fallback long-click on target Recents task card (avoiding JETTA Connect card)
        if (splitMenuNode == null) {
            val cardNode = findCenteredRecentsTaskCard(
                roots = recentsRoots,
                targetLabel = targetLabel,
                targetAliases = resolvedAliases,
                excludedLabels = excludedAppLabels,
                screenWidth = screenW,
                screenHeight = screenH
            )
            if (cardNode != null && runCatching { cardNode.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }.getOrDefault(false)) {
                repeat(6) {
                    delay(60L)
                    splitMenuNode = findVisibleSplitScreenMenuNode(collectAccessibleRoots())
                    if (splitMenuNode != null) return@repeat
                }
            }
        }

        if (splitMenuNode != null) {
            val clickedMenu = clickMenuItemNodeOrParent(splitMenuNode!!, screenH) ||
                tapNodeBoundsFallback(splitMenuNode!!)
            if (clickedMenu && awaitSplitScreenActivated(timeoutMs = 1_200L)) {
                return true
            }
        }

        Log.w(TAG, "Recents split-screen menu not entered for pkg=$targetPackage label=$targetLabel; closing Recents")
        performBackAction()
        return false
    }

    /**
     * When Samsung One UI displays the Split-Screen second-app picker («Выбор приложения») in Half 2,
     * directly taps the matching [targetLabels] app tile inside it so One UI places App 2 into Split Slot 2
     * natively without spawning duplicate tasks or collapsing to full-screen.
     */
    suspend fun trySelectSecondAppInSplitChooser(
        targetPackage: String,
        targetLabels: List<String>
    ): Boolean {
        val cleanLabels = targetLabels.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        if (cleanLabels.isEmpty()) return false
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        val (screenW, screenH) = runCatching { getPhysicalScreenSize() }.getOrDefault(1080 to 2340)
        val chooserRoots = windowList.mapNotNull { win ->
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            val root = runCatching { win.root }.getOrNull() ?: return@mapNotNull null
            val pkg = root.packageName?.toString().orEmpty()
            if (!matchesRecentsPackage(pkg)) return@mapNotNull null
            val b = Rect()
            runCatching { win.getBoundsInScreen(b) }
            // Split chooser occupies roughly half the screen or explicitly shows «Выбор приложения»
            val looksHalfOrSplitChooser = (screenW > 0 && isDockedSplitWindowBounds(b, screenW, screenH)) ||
                findFirstMatchingNode(root, MAX_TRAVERSE_NODES) { node ->
                    val t = "${node.text?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()}".lowercase()
                    t.contains("выбор приложения") || t.contains("select app")
                } != null
            if (looksHalfOrSplitChooser) root else null
        }
        if (chooserRoots.isEmpty()) return false

        val rect = Rect()
        var bestTile: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        for (root in chooserRoots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_RECENTS_TRAVERSE_NODES) {
                val node = queue.removeFirst()
                visited++
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
                if (!node.isVisibleToUser) continue
                val t = node.text?.toString()?.trim().orEmpty()
                val d = node.contentDescription?.toString()?.trim().orEmpty()
                val combined = "$t $d".trim()
                if (combined.isEmpty()) continue
                val id = runCatching { node.viewIdResourceName }.getOrNull()
                if (isExcludedRecentsControl(id, t, d)) continue
                val matchedAlias = cleanLabels.firstOrNull { alias ->
                    combined.contains(alias, ignoreCase = true)
                } ?: continue
                node.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= 0) continue
                val exact = t.equals(matchedAlias, ignoreCase = true) || d.equals(matchedAlias, ignoreCase = true)
                val clickableTarget = findClickableAncestor(node, maxDepth = 3)
                val score = (if (exact) 1200 else 800) + (if (clickableTarget != null) 300 else 0)
                if (score > bestScore) {
                    bestScore = score
                    bestTile = clickableTarget ?: node
                }
            }
        }
        val tile = bestTile ?: return false
        val tapped = (tile.isClickable && runCatching { tile.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) ||
            tapNodeBoundsFallback(tile)
        if (!tapped) return false
        delay(220L)
        return true
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo, maxDepth: Int): AccessibilityNodeInfo? {
        var curr: AccessibilityNodeInfo? = node
        var depth = 0
        while (curr != null && depth <= maxDepth) {
            if (curr.isClickable) return curr
            curr = curr.parent
            depth++
        }
        return null
    }

    private suspend fun awaitSplitScreenActivated(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(100L)
        while (SystemClock.elapsedRealtime() < deadline) {
            if (isSplitScreenActive()) return true
            delay(65L)
        }
        return isSplitScreenActive()
    }

    private fun collectAccessibleRoots(): List<AccessibilityNodeInfo> = buildList {
        runCatching { windows }.getOrNull()
            ?.sortedByDescending { w -> runCatching { w.layer }.getOrDefault(0) }
            ?.forEach { w ->
                runCatching { w.root }.getOrNull()?.let { r ->
                    if (none { it === r }) add(r)
                }
            }
        runCatching { rootInActiveWindow }.getOrNull()?.let { r ->
            if (none { it === r }) add(r)
        }
    }

    private fun findVisibleSplitScreenMenuNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        for (root in roots) {
            val match = findFirstMatchingNode(root, maxTraverseNodes = MAX_RECENTS_TRAVERSE_NODES) { node ->
                if (!node.isVisibleToUser) return@findFirstMatchingNode false
                val text = node.text?.toString()
                val desc = node.contentDescription?.toString()
                isSplitScreenMenuActionLabel(text) || isSplitScreenMenuActionLabel(desc)
            }
            if (match != null) return match
        }
        return null
    }

    private fun hasSmallClickableHeader(
        node: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        val maxW = (screenWidth.coerceAtLeast(1) * 0.48f).toInt()
        val maxH = (screenHeight.coerceAtLeast(1) * 0.24f).toInt()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        val b = Rect()
        while (current != null && depth < 3) {
            val id = runCatching { current.viewIdResourceName }.getOrNull().orEmpty().lowercase()
            if (id.contains("task_view") ||
                id.contains("snapshot") ||
                id.contains("thumbnail") ||
                id.contains("task_card")
            ) {
                break
            }
            current.getBoundsInScreen(b)
            if (current.isClickable && b.width() in 1..maxW && b.height() in 1..maxH) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    private fun collectRecentsCardContextLabel(
        node: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int
    ): String {
        val parts = LinkedHashSet<String>(6)
        val b = Rect()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        val maxCardW = (screenWidth.coerceAtLeast(1) * 0.78f).toInt()
        val maxCardH = (screenHeight.coerceAtLeast(1) * 0.88f).toInt()
        var cardContainer: AccessibilityNodeInfo? = null

        while (current != null && depth < 4) {
            current.getBoundsInScreen(b)
            if (depth > 0 && b.width() > maxCardW && b.height() > maxCardH) {
                break
            }
            current.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            current.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            val id = runCatching { current.viewIdResourceName }.getOrNull().orEmpty().lowercase()
            cardContainer = current
            if (id.contains("task_view") || id.contains("task_card") || id.contains("task_header")) {
                break
            }
            current = current.parent
            depth++
        }

        if (cardContainer != null) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(cardContainer)
            var visited = 0
            while (queue.isNotEmpty() && visited < 24) {
                val child = queue.removeFirst()
                visited++
                child.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }?.let { parts.add(it) }
                child.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }?.let { parts.add(it) }
                for (i in 0 until child.childCount) {
                    child.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return parts.joinToString(" | ")
    }

    private data class ScoredRecentsNode(
        val node: AccessibilityNodeInfo,
        val score: Int
    )

    private fun findRecentsTaskMenuTriggerWithScore(
        roots: List<AccessibilityNodeInfo>,
        targetLabel: String,
        targetAliases: List<String>,
        excludedLabels: List<String>,
        screenWidth: Int,
        screenHeight: Int
    ): ScoredRecentsNode? {
        val recentsRoots = roots.filter { matchesRecentsPackage(it.packageName?.toString()) }
            .ifEmpty { roots }
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        val cleanTargetLabel = targetLabel.trim()
        val rect = Rect()

        for (root in recentsRoots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_RECENTS_TRAVERSE_NODES) {
                val node = queue.removeFirst()
                visited++
                val count = node.childCount
                for (i in 0 until count) {
                    node.getChild(i)?.let { queue.add(it) }
                }
                if (!node.isVisibleToUser) continue
                node.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= 0) continue

                val viewId = runCatching { node.viewIdResourceName }.getOrNull()
                val text = node.text?.toString()
                val desc = node.contentDescription?.toString()
                val clickableHeader = hasSmallClickableHeader(node, screenWidth, screenHeight) ||
                    matchesTaskIconViewId(viewId)
                if (!clickableHeader) continue
                val cardContextLabel = collectRecentsCardContextLabel(node, screenWidth, screenHeight)
                val score = scoreRecentsTaskIconNode(
                    viewId = viewId,
                    text = text,
                    desc = desc,
                    isClickable = true,
                    centerX = rect.centerX(),
                    centerY = rect.centerY(),
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    targetLabel = cleanTargetLabel,
                    boundsWidth = rect.width(),
                    boundsHeight = rect.height(),
                    cardContextLabel = cardContextLabel,
                    targetAliases = targetAliases,
                    excludedLabels = excludedLabels
                )
                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                }
            }
        }
        return if (bestNode != null && bestScore > 0) ScoredRecentsNode(bestNode, bestScore) else null
    }

    private fun findCenteredRecentsTaskCard(
        roots: List<AccessibilityNodeInfo>,
        targetLabel: String,
        targetAliases: List<String>,
        excludedLabels: List<String>,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val recentsRoots = roots.filter { matchesRecentsPackage(it.packageName?.toString()) }
            .ifEmpty { roots }
        var bestCard: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        val rect = Rect()
        val minW = (screenWidth * 0.25f).toInt()
        val minH = (screenHeight * 0.25f).toInt()
        val aliases = (listOf(targetLabel) + targetAliases)
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .distinctBy { it.lowercase() }
        for (root in recentsRoots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_RECENTS_TRAVERSE_NODES) {
                val node = queue.removeFirst()
                visited++
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
                if (!node.isVisibleToUser) continue
                val viewId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty().lowercase()
                val text = node.text?.toString()
                val desc = node.contentDescription?.toString()
                if (isExcludedRecentsControl(viewId, text, desc)) continue
                node.getBoundsInScreen(rect)
                if (rect.width() < minW || rect.height() < minH) continue
                if (!node.isLongClickable && !viewId.contains("task") && !viewId.contains("snapshot")) continue
                val contextLabel = collectRecentsCardContextLabel(node, screenWidth, screenHeight)
                val combined = "${text.orEmpty()} ${desc.orEmpty()} $contextLabel".lowercase()
                val matchesTarget = aliases.any { combined.contains(it.lowercase()) }
                if (!matchesTarget && excludedLabels.any { combined.contains(it.lowercase()) }) {
                    continue
                }
                val centerBias = 200 - ((kotlin.math.abs(rect.centerX() - screenWidth / 2f) / screenWidth.coerceAtLeast(1)) * 200f).toInt()
                val labelBonus = if (matchesTarget) 1000 else 0
                val score = labelBonus + centerBias + (if (node.isLongClickable) 150 else 0)
                if (score > bestScore) {
                    bestScore = score
                    bestCard = node
                }
            }
        }
        return bestCard
    }

    private fun hasActiveMediaProjectionConsentWindowInTree(): Boolean {
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        for (win in windowList) {
            val root = runCatching { win.root }.getOrNull() ?: continue
            val rootPkg = root.packageName?.toString().orEmpty()
            if (!isMediaProjectionDialogPackage(rootPkg, null)) continue
            if (isConsentPromptRoot(root)) return true
        }
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        val activePkg = activeRoot.packageName?.toString().orEmpty()
        return isMediaProjectionDialogPackage(activePkg, null) && isConsentPromptRoot(activeRoot)
    }

    private fun isConsentPromptRoot(root: AccessibilityNodeInfo): Boolean {
        if (POSITIVE_BUTTON_VIEW_IDS.any { id ->
                id.contains("screen_share_permission") &&
                    runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull()?.isNotEmpty() == true
            }
        ) {
            return true
        }
        val hasConfirmBtn = findConfirmButtonNode(root) != null
        if (!hasConfirmBtn) return false
        return findFirstMatchingNode(root) { node ->
            val t = node.text?.toString()
            val d = node.contentDescription?.toString()
            isEntireScreenOptionLabel(t) ||
                isEntireScreenOptionLabel(d) ||
                isSingleAppSelectorLabel(t) ||
                isSingleAppSelectorLabel(d) ||
                isMediaProjectionConsentText(t) ||
                isMediaProjectionConsentText(d)
        } != null
    }

    /**
     * Maps Head Unit / steering wheel hard keys to Accessibility global actions.
     */
    fun handleSystemHardKey(androidKeyCode: Int): Boolean {
        return when (androidKeyCode) {
            KeyEvent.KEYCODE_BACK -> performBackAction()
            KeyEvent.KEYCODE_HOME -> performHomeAction()
            KeyEvent.KEYCODE_APP_SWITCH -> performRecentsAction()
            else -> false
        }
    }

    private fun applyTargetDisplayId(
        builder: GestureDescription.Builder,
        displayId: Int
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && displayId != Display.DEFAULT_DISPLAY) {
            runCatching { builder.setDisplayId(displayId) }
        }
    }

    companion object {
        private const val TAG = "CarLifeAccessibilitySvc"

        const val DEFAULT_TAP_DURATION_MS = 50L // 40..60 ms short click
        const val MIN_TAP_DURATION_MS = 40L
        const val MAX_TAP_DURATION_MS = 60L
        const val DEFAULT_LONG_PRESS_DURATION_MS = 600L
        const val MIN_LONG_PRESS_DURATION_MS = 450L
        const val DOUBLE_TAP_INTERVAL_MS = 110L
        const val MIN_SWIPE_DURATION_MS = 50L
        const val MAX_SWIPE_DURATION_MS = 1500L
        const val EDGE_BACK_GUARD_PX = 14f
        private const val MAX_PATH_POINTS = 64
        private const val STALE_GESTURE_TIMEOUT_MS = 8_000L
        private const val TAP_SLOP_PX_SQ = 256f // 16 px threshold
        private const val MAX_TRAVERSE_NODES = 180
        private const val MAX_RECENTS_TRAVERSE_NODES = 600
        private const val AUTO_CONFIRM_DEBOUNCE_MS = 120L
        internal const val DUPLICATE_SYNTHETIC_CLICK_WINDOW_MS = 220L
        internal const val DUPLICATE_SYNTHETIC_CLICK_RADIUS_PX = 42f
        const val DEFAULT_AUTO_CONFIRM_WINDOW_MS = 12_000L

        internal fun isDuplicateTrailingTap(
            lastTapElapsedMs: Long,
            lastTapX: Float,
            lastTapY: Float,
            candidateX: Float,
            candidateY: Float,
            nowElapsedMs: Long
        ): Boolean {
            if (lastTapElapsedMs <= 0L || lastTapX.isNaN() || lastTapY.isNaN()) return false
            val dt = nowElapsedMs - lastTapElapsedMs
            if (dt !in 0L..DUPLICATE_SYNTHETIC_CLICK_WINDOW_MS) return false
            val dx = candidateX - lastTapX
            val dy = candidateY - lastTapY
            return (dx * dx + dy * dy) <= (DUPLICATE_SYNTHETIC_CLICK_RADIUS_PX * DUPLICATE_SYNTHETIC_CLICK_RADIUS_PX)
        }

        private val POSITIVE_BUTTON_VIEW_IDS = listOf(
            "android:id/button1",
            "com.android.systemui:id/button1",
            "com.android.systemui:id/screen_share_permission_dialog_start_btn"
        )

        private val autoConfirmDeadlineElapsedMs = AtomicLong(0L)

        fun resolveAutoConfirmDelayMs(): Long =
            com.example.core.projection.ScreenKeepAlivePreferences.config.value.autoConfirmTapDelayMs.coerceIn(
                com.example.core.projection.ScreenKeepAlivePreferences.MIN_AUTO_CONFIRM_TAP_DELAY_MS,
                com.example.core.projection.ScreenKeepAlivePreferences.MAX_AUTO_CONFIRM_TAP_DELAY_MS
            )

        /**
         * Arms a strictly time-bounded window during which [CarLifeAccessibilityService]
         * will automatically confirm the `com.android.systemui` MediaProjection «Весь экран» dialog.
         */
        fun armAutoConfirmMediaProjection(timeoutMs: Long = DEFAULT_AUTO_CONFIRM_WINDOW_MS) {
            val safeTimeout = timeoutMs.coerceIn(1_000L, 20_000L)
            autoConfirmDeadlineElapsedMs.set(SystemClock.elapsedRealtime() + safeTimeout)
        }

        fun disarmAutoConfirmMediaProjection() {
            autoConfirmDeadlineElapsedMs.set(0L)
        }

        fun isAutoConfirmMediaProjectionArmed(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
            val deadline = autoConfirmDeadlineElapsedMs.get()
            if (deadline <= 0L) return false
            if (nowElapsedMs > deadline) {
                autoConfirmDeadlineElapsedMs.compareAndSet(deadline, 0L)
                return false
            }
            return true
        }

        internal fun isMediaProjectionDialogPackage(packageName: String?, className: String? = null): Boolean {
            val pkg = packageName.orEmpty().lowercase()
            val cls = className.orEmpty().lowercase()
            if (pkg == "com.android.systemui") return true
            if (pkg.contains("systemui") || cls.contains("mediaprojection")) return true
            return false
        }

        internal fun isMediaProjectionConsentEvent(
            packageName: String?,
            className: String?,
            isPromptArmedOrActive: Boolean = isAutoConfirmMediaProjectionArmed() ||
                com.example.core.projection.FloatingCockpitOverlayState.isMediaProjectionPromptActive.value
        ): Boolean {
            val cls = className.orEmpty().lowercase()
            if (cls.contains("mediaprojection") ||
                cls.contains("screencapture") ||
                cls.contains("screenrecordpermission")
            ) {
                return true
            }
            return isPromptArmedOrActive && isMediaProjectionDialogPackage(packageName, className)
        }

        internal fun isMediaProjectionConsentText(raw: String?): Boolean {
            val text = raw?.trim()?.lowercase().orEmpty()
            if (text.isEmpty()) return false
            return text.contains("трансляц") ||
                text.contains("запись экрана") ||
                text.contains("поделиться экраном") ||
                text.contains("cast") ||
                text.contains("screen recording") ||
                text.contains("share your screen") ||
                text.contains("start recording or casting")
        }

        internal fun isSplitScreenMenuActionLabel(raw: String?): Boolean {
            val text = raw?.trim()?.lowercase().orEmpty()
            if (text.isEmpty()) return false
            if (text.contains("не поддерж") ||
                text.contains("not support") ||
                text.contains("doesn't support") ||
                text.contains("cannot") ||
                text.contains("can't") ||
                text.contains("невозможно")
            ) {
                return false
            }
            return text.contains("разделен") ||
                text.contains("разделён") ||
                text.contains("разделить") ||
                text.contains("split screen") ||
                text.contains("split top") ||
                text.contains("multi window")
        }

        internal fun matchesRecentsPackage(packageName: String?): Boolean {
            val pkg = packageName?.trim()?.lowercase().orEmpty()
            if (pkg.isEmpty()) return false
            return pkg == "com.sec.android.app.launcher" ||
                pkg == "com.android.launcher3" ||
                pkg == "com.google.android.apps.nexuslauncher" ||
                pkg == "com.android.systemui" ||
                pkg.contains("launcher")
        }

        internal fun matchesTaskIconViewId(viewId: String?): Boolean {
            val id = viewId?.trim()?.lowercase().orEmpty()
            if (id.isEmpty()) return false
            return id.endsWith(":id/icon") ||
                id.contains("task_icon") ||
                id.contains("app_icon") ||
                id.contains("header_icon") ||
                id.contains("task_menu")
        }

        internal fun isExcludedRecentsControl(
            viewId: String?,
            text: String?,
            desc: String?
        ): Boolean {
            val id = viewId?.trim()?.lowercase().orEmpty()
            val combined = "${text.orEmpty()} ${desc.orEmpty()}".trim().lowercase()
            if (id.contains("clear_all") ||
                id.contains("close_all") ||
                id.contains("search") ||
                id.contains("hotseat") ||
                id.contains("dock")
            ) {
                return true
            }
            return combined.contains("закрыть все") ||
                combined.contains("очистить все") ||
                combined.contains("clear all") ||
                combined.contains("close all") ||
                combined.contains("поиск") ||
                combined == "search"
        }

        internal fun scoreRecentsTaskIconNode(
            viewId: String?,
            text: String?,
            desc: String?,
            isClickable: Boolean,
            centerX: Int,
            centerY: Int,
            screenWidth: Int,
            screenHeight: Int,
            targetLabel: String,
            boundsWidth: Int = 0,
            boundsHeight: Int = 0,
            cardContextLabel: String = "",
            targetAliases: List<String> = emptyList(),
            excludedLabels: List<String> = emptyList()
        ): Int {
            if (!isClickable) return Int.MIN_VALUE
            if (isExcludedRecentsControl(viewId, text, desc)) return Int.MIN_VALUE
            val safeW = screenWidth.coerceAtLeast(1)
            val safeH = screenHeight.coerceAtLeast(1)
            val iconIdMatch = matchesTaskIconViewId(viewId)
            val idLower = viewId?.trim()?.lowercase().orEmpty()
            if (!iconIdMatch && (
                    idLower.contains("snapshot") ||
                        idLower.contains("thumbnail") ||
                        idLower.contains("task_view") ||
                        idLower.contains("task_card") ||
                        idLower.contains("recents_item")
                    )
            ) {
                return Int.MIN_VALUE
            }
            if (boundsWidth > 0 && boundsHeight > 0 &&
                (boundsWidth > (safeW * 0.44f).toInt() || boundsHeight > (safeH * 0.22f).toInt())
            ) {
                return Int.MIN_VALUE
            }
            // Exclude top status/search strip and bottom Suggested Apps / navigation bar dock
            if (centerY < (safeH * 0.06f) || centerY > (safeH * 0.72f)) {
                return Int.MIN_VALUE
            }
            val t = text?.trim().orEmpty()
            val d = desc?.trim().orEmpty()
            val ctxLabel = cardContextLabel.trim()
            val combinedText = "$t $d $ctxLabel".trim()
            val aliases = (listOf(targetLabel) + targetAliases)
                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                .distinctBy { it.lowercase() }
            val labelMatch = aliases.isNotEmpty() &&
                aliases.any { alias -> combinedText.contains(alias, ignoreCase = true) }

            // Reject excluded apps (e.g. JETTA Connect itself) so Recents never splits JETTA Connect
            // instead of the just-opened primary app when One UI centers the previous task card.
            if (!labelMatch && excludedLabels.any { ex ->
                    val cleanEx = ex.trim()
                    cleanEx.isNotEmpty() && combinedText.contains(cleanEx, ignoreCase = true)
                }
            ) {
                return Int.MIN_VALUE
            }
            if (!iconIdMatch && !labelMatch) return Int.MIN_VALUE

            var score = 0
            if (labelMatch) score += 1000
            if (iconIdMatch) score += 500
            if (!labelMatch && ctxLabel.isNotEmpty() && aliases.isNotEmpty()) {
                score -= 300
            }
            val distNorm = kotlin.math.abs(centerX - safeW / 2f) / safeW.toFloat()
            score += (200f * (1f - distNorm.coerceIn(0f, 1f))).toInt()
            return score
        }

        internal fun isDockedSplitWindowBounds(
            bounds: Rect,
            screenWidth: Int,
            screenHeight: Int
        ): Boolean {
            if (screenWidth <= 0 || screenHeight <= 0) return false
            val wFrac = bounds.width().toFloat() / screenWidth.toFloat()
            val hFrac = bounds.height().toFloat() / screenHeight.toFloat()
            val landscapeSplit = hFrac >= 0.78f && wFrac in 0.25f..0.75f
            val portraitSplit = wFrac >= 0.78f && hFrac in 0.25f..0.75f
            return landscapeSplit || portraitSplit
        }

        internal fun isSingleAppSelectorLabel(raw: String?): Boolean {
            val text = raw?.trim()?.lowercase().orEmpty()
            if (text.isEmpty()) return false
            return text == "одно приложение" ||
                text == "a single app" ||
                text == "single app" ||
                text.contains("одно приложение") ||
                text.contains("одним приложением") ||
                text.contains("single app")
        }

        internal fun isEntireScreenOptionLabel(raw: String?): Boolean {
            val text = raw?.trim()?.lowercase().orEmpty()
            if (text.isEmpty()) return false
            return text == "весь экран" ||
                text == "entire screen" ||
                text == "share entire screen" ||
                text.contains("весь экран") ||
                text.contains("всем экраном") ||
                text.contains("entire screen")
        }

        internal fun isPositiveConfirmButtonLabel(raw: String?): Boolean {
            val text = raw?.trim()?.lowercase().orEmpty()
            if (text.isEmpty()) return false
            return text == "начать" ||
                text == "начать сейчас" ||
                text == "разрешить" ||
                text == "start now" ||
                text == "start" ||
                text == "allow" ||
                text == "share screen" ||
                text == "начать запись" ||
                text == "начать трансляцию"
        }

        @Volatile
        var instance: CarLifeAccessibilityService? = null
            private set

        private val _isServiceEnabled = MutableStateFlow(false)
        val isServiceEnabled: StateFlow<Boolean> = _isServiceEnabled.asStateFlow()

        private val _isYouTubeForegroundActive = MutableStateFlow(false)
        val isYouTubeForegroundActive: StateFlow<Boolean> = _isYouTubeForegroundActive.asStateFlow()

        private val _currentForegroundPackageFlow = MutableStateFlow<String?>(null)
        val currentForegroundPackageFlow: StateFlow<String?> = _currentForegroundPackageFlow.asStateFlow()

        private val _isMediaProjectionDialogOpen = MutableStateFlow(false)
        val isMediaProjectionDialogOpen: StateFlow<Boolean> = _isMediaProjectionDialogOpen.asStateFlow()

        private val YOUTUBE_PACKAGES = setOf(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.kids",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "com.vanced.android.youtube"
        )

        fun isYouTubePackage(packageName: String?): Boolean {
            val pkg = packageName?.trim()?.lowercase().orEmpty()
            if (pkg.isEmpty()) return false
            if (pkg in YOUTUBE_PACKAGES) return true
            return pkg.contains("youtube") && !pkg.contains("music")
        }

        internal fun isTransientSystemWindowPackage(packageName: String?): Boolean {
            val pkg = packageName?.trim()?.lowercase().orEmpty()
            if (pkg.isEmpty()) return true
            return pkg == "com.android.systemui" ||
                pkg == "com.google.android.permissioncontroller" ||
                pkg == "com.android.packageinstaller" ||
                pkg == "com.samsung.android.app.cocktailbarservice" ||
                pkg == "com.samsung.android.app.appsedge" ||
                pkg == "com.samsung.android.app.taskbar" ||
                pkg == "com.samsung.android.app.smartcapture" ||
                pkg.contains("cocktailbarservice") ||
                pkg.contains("appsedge") ||
                pkg.contains("inputmethod") ||
                pkg.contains("honeyboard") ||
                pkg.contains("gboard") ||
                pkg.contains("swiftkey") ||
                pkg.contains("keyboard")
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }

        fun isEnabledInSettings(context: Context): Boolean {
            if (_isServiceEnabled.value || instance != null) return true
            val pkg = context.packageName
            val expected = ComponentName(pkg, CarLifeAccessibilityService::class.java.name)
            val enabledRaw = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull().orEmpty()
            return enabledRaw.contains(expected.flattenToString(), ignoreCase = true) ||
                enabledRaw.contains(expected.flattenToShortString(), ignoreCase = true) ||
                enabledRaw.contains(CarLifeAccessibilityService::class.java.simpleName, ignoreCase = true)
        }

        /**
         * Reads the real physical smartphone screen bounds reflecting the live portrait/landscape
         * orientation via `WindowManager.currentWindowMetrics.bounds` cross-checked against
         * `DisplayManager.getDisplay(DEFAULT_DISPLAY)` rotation (prevents stale ApplicationContext bounds
         * after background rotation on Android 14–16).
         */
        fun computePhysicalScreenSize(context: Context): Pair<Int, Int> {
            val dmService = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val defaultDisplay = runCatching { dmService?.getDisplay(Display.DEFAULT_DISPLAY) }.getOrNull()
            val rotation = runCatching { defaultDisplay?.rotation }.getOrNull()

            var rawW = 0
            var rawH = 0

            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    rawW = bounds.width()
                    rawH = bounds.height()
                }
            }
            if ((rawW <= 0 || rawH <= 0) && defaultDisplay != null) {
                @Suppress("DEPRECATION")
                val metrics = DisplayMetrics().also { runCatching { defaultDisplay.getRealMetrics(it) } }
                if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                    rawW = metrics.widthPixels
                    rawH = metrics.heightPixels
                }
            }
            if (rawW <= 0 || rawH <= 0) {
                val dm = context.resources.displayMetrics
                rawW = dm.widthPixels.coerceAtLeast(1)
                rawH = dm.heightPixels.coerceAtLeast(1)
            }

            // Cross-check with live Display rotation so background rotation never leaves swapped W/H
            if (rotation != null && rawW != rawH) {
                val isRotatedLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
                val isRotatedPortrait = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
                if (isRotatedLandscape && rawW < rawH) {
                    return rawH to rawW
                }
                if (isRotatedPortrait && rawW > rawH) {
                    return rawH to rawW
                }
            }
            return rawW to rawH
        }

        /**
         * Detailed Head Unit (`1280×720`, `800×480`, `1024×800`, etc.) -> physical smartphone screen mapping
         * that also reports whether the touch landed inside the active projected area (excluding pillarbox/letterbox
         * black bars) and guards horizontal edge taps against accidentally triggering Samsung One UI back-swipe gestures.
         *
         * - When [isFullScreenStretched] is `true` and the smartphone is in landscape (`screenWidth >= screenHeight`),
         *   the video stream fills 100% of the Head Unit screen (`FullScreenMirrorGlScaler` strips top/bottom letterbox bars),
         *   so `0..huWidth` and `0..huHeight` map directly onto `0..screenWidth` and `0..screenHeight` with zero black-bar offset.
         * - When [isFullScreenStretched] is `false` (or the phone is in portrait orientation), letterbox/pillarbox margins
         *   are computed against [captureWidth] × [captureHeight].
         */
        fun mapHuTouchToPhysicalScreenDetailed(
            rawX: Int,
            rawY: Int,
            huWidth: Float = 1280f,
            huHeight: Float = 720f,
            screenWidth: Int,
            screenHeight: Int,
            applyEdgeGuard: Boolean = true,
            captureWidth: Float = huWidth,
            captureHeight: Float = huHeight,
            isFullScreenStretched: Boolean = false,
            isCenterCrop1to1: Boolean = false
        ): MappedPhysicalTouch {
            val safeHuW = huWidth.coerceAtLeast(1f)
            val safeHuH = huHeight.coerceAtLeast(1f)
            val safeCaptureW = captureWidth.takeIf { it > 0f } ?: safeHuW
            val safeCaptureH = captureHeight.takeIf { it > 0f } ?: safeHuH
            val safeScreenW = screenWidth.coerceAtLeast(1).toFloat()
            val safeScreenH = screenHeight.coerceAtLeast(1).toFloat()
            val isLandscape = screenWidth >= screenHeight

            val maxX = (safeScreenW - 1f).coerceAtLeast(0f)
            val maxY = (safeScreenH - 1f).coerceAtLeast(0f)

            if (isCenterCrop1to1 && isLandscape) {
                val fitScale = minOf(safeCaptureW / safeScreenW, safeCaptureH / safeScreenH)
                val drawnW = (safeScreenW * fitScale).coerceAtLeast(1f)
                val drawnH = (safeScreenH * fitScale).coerceAtLeast(1f)
                val offsetX = (safeCaptureW - drawnW) / 2f
                val offsetY = (safeCaptureH - drawnH) / 2f

                val uniformSpan = minOf(drawnW / safeCaptureW, drawnH / safeCaptureH).coerceIn(0.1f, 1f)
                val cropW = safeCaptureW * uniformSpan
                val cropH = safeCaptureH * uniformSpan
                val cropLeft = (safeCaptureW - cropW) / 2f
                val cropTop = (safeCaptureH - cropH) / 2f

                val huNormX = (rawX.toFloat() / safeHuW).coerceIn(0f, 1f)
                val huNormY = (rawY.toFloat() / safeHuH).coerceIn(0f, 1f)
                val texX = cropLeft + huNormX * cropW
                val texY = cropTop + huNormY * cropH

                val normX = ((texX - offsetX) / drawnW).coerceIn(0f, 1f)
                val normY = ((texY - offsetY) / drawnH).coerceIn(0f, 1f)

                var physX = (normX * safeScreenW).coerceIn(0f, maxX)
                val physY = (normY * safeScreenH).coerceIn(0f, maxY)
                if (applyEdgeGuard && safeScreenW > EDGE_BACK_GUARD_PX * 4f) {
                    physX = physX.coerceIn(EDGE_BACK_GUARD_PX, maxX - EDGE_BACK_GUARD_PX)
                }
                return MappedPhysicalTouch(
                    x = physX,
                    y = physY,
                    isInsideActiveArea = true,
                    isLandscape = screenWidth > screenHeight,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            }

            if (isFullScreenStretched && isLandscape) {
                val normX = (rawX.toFloat() / safeHuW).coerceIn(0f, 1f)
                val normY = (rawY.toFloat() / safeHuH).coerceIn(0f, 1f)
                var physX = (normX * safeScreenW).coerceIn(0f, maxX)
                val physY = (normY * safeScreenH).coerceIn(0f, maxY)
                if (applyEdgeGuard && safeScreenW > EDGE_BACK_GUARD_PX * 4f) {
                    physX = physX.coerceIn(EDGE_BACK_GUARD_PX, maxX - EDGE_BACK_GUARD_PX)
                }
                return MappedPhysicalTouch(
                    x = physX,
                    y = physY,
                    isInsideActiveArea = true,
                    isLandscape = screenWidth > screenHeight,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            }

            // Convert raw Head Unit coordinates into the actual VirtualDisplay capture coordinate space.
            // When captureWidth == huWidth and captureHeight == huHeight (e.g. 1280x720), captureX == rawX and captureY == rawY.
            val captureX = rawX.toFloat() * (safeCaptureW / safeHuW)
            val captureY = rawY.toFloat() * (safeCaptureH / safeHuH)

            // MediaProjection AUTO_MIRROR fits the phone screen inside safeCaptureW x safeCaptureH preserving aspect ratio.
            val scale = minOf(safeCaptureW / safeScreenW, safeCaptureH / safeScreenH)
            val drawnW = (safeScreenW * scale).coerceAtLeast(1f)
            val drawnH = (safeScreenH * scale).coerceAtLeast(1f)
            val offsetX = (safeCaptureW - drawnW) / 2f
            val offsetY = (safeCaptureH - drawnH) / 2f

            // Allow a small 6 px forgiveness band around the active image border while rejecting deep black bars
            val borderTolerancePx = 6f
            val isInsideX = captureX >= (offsetX - borderTolerancePx) &&
                captureX <= (offsetX + drawnW + borderTolerancePx)
            val isInsideY = captureY >= (offsetY - borderTolerancePx) &&
                captureY <= (offsetY + drawnH + borderTolerancePx)
            val isInsideActiveArea = isInsideX && isInsideY

            val normX = ((captureX - offsetX) / drawnW).coerceIn(0f, 1f)
            val normY = ((captureY - offsetY) / drawnH).coerceIn(0f, 1f)

            var physX = (normX * safeScreenW).coerceIn(0f, maxX)
            val physY = (normY * safeScreenH).coerceIn(0f, maxY)

            if (applyEdgeGuard && safeScreenW > EDGE_BACK_GUARD_PX * 4f) {
                physX = physX.coerceIn(EDGE_BACK_GUARD_PX, maxX - EDGE_BACK_GUARD_PX)
            }

            return MappedPhysicalTouch(
                x = physX,
                y = physY,
                isInsideActiveArea = isInsideActiveArea,
                isLandscape = screenWidth > screenHeight,
                screenWidth = screenWidth,
                screenHeight = screenHeight
            )
        }

        /**
         * Maps Head Unit touch coordinates (`rawX`, `rawY` in `huWidth × huHeight`, default `1280×720`)
         * into real physical smartphone screen coordinates (`screenWidth × screenHeight`), accounting
         * for current orientation (landscape / portrait) and Android `MediaProjection` aspect-preserving
         * centering (letterbox/pillarbox) inside the capture surface.
         */
        fun mapHuTouchToPhysicalScreen(
            rawX: Int,
            rawY: Int,
            huWidth: Float = 1280f,
            huHeight: Float = 720f,
            screenWidth: Int,
            screenHeight: Int,
            captureWidth: Float = huWidth,
            captureHeight: Float = huHeight,
            isFullScreenStretched: Boolean = false
        ): Pair<Float, Float> {
            val mapped = mapHuTouchToPhysicalScreenDetailed(
                rawX = rawX,
                rawY = rawY,
                huWidth = huWidth,
                huHeight = huHeight,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                applyEdgeGuard = false,
                captureWidth = captureWidth,
                captureHeight = captureHeight,
                isFullScreenStretched = isFullScreenStretched
            )
            return mapped.x to mapped.y
        }

        fun computeSwipeDurationMs(
            downTimeMs: Long,
            upTimeMs: Long,
            swipeSpeedFactor: Float = 1.0f
        ): Long {
            val safeFactor = swipeSpeedFactor.coerceIn(
                TouchSensitivityConfig.MIN_SWIPE_SPEED_FACTOR,
                TouchSensitivityConfig.MAX_SWIPE_SPEED_FACTOR
            )
            val rawMs = (upTimeMs - downTimeMs).coerceAtLeast(0L)
            val adjustedMs = (rawMs / safeFactor).toLong()
            return adjustedMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
        }

        fun isShortTapGesture(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            points: List<Pair<Float, Float>>,
            tapSlopPx: Float = 16f
        ): Boolean {
            val slopSq = (tapSlopPx.coerceAtLeast(1f)).let { it * it }
            val endDx = endX - startX
            val endDy = endY - startY
            if (endDx * endDx + endDy * endDy >= slopSq) return false
            for (pt in points) {
                val dx = pt.first - startX
                val dy = pt.second - startY
                if (dx * dx + dy * dy >= slopSq) return false
            }
            return true
        }
    }
}
