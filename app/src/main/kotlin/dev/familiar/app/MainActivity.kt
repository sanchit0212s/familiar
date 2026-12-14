package dev.familiar.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.familiar.app.ui.AppState
import dev.familiar.app.ui.FamiliarApp
import dev.familiar.app.ui.Page

/**
 * The app's one window. It starts the hub, owns the state the screens read, tells that
 * state when the app comes to the front and leaves it, and hands the rest to Compose.
 */
class MainActivity : ComponentActivity() {
    private lateinit var state: AppState

    // A screen asked for by name when the app was started (test builds only, see
    // [readTestRequest]), and a count that goes up with every such request so that
    // asking for the same screen twice still shows it.
    private var asked: Page? by mutableStateOf(null)
    private var askedCount by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The interface draws behind the status and navigation bars and pads itself.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // The bridge address this build came with. Hub also finds it by itself; setting
        // it here keeps that working even if the build ever renames or strips BuildConfig.
        if (BuildConfig.DEFAULT_RELAY.isNotBlank()) Hub.defaultRelay = BuildConfig.DEFAULT_RELAY
        Hub.start(applicationContext)

        // Only for a fresh start: when Android rebuilds the window (rotation, dark mode)
        // the same intent is still attached, and the screens restore themselves.
        // Before AppState is made, so that it already sees setup as done.
        if (savedInstanceState == null) readTestRequest(intent)

        // Given the activity (not the application) so that settings pages open on top of
        // this window and Back returns here.
        state = AppState(this)
        setContent { FamiliarApp(state, open = asked, openCount = askedCount) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (readTestRequest(intent)) state.refresh()
    }

    /**
     * Lets a test open any screen without tapping through setup:
     *
     *     adb shell am start -n dev.familiar.app/.MainActivity --ez skip_setup true --es screen home
     *
     * `skip_setup` marks setup as done; `screen` is one of welcome, connect, home,
     * abilities, connection, activity. Only debug builds listen: in the released app
     * another app must not be able to steer the interface. Returns true if the intent
     * asked for anything.
     */
    private fun readTestRequest(intent: Intent?): Boolean {
        if (intent == null || applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return false
        val skip = intent.getBooleanExtra("skip_setup", false)
        if (skip) Hub.setSetupDone(applicationContext, true)
        val page = intent.getStringExtra("screen")?.let { Page.fromKey(it) }
        if (page != null) {
            asked = page
            askedCount++
        }
        return skip || page != null
    }

    override fun onResume() {
        super.onResume()
        // Also re-checks every ability: the owner may be returning from a settings page.
        state.onResume()
    }

    override fun onPause() {
        // Stops the once-a-second checks and every looping animation.
        state.onPause()
        super.onPause()
    }
}
