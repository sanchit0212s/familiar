package dev.familiar.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.familiar.app.Abilities
import dev.familiar.app.Ability
import dev.familiar.app.Capture
import dev.familiar.app.Hub
import kotlinx.coroutines.delay

// The app shell: which screen shows, how you get from one to the next, and the things
// that exist once for the whole app (theme, snackbar, the once-a-second check).

// ---------------------------------------------------------------------------- pages

/** Every screen of the app. [key] is its saved form and also its setup-step name. */
sealed class Page {
    abstract val key: String

    data object Welcome : Page() {
        override val key = "welcome"
    }

    /**
     * One ability's page. In setup it is a numbered step; [standalone] is the same page
     * opened from Home, Abilities or the feed to turn one thing on, which then goes back.
     */
    data class AbilityPage(val ability: Ability, val standalone: Boolean = true) : Page() {
        override val key = "ability:${ability.key}:${if (standalone) "alone" else "setup"}"
    }

    /** The steps for giving Claude the link. [setup] is true only as the last step of setup. */
    data class Connect(val setup: Boolean = false) : Page() {
        override val key = if (setup) "connect:setup" else "connect"
    }

    data object Success : Page() {
        override val key = "success"
    }

    data object Home : Page() {
        override val key = "home"
    }

    data object Abilities : Page() {
        override val key = "abilities"
    }

    /** [toKey] opens it scrolled to the "Access key" card. */
    data class Connection(val toKey: Boolean = false) : Page() {
        override val key = if (toKey) "connection:key" else "connection"
    }

    data object Activity : Page() {
        override val key = "activity"
    }

    companion object {
        /** The page a saved [key] stands for, or null if it is not one (or its ability does not exist on this phone). */
        fun fromKey(key: String): Page? {
            val parts = key.split(':')
            return when (parts[0]) {
                "welcome" -> Welcome
                "ability" -> {
                    val ability = Ability.fromKey(parts.getOrNull(1))
                    if (ability == null || !dev.familiar.app.Abilities.applies(ability)) null
                    else AbilityPage(ability, standalone = parts.getOrNull(2) != "setup")
                }
                "connect" -> Connect(setup = parts.getOrNull(1) == "setup")
                "success" -> Success
                "home" -> Home
                "abilities" -> Abilities
                "connection" -> Connection(toKey = parts.getOrNull(1) == "key")
                "activity" -> Activity
                else -> null
            }
        }
    }
}

/**
 * The back stack, by hand: a list of pages of which the last one shows. It also
 * remembers how the latest change should look (slide forward, slide back, or a fade).
 */
@Stable
class Navigator(initial: List<Page>) {
    var stack: List<Page> by mutableStateOf(initial.ifEmpty { listOf(Page.Home) })
        private set

    /** True when the latest change went deeper; false when it came back. */
    var forward: Boolean by mutableStateOf(true)
        private set

    /** Above 0, the latest change is a plain fade of this many milliseconds instead of a slide. */
    var fadeMillis: Int by mutableStateOf(0)
        private set

    val current: Page get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /** Opens [page] on top. If it is already somewhere in the stack, goes back to it instead. */
    fun go(page: Page) {
        if (page == current) return
        val at = stack.indexOf(page)
        fadeMillis = 0
        if (at >= 0) {
            forward = false
            stack = stack.subList(0, at + 1).toList()
        } else {
            forward = true
            stack = stack + page
        }
    }

    /** Goes back one page. Returns false, changing nothing, on the first page. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        fadeMillis = 0
        forward = false
        stack = stack.dropLast(1)
        return true
    }

    /** Forgets the whole stack and shows [page] alone: there is nothing to go back to. */
    fun reset(page: Page, fade: Int = 0) {
        if (stack.size == 1 && page == current) return
        fadeMillis = fade
        forward = true
        stack = listOf(page)
    }

    /** Replaces the whole stack with [pages], without animation to speak of. For tests. */
    fun show(pages: List<Page>) {
        if (pages.isEmpty() || pages == stack) return
        fadeMillis = Motion.QUICK
        forward = true
        stack = pages
    }

    companion object {
        val Saver = listSaver<Navigator, String>(
            save = { navigator -> navigator.stack.map { it.key } },
            restore = { keys -> Navigator(keys.mapNotNull { Page.fromKey(it) }) },
        )
    }
}

/**
 * The next page of setup after [after] (null = after Welcome): the next ability that
 * is not on yet, and Connect when there are none left. Abilities that are already on
 * are passed over without a word.
 */
private fun nextSetupPage(app: AppState, after: Ability?): Page {
    val all = app.abilities
    val from = if (after == null) 0 else all.indexOf(after) + 1
    for (index in from until all.size) {
        if (!app.isOn(all[index])) return Page.AbilityPage(all[index], standalone = false)
    }
    return Page.Connect(setup = true)
}

/** Where the app opens: Home once set up; Success if Claude got through meanwhile; else where setup left off. */
private fun startStack(app: AppState, savedStep: String): List<Page> = when {
    app.setupDone -> listOf(Page.Home)
    app.everVisited -> listOf(Page.Success)
    else -> {
        var page = Page.fromKey(savedStep)
        // An ability that came on while the app was closed needs no page any more.
        if (page is Page.AbilityPage && app.isOn(page.ability)) page = nextSetupPage(app, page.ability)
        val inSetup = (page is Page.AbilityPage && !page.standalone) || (page is Page.Connect && page.setup)
        if (page != null && inSetup) listOf(Page.Welcome, page) else listOf(Page.Welcome)
    }
}

// ------------------------------------------------------------------------ the shell

/**
 * The pages to show when a test asks for [page] by name: the page with Home under it,
 * as if it had been opened from there, so its back arrow works. Welcome and Home stand alone.
 */
private fun askedStack(app: AppState, page: Page): List<Page> =
    if (page == Page.Home || page == Page.Welcome || !app.setupDone) listOf(page) else listOf(Page.Home, page)

/**
 * The whole interface. MainActivity creates [app] and tells it when the app is in front.
 *
 * [open] is a screen a test asked for by name (see MainActivity); null in normal use.
 * [openCount] goes up with every such request, so the same screen can be asked for twice.
 */
@Composable
fun FamiliarApp(app: AppState, open: Page? = null, openCount: Int = 0) {
    FamiliarTheme {
        CompositionLocalProvider(
            LocalAnimations provides app.animations,
            LocalResumed provides app.resumed,
        ) {
            val context = LocalContext.current
            val nav = rememberSaveable(saver = Navigator.Saver) {
                Navigator(if (open != null) askedStack(app, open) else startStack(app, Hub.setupStep(context)))
            }

            // A test asked for a screen while the app was already running.
            LaunchedEffect(openCount) {
                if (open != null) nav.show(askedStack(app, open))
            }

            // The once-a-second check, only while the app is in front.
            LaunchedEffect(app.resumed) {
                while (app.resumed) {
                    delay(1000)
                    app.refresh()
                }
            }

            // Messages from anywhere in the app, one at a time; a new one replaces the old.
            val notice = app.notice
            LaunchedEffect(notice) {
                if (notice != null) {
                    app.snackbar.currentSnackbarData?.dismiss()
                    app.snackbar.showSnackbar(notice.text)
                }
            }

            // Remember the setup page, so closing the app in the middle of setup is harmless.
            val current = nav.current
            LaunchedEffect(current) {
                val inSetup = current == Page.Welcome ||
                    (current is Page.AbilityPage && !current.standalone) ||
                    (current is Page.Connect && current.setup)
                if (inSetup && !app.setupDone) app.setStep(current.key)
            }

            // Each page keeps its own scroll position and open sections while it is in
            // the stack, and loses them when it leaves it.
            val holder = rememberSaveableStateHolder()
            val kept = remember { HashSet<String>() }
            LaunchedEffect(nav.stack) {
                val live = nav.stack.map { it.key }.toSet()
                for (gone in kept - live) holder.removeState(gone)
                kept.clear()
                kept.addAll(live)
            }

            // Success has no way back into setup: Back there means Done.
            BackHandler(enabled = nav.canGoBack || current == Page.Success) {
                if (nav.current == Page.Success) {
                    app.finishSetup(firstContact = true)
                    nav.reset(Page.Home, fade = Motion.GENTLE)
                } else {
                    nav.back()
                }
            }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    val animated = app.animations
                    AnimatedContent(
                        targetState = current,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val fade = nav.fadeMillis
                            if (fade > 0 || !animated) {
                                // Arriving at Success and leaving it are fades; so is every
                                // change when the owner has turned animations off.
                                val time = if (fade > 0) fade else Motion.STANDARD
                                fadeIn(tween(time)) togetherWith fadeOut(tween(time))
                            } else {
                                // Forward comes in from the right, back from the left.
                                val direction = if (nav.forward) 1 else -1
                                (fadeIn(tween(Motion.STANDARD)) +
                                    slideInHorizontally(tween(Motion.STANDARD, easing = FastOutSlowInEasing)) { width ->
                                        direction * width / 6
                                    }) togetherWith fadeOut(tween(Motion.QUICK))
                            }
                        },
                        label = "page",
                    ) { page ->
                        holder.SaveableStateProvider(page.key) {
                            PageContent(app, nav, page)
                        }
                    }
                    SnackbarHost(
                        hostState = app.snackbar,
                        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing),
                    )
                }
            }
        }
    }
}

/**
 * Draws one page and wires its buttons to the navigator. Every action first checks that
 * its page is still the one showing: a page that is sliding away can still be tapped,
 * and a timer on it can still fire, and neither may navigate a second time.
 */
@Composable
private fun PageContent(app: AppState, nav: Navigator, page: Page) {
    val showing = { nav.current == page }
    val back: () -> Unit = { if (showing()) nav.back() }
    val go: (Page) -> Unit = { target -> if (showing()) nav.go(target) }

    when (page) {
        Page.Welcome -> WelcomeScreen(
            app = app,
            onStart = { if (showing()) nav.go(nextSetupPage(app, null)) },
        )

        is Page.AbilityPage -> AbilityScreen(
            app = app,
            ability = page.ability,
            standalone = page.standalone,
            step = app.abilities.indexOf(page.ability) + 1,
            // One pill per ability on this phone, plus one for Connect.
            steps = app.abilities.size + 1,
            onBack = back,
            onNext = {
                if (showing()) {
                    if (page.standalone) nav.back() else nav.go(nextSetupPage(app, page.ability))
                }
            },
        )

        is Page.Connect -> ConnectScreen(
            app = app,
            setup = page.setup,
            onBack = back,
            onLater = {
                if (showing()) {
                    app.finishSetup(firstContact = false)
                    nav.reset(Page.Home)
                }
            },
            onContact = { if (showing()) nav.reset(Page.Success, fade = Motion.STANDARD) },
        )

        Page.Success -> SuccessScreen(
            app = app,
            onDone = {
                if (showing()) {
                    app.finishSetup(firstContact = true)
                    nav.reset(Page.Home, fade = Motion.GENTLE)
                }
            },
        )

        Page.Home -> HomeScreen(app = app, go = go)

        Page.Abilities -> AbilitiesScreen(app = app, onBack = back, go = go)

        is Page.Connection -> ConnectionScreen(app = app, toKey = page.toKey, onBack = back, go = go)

        Page.Activity -> ActivityScreen(app = app, onBack = back, go = go)
    }
}

// ------------------------------------------------------------- screenshot consent

/**
 * For the "Take screenshots" page on Android 8 to 10: returns a function that shows
 * Android's "start recording?" question and, if the owner agrees, hands the grant to
 * Capture. [AppState.on] contains Ability.Pictures a moment after he does.
 */
@Composable
fun rememberScreenshotConsent(app: AppState): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            Capture.grant(context.applicationContext, result.resultCode, data)
        }
        app.refresh()
    }
    return {
        try {
            launcher.launch(Abilities.screenCaptureIntent(context))
        } catch (_: Exception) {
            app.say("Couldn't ask Android for that on this phone.")
        }
    }
}
