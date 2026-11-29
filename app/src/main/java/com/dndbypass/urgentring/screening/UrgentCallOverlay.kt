package com.dndbypass.urgentring.screening

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "Display over other apps" windows for the urgent alert. Used only while an urgent call is
 * ringing, and only when the user granted SYSTEM_ALERT_WINDOW and left "Full-screen urgent
 * alert" on:
 *
 * - [showBanner]: a small top bar ("Urgent call from X"). Android 15+ only lets an app with this
 *   permission start an activity from the background while it has a *visible* overlay window,
 *   so FullScreenCallNotifier shows it just before starting IncomingUrgentCallActivity.
 * - [showFullScreen]: the whole call screen (the same IncomingCallScreen as the activity) as an
 *   overlay window, for when an OEM skin (MIUI) silently drops the activity start while the
 *   phone is unlocked. An overlay can't draw over the keyguard; a locked phone relies on the
 *   full-screen notification and the activity's show-when-locked instead.
 *
 * Every window goes away when the alert stops or is replaced ([AlertController.activeAlert]),
 * when the call screen activity comes to the front, and on [dismiss]. Back closes the overlay
 * (the alert keeps sounding, and its notification stays). All window work runs on the main thread.
 */
object UrgentCallOverlay {
    private val main = Handler(Looper.getMainLooper())

    // Main thread only.
    private var banner: Host? = null
    private var fullScreen: Host? = null

    /**
     * Shows the banner and waits (up to ~600 ms) until it is attached, so the activity start that
     * follows happens while it is visible. Call off the main thread. Returns whether it showed.
     */
    fun showBanner(context: Context, alert: UrgentAlert): Boolean {
        val appContext = context.applicationContext
        if (!PermissionsHelper.canDrawOverlays(appContext)) return false
        val attached = CountDownLatch(1)
        var shown = false
        main.post {
            shown = runCatching {
                removeHost(banner)
                banner = Host(appContext, alert.id, fullScreen = false).also { host ->
                    host.show(bannerParams()) { BannerContent(alert) }
                    host.root.post { attached.countDown() }
                }
            }.onFailure {
                DebugLogger.log(appContext, "Overlay banner FAILED ${it.javaClass.simpleName}: ${it.message}")
                attached.countDown()
            }.isSuccess
        }
        attached.await(BANNER_WAIT_MS, TimeUnit.MILLISECONDS)
        // One more frame or so for the window to be drawn and counted as visible.
        runCatching { Thread.sleep(BANNER_SETTLE_MS) }
        DebugLogger.log(appContext, "Overlay banner shown=$shown for alert #${alert.id}")
        return shown
    }

    /** Shows the whole call screen as an overlay window. Any thread. */
    fun showFullScreen(context: Context, alert: UrgentAlert) {
        val appContext = context.applicationContext
        if (!PermissionsHelper.canDrawOverlays(appContext)) return
        main.post {
            if (AlertController.activeAlert.value?.id != alert.id) return@post
            runCatching {
                removeHost(banner)
                banner = null
                removeHost(fullScreen)
                fullScreen = Host(appContext, alert.id, fullScreen = true).also { host ->
                    host.show(fullScreenParams()) {
                        val current by AlertController.activeAlert.collectAsState()
                        val shownAlert = current?.takeIf { it.id == alert.id } ?: alert
                        UrgentRingTheme {
                            IncomingCallScreen(
                                callerName = shownAlert.callerName,
                                callerNumber = shownAlert.callerNumber,
                                isWhatsApp = shownAlert.source == CallSource.WHATSAPP,
                                onAnswer = {
                                    // Acted on while the overlay is still visible, then closed.
                                    UrgentCallActions.answer(appContext, shownAlert, "call overlay")
                                    dismiss()
                                },
                                onDecline = {
                                    UrgentCallActions.decline(appContext, shownAlert, "call overlay")
                                    dismiss()
                                }
                            )
                        }
                    }
                }
                DebugLogger.log(appContext, "Call screen blocked by the system — showing overlay for alert #${alert.id}")
            }.onFailure {
                DebugLogger.log(appContext, "Call overlay FAILED ${it.javaClass.simpleName}: ${it.message}")
            }
        }
    }

    /** Removes only the small banner (the call screen or the full overlay took over). Any thread. */
    fun removeBanner() {
        main.post {
            removeHost(banner)
            banner = null
        }
    }

    /** Removes every overlay window. Any thread. */
    fun dismiss() {
        main.post {
            removeHost(banner)
            removeHost(fullScreen)
            banner = null
            fullScreen = null
        }
    }

    private fun removeHost(host: Host?) {
        host?.remove()
    }

    private fun baseParams(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        flags,
        PixelFormat.TRANSLUCENT
    )

    private fun bannerParams() = baseParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    ).apply { gravity = Gravity.TOP }

    private fun fullScreenParams() = baseParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    ).apply { gravity = Gravity.TOP or Gravity.START }

    @androidx.compose.runtime.Composable
    private fun BannerContent(alert: UrgentAlert) {
        UrgentRingTheme {
            val colors = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.errorContainer)
                    .statusBarsPadding()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Filled.Call, contentDescription = null, tint = colors.onErrorContainer, modifier = Modifier.size(24.dp))
                Text(
                    stringResource(
                        R.string.overlay_banner_text,
                        alert.callerName ?: alert.callerNumber ?: stringResource(R.string.unknown_caller)
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    /**
     * One overlay window: a ComposeView in a WindowManager window, with the lifecycle, saved-state
     * and view-model owners Compose expects from an activity.
     */
    private class Host(
        appContext: Context,
        private val alertId: Long,
        private val fullScreen: Boolean
    ) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        // A window context (API 30+), so WindowManager is used from a visual context.
        private val context: Context = windowContext(appContext)
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()
        private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private var watchJob: Job? = null
        private var added = false

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        val root: FrameLayout = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (this@Host.fullScreen && event.keyCode == KeyEvent.KEYCODE_BACK) {
                    // Back hides the overlay; the alert keeps sounding and its notification stays.
                    if (event.action == KeyEvent.ACTION_UP) remove()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        fun show(params: WindowManager.LayoutParams, content: @androidx.compose.runtime.Composable () -> Unit) {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            val composeView = ComposeView(context).apply { setContent(content) }
            root.setViewTreeLifecycleOwner(this)
            root.setViewTreeSavedStateRegistryOwner(this)
            root.setViewTreeViewModelStoreOwner(this)
            root.addView(composeView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            if (fullScreen) {
                root.isFocusableInTouchMode = true
                root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            windowManager.addView(root, params)
            added = true
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            if (fullScreen) root.requestFocus()
            // Gone as soon as this alert stops or another alert replaces it.
            watchJob = AppCoroutineScope.io.launch {
                AlertController.activeAlert.first { it?.id != alertId }
                launch(Dispatchers.Main) { remove() }
            }
        }

        fun remove() {
            watchJob?.cancel()
            watchJob = null
            if (!added) return
            added = false
            runCatching { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) }
            runCatching { windowManager.removeViewImmediate(root) }
            store.clear()
            if (UrgentCallOverlay.banner === this) UrgentCallOverlay.banner = null
            if (UrgentCallOverlay.fullScreen === this) UrgentCallOverlay.fullScreen = null
        }
    }

    private fun windowContext(appContext: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return appContext
        return runCatching {
            val display = appContext.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            appContext.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.getOrDefault(appContext)
    }

    private const val BANNER_WAIT_MS = 500L
    private const val BANNER_SETTLE_MS = 100L
}
