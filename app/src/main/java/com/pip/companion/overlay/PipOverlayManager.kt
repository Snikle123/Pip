package com.pip.companion.overlay

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.pip.companion.R
import com.pip.companion.model.BubbleState
import com.pip.companion.model.ChatMessage
import com.pip.companion.model.PointerSpot
import com.pip.companion.model.effectivePointers
import kotlin.math.abs

class PipOverlayManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onAskSubmitted: (String) -> Unit,
    private val onMicClicked: () -> Unit,
    private val onToggleVoice: () -> Unit,
    private val onToggleWalkthrough: () -> Unit,
    private val onResetChat: () -> Unit,
    private val onGameOverride: (String) -> Unit,
    private val onPositionChanged: (bucket: String, x: Int, y: Int) -> Unit,
    private val onReplayPointers: (List<PointerSpot>) -> Unit,
    private val onRepeatReply: (ChatMessage) -> Unit,
    private val onCardClosed: () -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private var bubbleView: FrameLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleRingDrawable: GradientDrawable? = null
    private var pulseAnimator: ValueAnimator? = null

    private var cardView: FrameLayout? = null
    private var cardColumn: LinearLayout? = null
    private var cardBgDrawable: GradientDrawable? = null
    private var cardBorderAnimator: ValueAnimator? = null
    private var thinkingRowAnimator: ValueAnimator? = null
    private var thinkingDotsRunnable: Runnable? = null
    private var cardParams: WindowManager.LayoutParams? = null
    private var cardLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var titleTextView: TextView? = null
    private var gameEditRow: LinearLayout? = null
    private var gameEditInput: EditText? = null
    private var modePillView: TextView? = null
    private var voiceToggleView: TextView? = null
    private var statusBannerView: TextView? = null
    private var messagesContainer: LinearLayout? = null
    private var messagesScroll: ScrollView? = null
    private var promptInput: EditText? = null
    private var micButton: TextView? = null

    private val pointerHostViews = mutableListOf<FrameLayout>()
    private val pointerPulseAnimators = mutableListOf<ValueAnimator>()
    private var isPeekingForPointer = false
    private var restoreCardAfterPointer = true
    private var onPointerFinishedCallback: (() -> Unit)? = null
    private val pointerDismissRunnable = Runnable {
        removePointerNow()
    }

    private var currentState: BubbleState = BubbleState.IDLE
    private var currentGameTitle: String? = null
    private var currentVoiceEnabled: Boolean = true
    private var currentWalkthroughMode: Boolean = false
    private var lastMessages: List<ChatMessage> = emptyList()
    private var isBubbleShown = false
    private var isCardShown = false
    private var lastImeOpenState = false

    private val dimRunnable = Runnable {
        if (currentState == BubbleState.IDLE && !isCardShown) {
            bubbleView?.animate()?.alpha(0.38f)?.setDuration(400L)?.start()
        }
    }

    private fun makeCircularMascotView(): ImageView = ImageView(context).apply {
        setImageResource(R.drawable.pip_mascot)
        scaleType = ImageView.ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        clipToOutline = true
    }

    fun currentOrientationBucket(): String {
        val bounds = windowManager.currentWindowMetrics.bounds
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val ratio = maxOf(w, h) / minOf(w, h).coerceAtLeast(1f)
        return when {
            ratio < 1.32f -> "unfolded"
            w > h -> "landscape"
            else -> "portrait"
        }
    }

    fun showBubble(savedPosition: Pair<Int, Int>?) {
        runOnMain {
            if (isBubbleShown) {
                savedPosition?.let { moveBubbleTo(it.first, it.second) }
                return@runOnMain
            }

            val bounds = windowManager.currentWindowMetrics.bounds
            val size = dp(56)
            val defaultX = bounds.width() - size - dp(12)
            val defaultY = dp(142)
            val startX = (savedPosition?.first ?: defaultX).coerceIn(0, (bounds.width() - size).coerceAtLeast(0))
            val startY = (savedPosition?.second ?: defaultY).coerceIn(0, (bounds.height() - size).coerceAtLeast(0))

            val ring = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6161D2F"))
                setStroke(dp(3), Color.parseColor("#38BDF8"))
            }
            bubbleRingDrawable = ring

            val mascot = makeCircularMascotView()
            val pad = dp(3)
            val container = FrameLayout(context).apply {
                background = ring
                elevation = dp(6).toFloat()
                setPadding(pad, pad, pad, pad)
                addView(
                    mascot,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            val params = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = startX
                y = startY
            }

            setupBubbleTouch(container, params)

            try {
                windowManager.addView(container, params)
                bubbleView = container
                bubbleParams = params
                isBubbleShown = true
                updateBubbleVisuals()
                scheduleAutoDim()
            } catch (_: Throwable) {
            }
        }
    }

    fun hideBubble() {
        runOnMain {
            closeCardNow(notify = false)
            removePointerNow()
            mainHandler.removeCallbacks(dimRunnable)
            pulseAnimator?.cancel()
            bubbleView?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Throwable) {
                }
            }
            bubbleView = null
            bubbleParams = null
            isBubbleShown = false
        }
    }

    fun applySavedPosition(savedPosition: Pair<Int, Int>?) {
        runOnMain {
            val params = bubbleParams ?: return@runOnMain
            val view = bubbleView ?: return@runOnMain
            val bounds = windowManager.currentWindowMetrics.bounds
            val size = params.width
            val x = (savedPosition?.first ?: (bounds.width() - size - dp(12))).coerceIn(0, (bounds.width() - size).coerceAtLeast(0))
            val y = (savedPosition?.second ?: dp(142)).coerceIn(0, (bounds.height() - size).coerceAtLeast(0))
            params.x = x
            params.y = y
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun moveBubbleTo(x: Int, y: Int) {
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        val bounds = windowManager.currentWindowMetrics.bounds
        params.x = x.coerceIn(0, (bounds.width() - params.width).coerceAtLeast(0))
        params.y = y.coerceIn(0, (bounds.height() - params.height).coerceAtLeast(0))
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    fun setOverlaysVisibleForCapture(visible: Boolean) {
        runOnMain {
            val vis = if (visible) View.VISIBLE else View.INVISIBLE
            bubbleView?.visibility = vis
            if (!isPeekingForPointer) {
                cardView?.visibility = vis
            }
        }
    }

    private fun setCardPeekHidden(hidden: Boolean) {
        val view = cardView ?: return
        val params = cardParams ?: return
        if (hidden) {
            view.alpha = 0f
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            view.alpha = 1f
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    fun openCard(messages: List<ChatMessage>, gameTitle: String?, voiceEnabled: Boolean, walkthroughMode: Boolean) {
        runOnMain {
            currentGameTitle = gameTitle
            currentVoiceEnabled = voiceEnabled
            currentWalkthroughMode = walkthroughMode
            lastMessages = messages.toList()

            if (isCardShown) {
                if (isPeekingForPointer) {
                    restoreCardAfterPointer = true
                    removePointerNow()
                }
                setCardPeekHidden(false)
                refreshCardHeader()
                renderMessagesNow(lastMessages)
                return@runOnMain
            }

            wakeBubble()
            val bounds = windowManager.currentWindowMetrics.bounds
            val cardWidth = minOf((bounds.width() * 0.92f).toInt(), dp(450))
            val defaultHeight = minOf((bounds.height() * 0.56f).toInt(), dp(440))

            val root = FrameLayout(context)
            val cardBg = GradientDrawable().apply {
                setColor(Color.parseColor("#F2141B2D"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            cardBgDrawable = cardBg

            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            cardColumn = column

            // Header Row with Pip Mascot Avatar
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val headerMascot = makeCircularMascotView()
            val title = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { toggleGameEditRow() }
            }
            titleTextView = title

            val editTitleBtn = makeHeaderPill("✎").apply {
                setOnClickListener { toggleGameEditRow() }
            }

            val modePill = makeHeaderPill("").apply {
                setOnClickListener { onToggleWalkthrough() }
            }
            modePillView = modePill

            val voiceBtn = makeHeaderPill("").apply {
                setOnClickListener { onToggleVoice() }
            }
            voiceToggleView = voiceBtn

            val resetBtn = makeHeaderPill("↺").apply {
                setOnClickListener { onResetChat() }
            }

            val closeBtn = makeHeaderPill("✕").apply {
                setOnClickListener { closeCardNow(notify = true) }
            }

            headerRow.addView(
                headerMascot,
                LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    marginEnd = dp(8)
                }
            )
            headerRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            headerRow.addView(editTitleBtn)
            headerRow.addView(modePill)
            headerRow.addView(voiceBtn)
            headerRow.addView(resetBtn)
            headerRow.addView(closeBtn)
            column.addView(headerRow)

            // Inline manual game title override row
            val editRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(0, dp(8), 0, dp(4))
            }
            val editInput = EditText(context).apply {
                hint = "Set game title manually..."
                setHintTextColor(Color.parseColor("#94A3B8"))
                setTextColor(Color.WHITE)
                textSize = 13f
                isSingleLine = true
                background = makeInputBackground()
                setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            val saveGameBtn = makeActionButton("Save", "#38BDF8", "#0F172A").apply {
                setOnClickListener {
                    val value = editInput.text.toString().trim()
                    if (value.isNotEmpty()) onGameOverride(value)
                    editRow.visibility = View.GONE
                }
            }
            editRow.addView(editInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            editRow.addView(saveGameBtn)
            gameEditRow = editRow
            gameEditInput = editInput
            column.addView(editRow)

            // Live status banner
            val statusView = TextView(context).apply {
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 12f
                visibility = View.GONE
                setPadding(0, dp(6), 0, dp(2))
            }
            statusBannerView = statusView
            column.addView(statusView)

            // Messages Scroll Area
            val msgContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            messagesContainer = msgContainer

            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                addView(msgContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            messagesScroll = scroll
            column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

            // Input Row
            val inputRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }

            val micBtn = makeActionButton("🎤", "#1E293B", "#FFFFFF").apply {
                setOnClickListener { onMicClicked() }
            }
            micButton = micBtn

            val input = EditText(context).apply {
                hint = "Ask Pip anything..."
                setHintTextColor(Color.parseColor("#94A3B8"))
                setTextColor(Color.WHITE)
                textSize = 14f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                maxLines = 2
                background = makeInputBackground()
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEND) {
                        submitPromptText()
                        true
                    } else false
                }
            }
            promptInput = input

            val sendBtn = makeActionButton("Send", "#FBBF24", "#0F172A").apply {
                setOnClickListener { submitPromptText() }
            }

            inputRow.addView(micBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                marginEnd = dp(6)
            })
            inputRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            })
            inputRow.addView(sendBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))
            column.addView(inputRow)

            root.addView(
                column,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            val params = WindowManager.LayoutParams(
                cardWidth,
                defaultHeight,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                x = 0
                y = 0
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

            fun repositionForKeyboard(imeBottomPx: Int, statusTopPx: Int) {
                val curBounds = windowManager.currentWindowMetrics.bounds
                val imeOpen = imeBottomPx > dp(60)
                val targetWidth = minOf((curBounds.width() * 0.92f).toInt(), dp(450))

                if (imeOpen) {
                    val topOffset = maxOf(statusTopPx + dp(2), dp(4))
                    val available = (curBounds.height() - topOffset - imeBottomPx - dp(6)).coerceAtLeast(dp(116))
                    val maxWanted = minOf((curBounds.height() * 0.56f).toInt(), dp(440))
                    val targetHeight = minOf(maxWanted, available)

                    if (params.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL) ||
                        params.y != topOffset ||
                        params.height != targetHeight ||
                        params.width != targetWidth
                    ) {
                        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        params.y = topOffset
                        params.width = targetWidth
                        params.height = targetHeight
                        cardColumn?.setPadding(dp(12), dp(8), dp(12), dp(8))
                        try {
                            windowManager.updateViewLayout(root, params)
                            messagesScroll?.post { messagesScroll?.fullScroll(View.FOCUS_DOWN) }
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    val centerHeight = minOf((curBounds.height() * 0.56f).toInt(), dp(440))
                    if (params.gravity != Gravity.CENTER ||
                        params.y != 0 ||
                        params.height != centerHeight ||
                        params.width != targetWidth ||
                        lastImeOpenState
                    ) {
                        params.gravity = Gravity.CENTER
                        params.x = 0
                        params.y = 0
                        params.width = targetWidth
                        params.height = centerHeight
                        cardColumn?.setPadding(dp(14), dp(12), dp(14), dp(12))
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Throwable) {
                        }
                    }
                }
                lastImeOpenState = imeOpen
            }

            root.setOnApplyWindowInsetsListener { _, insets ->
                val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                val statusTop = insets.getInsets(WindowInsets.Type.statusBars()).top
                repositionForKeyboard(imeBottom, statusTop)
                insets
            }

            val globalListener = ViewTreeObserver.OnGlobalLayoutListener {
                val visibleRect = Rect()
                root.getWindowVisibleDisplayFrame(visibleRect)
                val screenH = windowManager.currentWindowMetrics.bounds.height()
                val inferredIme = if (visibleRect.bottom in 1 until screenH) {
                    (screenH - visibleRect.bottom).coerceAtLeast(0)
                } else {
                    0
                }
                repositionForKeyboard(inferredIme, visibleRect.top)
            }
            root.viewTreeObserver.addOnGlobalLayoutListener(globalListener)
            cardLayoutListener = globalListener

            try {
                windowManager.addView(root, params)
                cardView = root
                cardParams = params
                isCardShown = true
                lastImeOpenState = false
                refreshCardHeader()
                renderMessagesNow(lastMessages)
                updateCardThinkingGlow(currentState == BubbleState.THINKING)
            } catch (_: Throwable) {
            }
        }
    }

    fun closeCard(notify: Boolean = true) {
        runOnMain { closeCardNow(notify) }
    }

    private fun stopThinkingAnimations() {
        thinkingRowAnimator?.cancel()
        thinkingRowAnimator = null
        thinkingDotsRunnable?.let { mainHandler.removeCallbacks(it) }
        thinkingDotsRunnable = null
    }

    private fun closeCardNow(notify: Boolean) {
        val wasOpen = isCardShown
        isPeekingForPointer = false
        onPointerFinishedCallback = null
        cardBorderAnimator?.cancel()
        cardBorderAnimator = null
        stopThinkingAnimations()

        cardView?.let { view ->
            cardLayoutListener?.let { listener ->
                if (view.viewTreeObserver.isAlive) {
                    view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
                }
            }
            try {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(view.windowToken, 0)
            } catch (_: Throwable) {
            }
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        cardView = null
        cardColumn = null
        cardBgDrawable = null
        cardLayoutListener = null
        cardParams = null
        isCardShown = false
        lastImeOpenState = false
        scheduleAutoDim()
        if (notify && wasOpen) onCardClosed()
    }

    fun isCardOpen(): Boolean = isCardShown

    fun isPointerVisible(): Boolean = pointerHostViews.isNotEmpty()

    fun updateState(state: BubbleState, statusMessage: String? = null) {
        runOnMain {
            val prevState = currentState
            currentState = state
            updateBubbleVisuals()
            updateCardThinkingGlow(state == BubbleState.THINKING)

            statusBannerView?.apply {
                if (statusMessage.isNullOrBlank() || state == BubbleState.THINKING) {
                    visibility = View.GONE
                } else {
                    text = statusMessage
                    visibility = View.VISIBLE
                }
            }
            micButton?.text = if (state == BubbleState.LISTENING) "⏹" else "🎤"

            if ((prevState == BubbleState.THINKING) != (state == BubbleState.THINKING)) {
                renderMessagesNow(lastMessages)
            }

            if (state == BubbleState.IDLE) scheduleAutoDim() else wakeBubble()
        }
    }

    fun updateMeta(gameTitle: String?, voiceEnabled: Boolean, walkthroughMode: Boolean) {
        runOnMain {
            currentGameTitle = gameTitle
            currentVoiceEnabled = voiceEnabled
            currentWalkthroughMode = walkthroughMode
            refreshCardHeader()
        }
    }

    fun renderMessages(messages: List<ChatMessage>) {
        runOnMain { renderMessagesNow(messages) }
    }

    private fun renderMessagesNow(messages: List<ChatMessage>) {
        lastMessages = messages.toList()
        val container = messagesContainer ?: return
        stopThinkingAnimations()
        container.removeAllViews()

        if (messages.isEmpty() && currentState != BubbleState.THINKING) {
            val gameLabel = resolvedDisplayTitle().takeIf { it != "Pip" } ?: "your game"
            val intro = TextView(context).apply {
                text = "Ask Pip anything about $gameLabel."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13.5f
                setPadding(dp(4), dp(8), dp(4), dp(4))
            }
            container.addView(intro)
            return
        }

        messages.forEach { msg ->
            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (msg.isUser) Gravity.END else Gravity.START
                setPadding(0, dp(4), 0, dp(4))
            }

            val bubbleBg = GradientDrawable().apply {
                setColor(Color.parseColor(if (msg.isUser) "#1E3A5F" else "#1E293B"))
                cornerRadius = dp(14).toFloat()
            }

            val tv = TextView(context).apply {
                text = msg.text
                setTextColor(Color.WHITE)
                textSize = 13.5f
                background = bubbleBg
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            wrapper.addView(tv)

            if (!msg.isUser) {
                val spots = msg.effectivePointers()

                val primaryRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(4), dp(4), dp(2))
                }

                val repeatChip = TextView(context).apply {
                    text = "🔁 Repeat"
                    setTextColor(Color.parseColor("#7DD3FC"))
                    textSize = 12f
                    setPadding(0, dp(2), dp(12), dp(2))
                    setOnClickListener { onRepeatReply(msg) }
                }
                primaryRow.addView(repeatChip)

                if (spots.size == 1) {
                    val single = spots[0]
                    val replayChip = TextView(context).apply {
                        text = "◎ Highlight spot${single.label?.let { ": $it" } ?: ""}"
                        setTextColor(Color.parseColor("#FDE047"))
                        textSize = 12f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(2), 0, dp(2))
                        setOnClickListener { onReplayPointers(listOf(single)) }
                    }
                    primaryRow.addView(
                        replayChip,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    )
                } else if (spots.size > 1) {
                    val allChip = TextView(context).apply {
                        text = "◎ Highlight all (${spots.size})"
                        setTextColor(Color.parseColor("#FDE047"))
                        textSize = 12f
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, dp(2), 0, dp(2))
                        setOnClickListener { onReplayPointers(spots) }
                    }
                    primaryRow.addView(allChip)
                }

                wrapper.addView(primaryRow)

                // Individual item highlight chips when multiple items were detected
                if (spots.size > 1) {
                    val spotsRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                    }
                    spots.forEachIndexed { idx, spot ->
                        val label = spot.label ?: "Spot ${idx + 1}"
                        val itemChip = TextView(context).apply {
                            text = "◎ $label"
                            setTextColor(Color.parseColor("#E2E8F0"))
                            textSize = 11.5f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor("#1B263B"))
                                cornerRadius = dp(8).toFloat()
                            }
                            setPadding(dp(7), dp(3), dp(7), dp(3))
                            setOnClickListener { onReplayPointers(listOf(spot)) }
                        }
                        spotsRow.addView(
                            itemChip,
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                marginEnd = dp(6)
                            }
                        )
                    }
                    wrapper.addView(spotsRow)
                }
            }

            container.addView(wrapper)
        }

        if (currentState == BubbleState.THINKING) {
            val thinkingBg = GradientDrawable().apply {
                setColor(Color.parseColor("#1B2840"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), Color.parseColor("#38BDF8"))
            }
            val thinkingRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = thinkingBg
                setPadding(dp(14), dp(10), dp(16), dp(10))
            }
            val miniMascot = makeCircularMascotView()
            val thinkingTv = TextView(context).apply {
                text = "Pip is thinking..."
                setTextColor(Color.parseColor("#E0F2FE"))
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            thinkingRow.addView(
                miniMascot,
                LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    marginEnd = dp(10)
                }
            )
            thinkingRow.addView(thinkingTv)

            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START
                setPadding(0, dp(6), 0, dp(4))
                addView(
                    thinkingRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            container.addView(wrapper)

            val evaluator = ArgbEvaluator()
            val cyan = Color.parseColor("#38BDF8")
            val gold = Color.parseColor("#FBBF24")
            thinkingRowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 800L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { anim ->
                    val fraction = anim.animatedValue as Float
                    thinkingRow.alpha = 0.72f + (0.28f * fraction)
                    val border = evaluator.evaluate(fraction, cyan, gold) as Int
                    thinkingBg.setStroke(dp(2), border)
                }
                start()
            }

            var step = 0
            val dotsTask = object : Runnable {
                override fun run() {
                    if (currentState != BubbleState.THINKING) return
                    step = (step + 1) % 3
                    val suffix = when (step) {
                        0 -> "."
                        1 -> ".."
                        else -> "..."
                    }
                    thinkingTv.text = "Pip is thinking$suffix"
                    mainHandler.postDelayed(this, 420L)
                }
            }
            thinkingDotsRunnable = dotsTask
            mainHandler.postDelayed(dotsTask, 420L)
        }

        messagesScroll?.post { messagesScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun updateCardThinkingGlow(thinking: Boolean) {
        val bg = cardBgDrawable ?: return
        cardBorderAnimator?.cancel()
        cardBorderAnimator = null

        if (thinking) {
            val evaluator = ArgbEvaluator()
            val cyan = Color.parseColor("#38BDF8")
            val gold = Color.parseColor("#FBBF24")
            cardBorderAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 850L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { anim ->
                    val fraction = anim.animatedValue as Float
                    val strokeColor = evaluator.evaluate(fraction, cyan, gold) as Int
                    bg.setStroke(dp(2), strokeColor)
                }
                start()
            }
        } else {
            bg.setStroke(dp(1), Color.parseColor("#334155"))
        }
    }

    fun showPointer(
        x: Float,
        y: Float,
        label: String?,
        autoPeekCard: Boolean = true,
        restoreCardOnDismiss: Boolean = true,
        onFinished: (() -> Unit)? = null
    ) {
        showPointers(
            spots = listOf(PointerSpot(x, y, label)),
            autoPeekCard = autoPeekCard,
            restoreCardOnDismiss = restoreCardOnDismiss,
            onFinished = onFinished
        )
    }

    fun showPointers(
        spots: List<PointerSpot>,
        autoPeekCard: Boolean = true,
        restoreCardOnDismiss: Boolean = true,
        onFinished: (() -> Unit)? = null
    ) {
        runOnMain {
            removePointerNow()
            if (spots.isEmpty()) {
                onFinished?.invoke()
                return@runOnMain
            }

            onPointerFinishedCallback = onFinished
            restoreCardAfterPointer = restoreCardOnDismiss

            if (autoPeekCard && isCardShown) {
                isPeekingForPointer = true
                setCardPeekHidden(true)
            }

            val bounds = windowManager.currentWindowMetrics.bounds
            val screenW = bounds.width().coerceAtLeast(1)
            val screenH = bounds.height().coerceAtLeast(1)

            val isMulti = spots.size > 1
            val boxSize = if (isMulti) dp(148) else dp(170)
            val outerDiameter = if (isMulti) dp(92) else dp(112)
            val innerDiameter = if (isMulti) dp(60) else dp(74)

            // Distinct color pairs (outer glow, inner ring) so multiple targets stand apart cleanly
            val ringPalettes = listOf(
                "#38BDF8" to "#FDE047",
                "#34D399" to "#A7F3D0",
                "#F472B6" to "#FDE047",
                "#FB923C" to "#FED7AA"
            )

            var addedAny = false
            spots.take(4).forEachIndexed { idx, spot ->
                val (outerHex, innerHex) = ringPalettes[idx % ringPalettes.size]
                val targetX = (screenW * spot.x).toInt()
                val targetY = (screenH * spot.y).toInt()
                val winX = (targetX - boxSize / 2).coerceIn(0, (screenW - boxSize).coerceAtLeast(0))
                val winY = (targetY - boxSize / 2).coerceIn(0, (screenH - boxSize).coerceAtLeast(0))

                val host = FrameLayout(context).apply {
                    elevation = dp(10).toFloat()
                    setOnClickListener { removePointerNow() }
                }

                val outerGlowDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#2E" + outerHex.removePrefix("#")))
                    setStroke(dp(4), Color.parseColor(outerHex))
                }
                val outerGlowView = View(context).apply {
                    background = outerGlowDrawable
                }
                host.addView(
                    outerGlowView,
                    FrameLayout.LayoutParams(outerDiameter, outerDiameter, Gravity.CENTER)
                )

                val innerRingDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#3B" + innerHex.removePrefix("#")))
                    setStroke(dp(3), Color.parseColor(innerHex))
                }
                val innerRingView = View(context).apply {
                    background = innerRingDrawable
                }
                host.addView(
                    innerRingView,
                    FrameLayout.LayoutParams(innerDiameter, innerDiameter, Gravity.CENTER)
                )

                if (!spot.label.isNullOrBlank()) {
                    val pillBg = GradientDrawable().apply {
                        setColor(Color.parseColor("#F20F172A"))
                        cornerRadius = dp(11).toFloat()
                        setStroke(dp(2), Color.parseColor(innerHex))
                    }
                    val labelView = TextView(context).apply {
                        text = spot.label
                        setTextColor(Color.WHITE)
                        textSize = if (isMulti) 11.5f else 12.5f
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        background = pillBg
                        setPadding(dp(8), dp(3), dp(8), dp(3))
                    }
                    val placeAtBottom = (isMulti && idx % 2 == 1 && winY + boxSize < screenH - dp(36)) || winY <= dp(36)
                    val pillGravity = if (placeAtBottom) {
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    } else {
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    }
                    host.addView(
                        labelView,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            pillGravity
                        )
                    )
                }

                val params = WindowManager.LayoutParams(
                    boxSize,
                    boxSize,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    this.x = winX
                    this.y = winY
                }

                try {
                    windowManager.addView(host, params)
                    pointerHostViews.add(host)
                    addedAny = true

                    val anim = ValueAnimator.ofFloat(0.90f, 1.14f).apply {
                        duration = 600L
                        startDelay = (idx * 120L)
                        repeatMode = ValueAnimator.REVERSE
                        repeatCount = ValueAnimator.INFINITE
                        addUpdateListener { a ->
                            val s = a.animatedValue as Float
                            outerGlowView.scaleX = s
                            outerGlowView.scaleY = s
                        }
                        start()
                    }
                    pointerPulseAnimators.add(anim)
                } catch (_: Throwable) {
                }
            }

            if (addedAny) {
                mainHandler.removeCallbacks(pointerDismissRunnable)
                mainHandler.postDelayed(pointerDismissRunnable, 5500L)
            } else {
                if (isPeekingForPointer) {
                    isPeekingForPointer = false
                    setCardPeekHidden(false)
                }
                val cb = onPointerFinishedCallback
                onPointerFinishedCallback = null
                cb?.invoke()
            }
        }
    }

    fun removePointer() {
        runOnMain { removePointerNow() }
    }

    private fun removePointerNow() {
        mainHandler.removeCallbacks(pointerDismissRunnable)
        pointerPulseAnimators.forEach { it.cancel() }
        pointerPulseAnimators.clear()

        val hadPointer = pointerHostViews.isNotEmpty()
        pointerHostViews.forEach { host ->
            try {
                windowManager.removeView(host)
            } catch (_: Throwable) {
            }
        }
        pointerHostViews.clear()

        if (isPeekingForPointer) {
            isPeekingForPointer = false
            if (restoreCardAfterPointer) {
                setCardPeekHidden(false)
            }
        }

        if (hadPointer) {
            val cb = onPointerFinishedCallback
            onPointerFinishedCallback = null
            cb?.invoke()
        }
    }

    private fun submitPromptText() {
        val text = promptInput?.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            promptInput?.setText("")
            onAskSubmitted(text)
        }
    }

    private fun toggleGameEditRow() {
        val row = gameEditRow ?: return
        if (row.visibility == View.VISIBLE) {
            row.visibility = View.GONE
        } else {
            val clean = resolvedDisplayTitle().takeIf { it != "Pip" }.orEmpty()
            gameEditInput?.setText(clean)
            row.visibility = View.VISIBLE
        }
    }

    private fun resolvedDisplayTitle(): String {
        val raw = currentGameTitle?.trim().orEmpty()
        if (raw.isEmpty() ||
            raw.equals("Pip", ignoreCase = true) ||
            raw.contains("Pip Overlay", ignoreCase = true) ||
            raw.contains("Pip Gaming", ignoreCase = true)
        ) {
            return "Pip"
        }
        return raw
    }

    private fun refreshCardHeader() {
        titleTextView?.text = resolvedDisplayTitle()
        modePillView?.text = if (currentWalkthroughMode) "Guide" else "Hint"
        voiceToggleView?.text = if (currentVoiceEnabled) "🔊" else "🔇"
    }

    private fun makeHeaderPill(label: String): TextView {
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#243047"))
            cornerRadius = dp(10).toFloat()
        }
        return TextView(context).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = bg
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(4), dp(7), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(4)
            }
        }
    }

    private fun makeActionButton(label: String, bgHex: String, textHex: String): TextView {
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(12).toFloat()
        }
        return TextView(context).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = bg
            setPadding(dp(12), dp(7), dp(12), dp(7))
        }
    }

    private fun makeInputBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor("#1E293B"))
        cornerRadius = dp(12).toFloat()
        setStroke(dp(1), Color.parseColor("#334155"))
    }

    private fun setupBubbleTouch(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    wakeBubble()
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    val bounds = windowManager.currentWindowMetrics.bounds
                    params.x = (initialX + dx).coerceIn(0, (bounds.width() - params.width).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (bounds.height() - params.height).coerceAtLeast(0))
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (isPeekingForPointer) {
                            restoreCardAfterPointer = true
                            removePointerNow()
                        } else if (isCardShown) {
                            closeCardNow(notify = true)
                        } else {
                            onBubbleTapCallback?.invoke()
                        }
                    } else {
                        val bounds = windowManager.currentWindowMetrics.bounds
                        val maxX = (bounds.width() - params.width).coerceAtLeast(0)
                        params.x = if (params.x + params.width / 2 < bounds.width() / 2) dp(8) else (maxX - dp(8)).coerceAtLeast(0)
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Throwable) {
                        }
                        onPositionChanged(currentOrientationBucket(), params.x, params.y)
                        scheduleAutoDim()
                    }
                    true
                }
                else -> false
            }
        }
    }

    var onBubbleTapCallback: (() -> Unit)? = null

    private fun wakeBubble() {
        mainHandler.removeCallbacks(dimRunnable)
        bubbleView?.animate()?.alpha(1f)?.setDuration(150L)?.start()
    }

    private fun scheduleAutoDim() {
        mainHandler.removeCallbacks(dimRunnable)
        mainHandler.postDelayed(dimRunnable, 5000L)
    }

    private fun updateBubbleVisuals() {
        val ring = bubbleRingDrawable ?: return
        pulseAnimator?.cancel()

        val (strokeColor, shouldPulse) = when (currentState) {
            BubbleState.IDLE -> "#38BDF8" to false
            BubbleState.LISTENING -> "#22C55E" to true
            BubbleState.THINKING -> "#FBBF24" to true
            BubbleState.SPEAKING -> "#A855F7" to true
        }

        ring.setStroke(dp(3), Color.parseColor(strokeColor))
        bubbleView?.scaleX = 1f
        bubbleView?.scaleY = 1f

        if (shouldPulse) {
            pulseAnimator = ValueAnimator.ofFloat(1f, 1.12f).apply {
                duration = 650L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { anim ->
                    val s = anim.animatedValue as Float
                    bubbleView?.scaleX = s
                    bubbleView?.scaleY = s
                }
                start()
            }
        }
    }
}