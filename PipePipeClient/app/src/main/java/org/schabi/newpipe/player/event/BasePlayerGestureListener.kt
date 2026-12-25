package org.schabi.newpipe.player.event

import android.app.Service
import android.content.Context
import android.os.Handler
import android.util.Log
import android.view.*
import org.schabi.newpipe.ktx.AnimationType
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerGestureController
import org.schabi.newpipe.player.PlayerPlaybackState
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.helper.PlayerHelper.MinimizeGestureMode
import kotlin.math.abs

/**
 * Base gesture handling for [Player]
 *
 * This class contains the logic for the player gestures like View preparations
 * and provides some abstract methods to make it easier separating the logic from the UI.
 */
abstract class BasePlayerGestureListener(
    @JvmField
    protected val player: Player,
    @JvmField
    protected val service: Service
) : GestureDetector.SimpleOnGestureListener(), View.OnTouchListener {

    /** Owns the gesture detector, the swipe overlays and the pinch-zoom state. */
    @JvmField
    protected val gestureController: PlayerGestureController = player.gestureController

    private val scaleGestureDetector = ScaleGestureDetector(
        service,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!gestureController.isPinchToZoomEnabled) return false
                isPinchingInMain = true
                suppressMainGestureUntilUp = true
                gestureController.onPinchZoomStart(detector.focusX, detector.focusY)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                gestureController.onPinchZoom(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                gestureController.onPinchZoomEnd()
                isPinchingInMain = false
            }
        }
    )

    // ///////////////////////////////////////////////////////////////////
    // Abstract methods
    // ///////////////////////////////////////////////////////////////////

    abstract fun onDoubleTap(event: MotionEvent, portion: DisplayPortion)

    abstract fun onSingleTap()

    abstract fun onScroll(
        portion: DisplayPortion,
        initialEvent: MotionEvent,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    )

    abstract fun onScrollEnd(event: MotionEvent)

    private var isMovingInMain = false
    private var isPinchingInMain = false
    private var suppressMainGestureUntilUp = false
    // ///////////////////////////////////////////////////////////////////
    // onTouch implementation
    // ///////////////////////////////////////////////////////////////////

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (player.isScreenLocked) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                player.showUnlockButtonTemporarily()
            }
            return true
        }
        return onTouchWhileUnlocked(v, event)
    }

    private var velocityTracker: VelocityTracker? = null

    /** True while the current main-player touch stream is claimed by the player itself. */
    private var mainStreamClaimed = false
    /** Whether the current gesture may be handed back to the sheet as the page-minimize drag. */
    private var mainStreamMinimizeAllowed = false
    /** Whether that down-drag minimizes while in fullscreen as well. */
    private var mainStreamMinimizeInFullscreen = false
    /** Where the ACTION_DOWN landed, used to hand the stream back to the bottom sheet. */
    private var mainStreamDownX = 0f
    private var mainStreamDownY = 0f
    private var mainStreamDownPortion = DisplayPortion.MIDDLE

    private fun onTouchWhileUnlocked(v: View, event: MotionEvent): Boolean {
        if (gestureController.isPinchToZoomEnabled &&
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            // GestureDetector does not receive multi-pointer events below, so explicitly cancel
            // its pending long-press callback before it can enable speed-up during a pinch.
            val cancelEvent = MotionEvent.obtain(event)
            cancelEvent.action = MotionEvent.ACTION_CANCEL
            gestureController.gestureDetector.onTouchEvent(cancelEvent)
            cancelEvent.recycle()
            if (gestureController.longPressSpeedingEnabled) {
                stopLongPressSpeeding()
            }
        }
        if (gestureController.isPinchToZoomEnabled) {
            scaleGestureDetector.onTouchEvent(event)
        }
        if (!isPinchingInMain && !suppressMainGestureUntilUp && event.pointerCount == 1) {
            gestureController.gestureDetector.onTouchEvent(event)
        }

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                velocityTracker?.clear()
                velocityTracker = velocityTracker ?: VelocityTracker.obtain()
                velocityTracker?.addMovement(event)

                // Claim the touch stream from the ancestors (the bottom sheet) immediately on
                // DOWN instead of frame-by-frame afterwards. Otherwise a fast swipe whose first
                // move already exceeds the sheet's touch slop is intercepted by the sheet before
                // we ever get a chance to disallow it - which made the swipe-up-fullscreen
                // gesture silently fail ("no reaction") or even turn into the minimize gesture.
                // Swipe-down-to-minimize fully disabled also needs the claim, otherwise the
                // sheet would keep collapsing the page on a down-drag over the player.
                val minimizeGestureMode = PlayerHelper.getMinimizeGestureMode(player.context)
                mainStreamMinimizeAllowed = minimizeGestureMode != MinimizeGestureMode.MINIMIZE_GESTURE_NONE
                mainStreamMinimizeInFullscreen =
                    minimizeGestureMode == MinimizeGestureMode.MINIMIZE_GESTURE_FULLSCREEN_AND_NON_FULLSCREEN
                mainStreamClaimed = player.isFullscreen
                    || gestureController.isFullscreenGestureEnabled
                    || minimizeGestureMode != MinimizeGestureMode.MINIMIZE_GESTURE_NON_FULLSCREEN
                mainStreamDownX = event.x
                mainStreamDownY = event.y
                mainStreamDownPortion = getDisplayPortion(event)
                v.parent.requestDisallowInterceptTouchEvent(mainStreamClaimed)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPinchingInMain) return true
                velocityTracker?.addMovement(event)

                // Hand the stream back to the bottom sheet as soon as the drag is decisively
                // downward: that is the page-minimize gesture, which the sheet is allowed to take
                // over. Handing it back is what keeps swipe-down-to-minimize working even though
                // we claimed the touch on DOWN. Everything else (upwards or short flicks) stays
                // with the player. In fullscreen, where the same finger could be driving volume,
                // brightness or seeking, only the middle third is offered to the sheet and only
                // when minimizing there is what the user asked for.
                if (mainStreamClaimed && mainStreamMinimizeAllowed) {
                    val travelDown = event.y - mainStreamDownY
                    val belongsToSheet = if (player.isFullscreen) {
                        !gestureController.isZoomed
                            && mainStreamMinimizeInFullscreen
                            && mainStreamDownPortion == DisplayPortion.MIDDLE
                            && travelDown >= RELINQUISH_DOWN_TRAVEL_PX
                            && travelDown > abs(event.x - mainStreamDownX)
                    } else {
                        event.pointerCount > 1 || travelDown >= RELINQUISH_DOWN_TRAVEL_PX
                    }
                    if (belongsToSheet) {
                        mainStreamClaimed = false
                        v.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.parent.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.recycle()
                velocityTracker = null
                mainStreamClaimed = false
                mainStreamMinimizeAllowed = false
                mainStreamMinimizeInFullscreen = false

                if (isPinchingInMain) {
                    gestureController.onPinchZoomEnd()
                    isPinchingInMain = false
                    suppressMainGestureUntilUp = false
                    return true
                }

                suppressMainGestureUntilUp = false

                if (isMovingInMain) {
                    isMovingInMain = false
                    onScrollEnd(event)
                } else if (gestureController.longPressSpeedingEnabled) {
                    stopLongPressSpeeding()
                }
            }
        }

        return true
    }

    // ///////////////////////////////////////////////////////////////////
    // Simple gestures
    // ///////////////////////////////////////////////////////////////////

    override fun onDown(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onDown called with e = [$e]")

        if (isDoubleTapping && isDoubleTapEnabled) {
            doubleTapControls?.onDoubleTapProgressDown(getDisplayPortion(e))
            return true
        }

        return true
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onDoubleTap called with e = [$e]")

        if (gestureController.isZoomed) {
            gestureController.animateResetZoom()
            return true
        }

        onDoubleTap(e, getDisplayPortion(e))
        return true
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onSingleTapConfirmed() called with: e = [$e]")

        if (isDoubleTapping)
            return true

        if (player.currentState == PlayerPlaybackState.BLOCKED)
            return true

        onSingleTap()
        return true
    }

    private var speedBeforeLongPress = 1f
    private var longPressSpeed = 1f

    override fun onLongPress(e: MotionEvent) {
        gestureController.longPressSpeedingEnabled = true
        speedBeforeLongPress = player.playbackSpeed
        player.playbackSpeed = speedBeforeLongPress * gestureController.longPressSpeedingFactor
        longPressSpeed = player.playbackSpeed
        val display = gestureController.swipeSpeedDisplay
        display.text = String.format(java.util.Locale.getDefault(), "%.1fx", longPressSpeed)
        display.animate(true, Player.DEFAULT_CONTROLS_DURATION.toLong(), AnimationType.SCALE_AND_ALPHA)
    }

    private fun stopLongPressSpeeding() {
        // Reaching the live edge can reset playback to 1x during the gesture.
        if (player.playbackSpeed == longPressSpeed) {
            player.playbackSpeed = speedBeforeLongPress
        }
        gestureController.longPressSpeedingEnabled = false
        gestureController.swipeSpeedDisplay.animate(false, 200, AnimationType.SCALE_AND_ALPHA, 200)
    }

    override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
    ): Boolean = true

    override fun onScroll(
        initialEvent: MotionEvent?,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        if (initialEvent == null) return false

        // While zoomed in, every single-finger drag pans the viewport instead of seeking or
        // changing volume/brightness/speed.
        if (gestureController.isZoomed) {
            gestureController.panZoomedVideo(-distanceX, -distanceY)
            return true
        }

        val isTouchingStatusBar: Boolean = initialEvent.y < getStatusBarHeight(service)
        val isTouchingNavigationBar: Boolean =
            initialEvent.y > (player.rootView.height - getNavigationBarHeight(service))
        if (isTouchingStatusBar || isTouchingNavigationBar) {
            return false
        }
        val insideThreshold = abs(movingEvent.y - initialEvent.y) <= MOVEMENT_THRESHOLD
        val isHorizontal = abs(distanceX) > abs(distanceY)
        // require a mostly vertical swipe so horizontal seeking is not hijacked
        if (!isMovingInMain && !isHorizontal && insideThreshold ||
            player.currentState == PlayerPlaybackState.COMPLETED
        ) {
            return false
        }

        isMovingInMain = true

        onScroll(
            getDisplayPortion(initialEvent),
            initialEvent,
            movingEvent,
            distanceX,
            distanceY
        )

        return true
    }

    // ///////////////////////////////////////////////////////////////////
    // Multi double tapping
    // ///////////////////////////////////////////////////////////////////

    var doubleTapControls: DoubleTapListener? = null
        private set

    private val isDoubleTapEnabled: Boolean
        get() = doubleTapDelay > 0

    var isDoubleTapping = false
        private set

    fun doubleTapControls(listener: DoubleTapListener) = apply {
        doubleTapControls = listener
    }

    private var doubleTapDelay = DOUBLE_TAP_DELAY
    private val doubleTapHandler: Handler = Handler()
    private val doubleTapRunnable = Runnable {
        if (DEBUG)
            Log.d(TAG, "doubleTapRunnable called")

        isDoubleTapping = false
        doubleTapControls?.onDoubleTapFinished()
    }

    fun startMultiDoubleTap(e: MotionEvent) {
        if (!isDoubleTapping) {
            if (DEBUG)
                Log.d(TAG, "startMultiDoubleTap called with e = [$e]")

            keepInDoubleTapMode()
            doubleTapControls?.onDoubleTapStarted(getDisplayPortion(e))
        }
    }

    fun keepInDoubleTapMode() {
        if (DEBUG)
            Log.d(TAG, "keepInDoubleTapMode called")

        isDoubleTapping = true
        doubleTapHandler.removeCallbacks(doubleTapRunnable)
        doubleTapHandler.postDelayed(doubleTapRunnable, doubleTapDelay)
    }

    fun endMultiDoubleTap() {
        if (DEBUG)
            Log.d(TAG, "endMultiDoubleTap called")

        isDoubleTapping = false
        doubleTapHandler.removeCallbacks(doubleTapRunnable)
        doubleTapControls?.onDoubleTapFinished()
    }

    // ///////////////////////////////////////////////////////////////////
    // Utils
    // ///////////////////////////////////////////////////////////////////

    private fun getDisplayPortion(e: MotionEvent): DisplayPortion {
        return when {
            e.x < player.rootView.width / 3.0 -> DisplayPortion.LEFT
            e.x > player.rootView.width * 2.0 / 3.0 -> DisplayPortion.RIGHT
            else -> DisplayPortion.MIDDLE
        }
    }

    private fun getNavigationBarHeight(context: Context): Int {
        val resId = context.resources
            .getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) {
            context.resources.getDimensionPixelSize(resId)
        } else 0
    }

    private fun getStatusBarHeight(context: Context): Int {
        val resId = context.resources
            .getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) {
            context.resources.getDimensionPixelSize(resId)
        } else 0
    }

    companion object {
        private const val TAG = "BasePlayerGestListener"
        private val DEBUG = Player.DEBUG

        private const val DOUBLE_TAP_DELAY = 550L
        private const val MOVEMENT_THRESHOLD = 40

        /**
         * Downward travel (px) after which an in-page touch claimed on ACTION_DOWN is handed back
         * to the bottom sheet (i.e. the page-minimize gesture). Below this the player keeps the
         * stream, so an up-swipe that starts with a small downward dip still reaches fullscreen.
         */
        private const val RELINQUISH_DOWN_TRAVEL_PX = 40f
    }
}
