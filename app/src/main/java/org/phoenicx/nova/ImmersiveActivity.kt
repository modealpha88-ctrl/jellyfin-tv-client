package org.phoenicx.nova

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity

/** Keep the same phone fullscreen policy across Compose, WebView and video surfaces. */
abstract class ImmersiveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isInPictureInPictureMode) immersiveOnPhone()
    }

    override fun onPostResume() {
        super.onPostResume()
        restoreImmersiveMode()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) restoreImmersiveMode()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        restoreImmersiveMode()
    }

    private fun canHideBars() = !isFinishing && !isDestroyed &&
        !isInPictureInPictureMode && hasWindowFocus()

    protected fun restoreImmersiveMode() {
        if (NovaApp.instance.isTv || !canHideBars()) return
        immersiveOnPhone()
        // WebChromeClient can change window flags after its callback returns.
        // Reapply once after the surface swap, leaving edge swipes available.
        window.decorView.post {
            if (canHideBars()) immersiveOnPhone()
        }
    }
}
