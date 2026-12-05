package com.deeplink.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.PointF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drives the browser without needing any view IDs:
 *  - a draggable overlay dot marks where the search bar is
 *  - START taps that spot (through the dot), grabs the focused input node,
 *    types each query character by character and submits
 * All timing/state decisions come from the Rust engine.
 */
class AutoSearchService : AccessibilityService() {

    companion object {
        const val ACTION_SHOW_OVERLAY = "com.deeplink.automation.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.deeplink.automation.HIDE_OVERLAY"
        const val ACTION_START = "com.deeplink.automation.START"
        const val ACTION_STOP = "com.deeplink.automation.STOP"

        private const val DOT_SIZE_DP = 56
        private const val PREFS = "config"
        private const val TAG = "DeeplinkService"
    }

    private var scope: CoroutineScope? = null
    private var engine: Engine? = null
    private var field: AccessibilityNodeInfo? = null
    private var lastContentChangeAt = 0L
    private var totalQueries = 0
    private var doneQueries = 0

    private var wm: WindowManager? = null
    private var dotView: View? = null
    private var dotParams: WindowManager.LayoutParams? = null
    private var controlView: View? = null
    private var controlLabel: TextView? = null
    private var progressBar: ProgressBar? = null
    private var controlParams: WindowManager.LayoutParams? = null

    private val main = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                lastContentChangeAt = System.currentTimeMillis()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "onAccessibilityEvent failed", t)
        }
    }

    override fun onInterrupt() = stopEngine()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_SHOW_OVERLAY -> showOverlay()
                ACTION_HIDE_OVERLAY -> hideOverlay()
                ACTION_START -> startRun()
                ACTION_STOP -> stopEngine()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "onStartCommand failed: ${intent?.action}", t)
            main.post {
                showAppToast("Command failed: ${t.message ?: t.javaClass.simpleName}")
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { stopEngine() } catch (t: Throwable) { Log.w(TAG, "stopEngine on destroy", t) }
        try { hideOverlay() } catch (t: Throwable) { Log.w(TAG, "hideOverlay on destroy", t) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- overlay

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun overlayParams(w: Int, h: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    private fun showOverlay() {
        if (dotView != null) return
        val metrics = resources.displayMetrics
        val size = dp(DOT_SIZE_DP)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        this.wm = wm

        val dot = View(this).apply {
            background = ContextCompat.getDrawable(this@AutoSearchService, R.drawable.dot_bg)
            alpha = 0.85f
        }
        val dotP = overlayParams(size, size).apply {
            x = prefs.getInt("dot_x", (metrics.widthPixels - size) / 2)
            y = prefs.getInt("dot_y", metrics.heightPixels / 3)
        }

        val running = engine != null
        val label = TextView(this).apply {
            text = if (running) "STOP" else "START"
            gravity = Gravity.CENTER
            setTextColor(if (running) 0xFFF87171.toInt() else 0xFF22D3EE.toInt())
            textSize = 13f
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = if (running) View.VISIBLE else View.GONE
            progressTintList = ColorStateList.valueOf(0xFF22D3EE.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(5)
            ).apply { topMargin = dp(4) }
        }
        val control = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = ContextCompat.getDrawable(
                this@AutoSearchService,
                if (running) R.drawable.control_bg_stop else R.drawable.control_bg
            )
            setOnClickListener { if (engine != null) stopEngine() else startRun() }
            addView(label, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(bar)
        }
        val cw = dp(112)
        val ch = dp(56)
        val ctrlP = overlayParams(cw, ch).apply {
            x = (dotP.x + size + dp(8)).coerceAtMost(metrics.widthPixels - cw)
            y = dotP.y
        }

        // Drag the dot; the control button follows along.
        var downX = 0f
        var downY = 0f
        var origX = 0
        var origY = 0
        dot.setOnTouchListener { _, ev ->
            try {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        downY = ev.rawY
                        origX = dotP.x
                        origY = dotP.y
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        dotP.x = (origX + ev.rawX - downX).toInt()
                            .coerceIn(0, metrics.widthPixels - size)
                        dotP.y = (origY + ev.rawY - downY).toInt()
                            .coerceIn(0, metrics.heightPixels - size)
                        ctrlP.x = (dotP.x + size + dp(8)).coerceAtMost(metrics.widthPixels - cw)
                        ctrlP.y = dotP.y
                        wm.updateViewLayout(dot, dotP)
                        wm.updateViewLayout(control, ctrlP)
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        prefs.edit().putInt("dot_x", dotP.x).putInt("dot_y", dotP.y).apply()
                        true
                    }

                    else -> false
                }
            } catch (t: Throwable) {
                Log.w(TAG, "overlay touch failed", t)
                true
            }
        }

        dotView = dot
        dotParams = dotP
        controlView = control
        controlLabel = label
        progressBar = bar
        controlParams = ctrlP
        try {
            wm.addView(dot, dotP)
            wm.addView(control, ctrlP)
        } catch (t: Throwable) {
            Log.e(TAG, "addView failed", t)
            dotView = null
            dotParams = null
            controlView = null
            controlLabel = null
            progressBar = null
            controlParams = null
            this.wm = null
            main.post {
                showAppToast("Overlay failed: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    private fun hideOverlay() {
        try {
            dotView?.let { wm?.removeView(it) }
            controlView?.let { wm?.removeView(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "removeView failed", t)
        }
        dotView = null
        dotParams = null
        controlView = null
        controlLabel = null
        progressBar = null
        controlParams = null
        wm = null
    }

    private fun setControlText(t: String) = setControlLabel(t, t != "START")

    private fun setControlLabel(text: String, running: Boolean) {
        main.post {
            controlLabel?.text = text
            controlLabel?.setTextColor(
                if (running) 0xFFF87171.toInt() else 0xFF22D3EE.toInt()
            )
            controlView?.setBackgroundResource(
                if (running) R.drawable.control_bg_stop else R.drawable.control_bg
            )
            progressBar?.visibility = if (running) View.VISIBLE else View.GONE
        }
    }

    /** Shows "done / total" as a percentage on the floating control. */
    private fun updateProgress() {
        val pct = if (totalQueries == 0) {
            100
        } else {
            (doneQueries * 100 / totalQueries).coerceIn(0, 100)
        }
        Log.d(TAG, "progress: $pct% ($doneQueries/$totalQueries)")
        setControlLabel("$pct% ($doneQueries/$totalQueries)", true)
        main.post { progressBar?.progress = pct }
    }

    // ----------------------------------------------------------------- engine

    private fun startRun() {
        stopEngine()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val queries = prefs.getString("queries", "")
            ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toList()
            ?: emptyList()
        if (queries.isEmpty()) {
            showAppToast("No queries configured", Toast.LENGTH_SHORT)
            return
        }
        val cfg = SearchConfig(
            typingMinMs = prefs.getInt("typeMin", 60).toUInt(),
            typingMaxMs = prefs.getInt("typeMax", 180).toUInt(),
            betweenMinMs = prefs.getInt("betweenMin", 4000).toUInt(),
            betweenMaxMs = prefs.getInt("betweenMax", 9000).toUInt(),
        )
        val e = try {
            Engine(cfg, queries)
        } catch (t: Throwable) {
            showAppToast("Could not start engine: ${t.message ?: t.javaClass.simpleName}")
            return
        }
        engine = e
        field = null
        totalQueries = queries.size
        doneQueries = 0
        val sc = CoroutineScope(Dispatchers.Default + Job())
        scope = sc
        sc.launch { runLoop() }
        updateProgress()
    }

    private fun stopEngine() {
        scope?.cancel()
        scope = null
        engine = null
        field = null
        totalQueries = 0
        doneQueries = 0
        setControlText("START")
    }

    private suspend fun runLoop() {
        try {
            val e = engine ?: return
            var pending: Step? = null
            var noFieldCount = 0
            while (scope?.isActive == true) {
                // Hold the step until it actually succeeded — nextStep() advances
                // the Rust state machine, so we must not call it again on failure.
                val step = pending ?: e.nextStep()
                pending = null
                when (step) {
                    is Step.TypeChar -> {
                        var f = field
                        if (f == null) {
                            f = focusSearchField()
                            if (f == null) {
                                noFieldCount++
                                if (noFieldCount == 3) {
                                    main.post {
                                        showAppToast(
                                            "No search field found — drag the dot onto the search bar"
                                        )
                                    }
                                }
                                delay(500)
                                pending = step
                                continue
                            }
                            field = f
                        }
                        noFieldCount = 0
                        if (!setText(f, step.prefix)) {
                            field = null
                            delay(300)
                            pending = step
                            continue
                        }
                        delay(step.delayMs.toLong())
                    }

                    Step.Submit -> {
                        field?.let { submit(it) }
                        field = null
                        lastContentChangeAt = 0L
                        doneQueries++
                        updateProgress()
                    }

                    is Step.WaitForResults -> {
                        waitForResults(step.timeoutMs)
                        field = null
                    }

                    is Step.Wait -> delay(step.ms.toLong())

                    Step.Done -> {
                        doneQueries = totalQueries
                        updateProgress()
                        main.post {
                            showAppToast("Done — $totalQueries searches", Toast.LENGTH_SHORT)
                            startActivity(Intent(this@AutoSearchService, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            })
                        }
                        delay(500) // let 100% show before the control resets
                        stopEngine()
                        return
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "run loop stopped", t)
            main.post {
                showAppToast("Automation stopped: ${t.message ?: t.javaClass.simpleName}")
            }
            stopEngine()
        }
    }

    /** Waits until content changes have settled (or the timeout hits). */
    private suspend fun waitForResults(timeoutMs: UInt) {
        val deadline = System.currentTimeMillis() + timeoutMs.toLong()
        while (System.currentTimeMillis() < deadline) {
            val now = System.currentTimeMillis()
            if (lastContentChangeAt in 1 until now - 700) return
            delay(300)
        }
    }

    // ------------------------------------------------------------- field work

    /** Screen-space center of the draggable dot. */
    private fun dotCenter(): PointF {
        val metrics = resources.displayMetrics
        val size = dp(DOT_SIZE_DP)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val x = prefs.getInt("dot_x", (metrics.widthPixels - size) / 2)
        val y = prefs.getInt("dot_y", metrics.heightPixels / 3)
        return PointF(x + size / 2f, y + size / 2f)
    }

    /**
     * Taps the dot location to focus the search bar, then returns an editable
     * node. Chromium's omnibox (Chrome/Brave) is a real EditText that takes
     * FOCUS_INPUT, but hybrid apps such as the Bing app draw a custom search
     * box that never takes input focus — those are found by scanning the
     * active window for a node that accepts ACTION_SET_TEXT.
     */
    private suspend fun focusSearchField(): AccessibilityNodeInfo? {
        val c = dotCenter()
        tapThroughDot(c.x, c.y)
        val deadline = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < deadline) {
            findInputFocus()?.let { focused ->
                if (isTextInput(focused)) {
                    Log.d(TAG, "field via input focus: ${focused.className}")
                    return focused
                }
            }
            findEditableInput(c)?.let {
                Log.d(TAG, "field via tree scan: ${it.className}")
                return it
            }
            delay(150)
        }
        return findEditableInput(c)
    }

    private fun findInputFocus(): AccessibilityNodeInfo? = try {
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    } catch (t: Throwable) {
        Log.w(TAG, "findFocus failed", t)
        null
    }

    /** Nodes that can receive text via accessibility actions. */
    private fun isTextInput(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return node.isEditable ||
            (node.actions and AccessibilityNodeInfo.ACTION_SET_TEXT) != 0 ||
            cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AutoCompleteTextView", ignoreCase = true)
    }

    private fun searchLabel(node: AccessibilityNodeInfo): String = buildString {
        append(node.contentDescription ?: "")
        append(' ')
        append(node.text ?: "")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            append(' ').append(node.hintText ?: "")
        }
    }

    private fun looksLikeSearch(node: AccessibilityNodeInfo): Boolean {
        val label = searchLabel(node).lowercase()
        return listOf("search", "bing", "address", "url", "web", "query")
            .any { label.contains(it) }
    }

    /**
     * Finds an editable node in the active window. Prefers one under the
     * tapped point, then one labelled like a search field, then any editable
     * node — so a custom-drawn search box works too.
     */
    private fun findEditableInput(point: PointF): AccessibilityNodeInfo? {
        val root = try { rootInActiveWindow } catch (t: Throwable) {
            Log.w(TAG, "field lookup failed", t)
            null
        } ?: return null

        var underPoint: AccessibilityNodeInfo? = null
        var labelled: AccessibilityNodeInfo? = null
        var any: AccessibilityNodeInfo? = null
        val bounds = Rect()

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 25 || underPoint != null) return
            if (isTextInput(node)) {
                if (any == null) any = node
                if (labelled == null && looksLikeSearch(node)) labelled = node
                try {
                    node.getBoundsInScreen(bounds)
                    if (point.x >= bounds.left && point.x <= bounds.right &&
                        point.y >= bounds.top && point.y <= bounds.bottom
                    ) {
                        underPoint = node
                        return
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "bounds lookup failed", t)
                }
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }

        visit(root, 0)
        return underPoint ?: labelled ?: any
    }

    /**
     * Injects a tap, briefly making the dot window touch-transparent.
     *
     * The overlay views may only be touched by the thread that created them
     * (the main thread), so the WindowManager updates are marshalled there.
     */
    private suspend fun tapThroughDot(x: Float, y: Float) {
        val oldFlags = withContext(Dispatchers.Main) {
            val dot = dotView
            val p = dotParams
            val w = wm
            if (dot == null || p == null || w == null) {
                null
            } else {
                val old = p.flags
                p.flags = old or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                w.updateViewLayout(dot, p)
                old
            }
        }
        // Give WindowManager a beat to apply the touch-transparency change.
        if (oldFlags != null) delay(120)

        val dispatched = clickAt(x, y)
        if (!dispatched) {
            Log.w(TAG, "Gesture dispatch failed — accessibility gestures may be disabled")
            main.post {
                showAppToast("Tap failed: toggle DeepLink accessibility OFF then ON again")
            }
        }

        if (oldFlags != null) {
            delay(250) // let the stroke finish before the dot grabs touches again
            withContext(Dispatchers.Main) {
                val dot = dotView
                val p = dotParams
                val w = wm
                if (dot != null && p != null && w != null) {
                    p.flags = oldFlags
                    w.updateViewLayout(dot, p)
                }
            }
        }
    }

    /** Injects a tap. Runs on the main thread — some OEM builds reject it otherwise. */
    private suspend fun clickAt(x: Float, y: Float): Boolean = withContext(Dispatchers.Main) {
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 100)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val result = dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.d(TAG, "tap completed")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "tap cancelled")
                    }
                },
                main
            )
            Log.d(TAG, "tap dispatched=$result at $x,$y")
            result
        } catch (t: Throwable) {
            Log.e(TAG, "tap failed", t)
            false
        }
    }

    /** Types by replacing the field value with a growing prefix. */
    private fun setText(field: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text
                )
            }
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (t: Throwable) {
            Log.w(TAG, "set text failed", t)
            false
        }
    }

    private fun submit(field: AccessibilityNodeInfo) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
                if (field.performAction(imeEnter.id, null)) {
                    Log.d(TAG, "submit via IME_ENTER")
                    return
                }
            }
            // Fallback: click a search action. Custom UIs often expose the
            // button only through a content-description, not visible text.
            val root = rootInActiveWindow ?: return
            fun findAction(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
                if (node == null || depth > 25) return null
                if (node.isClickable && !isTextInput(node)) {
                    val label = searchLabel(node).lowercase()
                    if (listOf("search", "go", "submit", "enter")
                        .any { label.contains(it) }
                    ) return node
                }
                for (i in 0 until node.childCount) {
                    findAction(node.getChild(i), depth + 1)?.let { return it }
                }
                return null
            }
            val button = findAction(root, 0)
            if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.d(TAG, "submit via click: ${button.contentDescription ?: button.text}")
            } else {
                Log.w(TAG, "submit: no search action found")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "submit failed", t)
        }
    }
}