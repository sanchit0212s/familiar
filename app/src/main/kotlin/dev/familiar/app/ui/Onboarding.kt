package dev.familiar.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.familiar.app.Ability
import dev.familiar.app.R
import kotlinx.coroutines.delay

// The first run: the welcome page and one page per ability. Each ability page explains
// one thing, sends the owner to the one Android page that turns it on, and notices by
// itself when he comes back whether it worked.

/** How long the familiar takes to wake up before the first ability page slides in. */
private const val WAKE_MS = 700L

/** How long a page shows its tick before the app moves on by itself. */
private const val DONE_HOLD_MS = 900L

/**
 * How long to wait after the owner returns before deciding an ability is still off.
 * Android connects a service a moment after its switch is flipped; without the wait the
 * "not on yet" message could flash up just before the tick.
 */
private const val SETTLE_MS = 700L

// --------------------------------------------------------------------------- welcome

/** The first thing a new owner sees. [onStart] is called once, after the familiar has woken up. */
@Composable
fun WelcomeScreen(app: AppState, onStart: () -> Unit) {
    // Not saved: coming back to this page (Back from the first ability) starts it asleep again.
    var waking by remember { mutableStateOf(false) }
    val start by rememberUpdatedState(onStart)
    LaunchedEffect(waking) {
        if (waking) {
            // With animations turned off there is nothing to watch, so nothing to wait for.
            if (app.animations) delay(WAKE_MS)
            start()
        }
    }

    ScreenFrame(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        pinned = {
            PrimaryButton(text = "Wake it up", onClick = { waking = true }, enabled = !waking)
            Spacer(Modifier.height(Space.s))
            Caption(text = "Takes about 3 minutes.")
            Spacer(Modifier.height(Space.l))
        },
    ) {
        Spacer(Modifier.height(Space.l))
        // Asleep to Curious: the figure floods with colour and opens its eyes by itself.
        FamiliarFigure(mood = if (waking) Mood.Curious else Mood.Asleep, size = 220.dp)
        Spacer(Modifier.height(Space.xl))
        Text(
            text = "Meet your familiar",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.s))
        Text(
            text = "It lives in this phone and lets Claude use it the way you would: look at the screen, tap, type and open apps.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        Spacer(Modifier.height(Space.l))
        // A block as wide as its longest row, centred as a whole, with its rows left-aligned.
        Column(
            modifier = Modifier.widthIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            Promise(icon = R.drawable.ic_check, text = "You choose what it's allowed to do.")
            Promise(icon = R.drawable.ic_pause, text = "You can pause it with one tap.")
            Promise(icon = R.drawable.ic_eye, text = "You can watch every step it takes.")
        }
        Spacer(Modifier.height(Space.l))
    }
}

/** One of the three promises on the welcome page. */
@Composable
private fun Promise(icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(Space.m))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

// --------------------------------------------------------------------- ability words

/** Everything one ability page says. */
private class AbilityWords(
    val tag: String,
    val tone: Tone,
    val title: String,
    val reason: String,
    val steps: List<String>,
    /** A calming line under the steps, or null. */
    val reassurance: String?,
    /** The label of the button that opens Android's page or question. */
    val button: String,
    /** Shown next to the tick once the ability is on. */
    val done: String,
    /** The card shown when the owner came back and it is still off. */
    val notOnTitle: String,
    val notOnBody: String,
)

/**
 * The words for [ability] on this phone.
 *
 * @param asksDirectly Android grants this one with its own yes/no question (files on
 *   Android 8 to 10, notes) rather than on a settings page.
 * @param refused the owner has refused that question for good, so the button now opens
 *   a settings page and the steps have to describe that page instead.
 */
private fun wordsFor(ability: Ability, asksDirectly: Boolean, refused: Boolean): AbilityWords = when (ability) {
    Ability.Touch -> AbilityWords(
        tag = "Needed",
        tone = Tone.Violet,
        title = "Let it see and touch the screen",
        reason = "This is how Claude uses the phone: it reads what's on screen and taps for you. Android keeps this switch under Accessibility.",
        steps = listOf(
            "Tap the button below.",
            "Find Familiar in the list and tap it. It may be under \"Installed apps\" or \"Downloaded apps\".",
            "Turn it on, then tap Allow.",
        ),
        reassurance = "Android shows a serious-sounding warning here. It shows it for every app that can control the screen. Familiar only acts when your Claude asks it to.",
        button = "Open Accessibility",
        done = "It can see and touch the screen",
        notOnTitle = "Not on yet",
        notOnBody = "Familiar's switch is still off. Open Accessibility again, tap Familiar, and turn the switch on.",
    )

    Ability.Pictures -> AbilityWords(
        tag = "Recommended",
        tone = Tone.Ember,
        title = "Let it take pictures of the screen",
        reason = "On this version of Android, Familiar has to ask before it can take screenshots for Claude. Android asks again each time the phone restarts.",
        steps = listOf(
            "Tap the button below.",
            "On the message that appears, tap \"Start now\".",
        ),
        reassurance = null,
        button = "Allow screenshots",
        done = "It can take screenshots",
        notOnTitle = "Not allowed yet",
        notOnBody = "Without this, Claude can still read the words on screen, but can't see pictures.",
    )

    Ability.Awake -> AbilityWords(
        tag = "Recommended",
        tone = Tone.Ember,
        title = "Let it stay awake",
        reason = "Android puts quiet apps to sleep to save battery. Allow this so Claude can still reach the phone after the screen has been off for a while.",
        steps = listOf(
            "Tap the button below.",
            "Tap \"Allow\" on the message that appears.",
        ),
        reassurance = null,
        button = "Keep Familiar awake",
        done = "It will stay awake",
        notOnTitle = "Not allowed yet",
        notOnBody = "Without this, Familiar may fall asleep and Claude won't be able to reach the phone until you open the app again.",
    )

    Ability.Notifications -> AbilityWords(
        tag = "Optional",
        tone = Tone.Neutral,
        title = "Let it read notifications",
        reason = "So Claude can pick up sign-in codes and see new messages without opening every app.",
        steps = listOf(
            "Tap the button below.",
            "Find Familiar in the list and turn it on.",
            "Tap Allow.",
        ),
        reassurance = null,
        button = "Open notification access",
        done = "It can read notifications",
        notOnTitle = "Not on yet",
        notOnBody = "Familiar's switch is still off. Open notification access again and turn it on.",
    )

    Ability.Files -> AbilityWords(
        tag = "Optional",
        tone = Tone.Neutral,
        title = "Let it use files",
        reason = "So Claude can open and save photos, downloads and documents on this phone.",
        steps = listOf(
            "Tap the button below.",
            when {
                // Android 11 and later: one switch on a settings page.
                !asksDirectly -> "Turn on \"Allow access to manage all files\"."
                // Android 8 to 10, after "don't ask again": the button opens the app page.
                refused -> "Tap Permissions, then Files, then Allow."
                else -> "Tap \"Allow\"."
            },
        ),
        reassurance = null,
        button = "Allow file access",
        done = "It can use files",
        notOnTitle = "Not allowed yet",
        notOnBody = "Claude can still use the phone, but it can't open or save files.",
    )

    Ability.Notes -> AbilityWords(
        tag = "Optional",
        tone = Tone.Neutral,
        title = "Let it leave you a note",
        reason = "So Claude can send you a notification when it finishes something or needs you.",
        steps = listOf(
            "Tap the button below.",
            // After a refusal for good the button opens Familiar's notification settings,
            // where there is a switch and no "Allow" to tap.
            if (refused) "Turn on notifications for Familiar." else "Tap \"Allow\".",
        ),
        reassurance = null,
        button = "Allow notes",
        done = "It can leave you notes",
        notOnTitle = "Not allowed yet",
        notOnBody = "Claude can still use the phone. It just can't send you notifications.",
    )
}

// ---------------------------------------------------------------------- ability page

/**
 * One ability's page: why, what to do, and a button that opens the right Android page.
 *
 * In setup it is a numbered step ([step] of [steps]); [standalone] is the same page
 * opened later to turn one thing on, without step text, progress or skip.
 *
 * [onNext] is Continue, Skip for now, and the automatic move 900 ms after the ability
 * turns on while this page is showing.
 */
@Composable
fun AbilityScreen(
    app: AppState,
    ability: Ability,
    standalone: Boolean,
    step: Int,
    steps: Int,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    val on = app.isOn(ability)
    // If the page is reached with the ability already on (Back from a later page), it
    // shows the tick and Continue but does not run away by itself. Deliberately not
    // saved: every arrival at the page has to ask this afresh.
    val enteredOn = remember { on }

    val permissions = remember(ability) { app.runtimePermissions(ability) }
    val asksDirectly = permissions.isNotEmpty()
    val restricted = app.mayBeRestricted(ability)
    // Phones whose own battery saver needs one more step after "Stay awake".
    val maker = if (ability == Ability.Awake) app.strictBatteryMaker() else null

    // True from the tap that opens an Android page until the owner is back and the result is known.
    var awaiting by rememberSaveable { mutableStateOf(false) }
    // He came back and it is still off: show the warning card.
    var cameBack by rememberSaveable { mutableStateOf(false) }
    // He refused Android's own question for good: the button has to open settings instead.
    var refused by rememberSaveable { mutableStateOf(false) }
    // Android 13+: the "Restricted setting" helper is showing in place of the steps.
    var helper by rememberSaveable { mutableStateOf(false) }
    // He opened Familiar's app page from the helper, and whether he has returned from it.
    var appPagePending by rememberSaveable { mutableStateOf(false) }
    var appPageVisited by rememberSaveable { mutableStateOf(false) }
    // Bumped to make the figure do its small hop.
    var hop by remember { mutableStateOf(0) }

    val words = wordsFor(ability, asksDirectly, refused)
    val helping = helper && restricted && !on
    val haptics = LocalHapticFeedback.current
    val next by rememberUpdatedState(onNext)
    val scroll = rememberScrollState()

    // Android's question for files (Android 8 to 10) and for notes. Its answer arrives here.
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        app.refresh()
        if (!app.isOn(ability)) {
            cameBack = true
            // Only meaningful right after a refusal, which is exactly now.
            if (app.refusedForGood(ability)) refused = true
        }
    }
    val askForScreenshots = rememberScreenshotConsent(app)

    // Opens whatever turns this ability on. Every route but Android's own question ends
    // with the owner coming back to the app, which the effect below waits for.
    val grant: () -> Unit = {
        when {
            ability == Ability.Pictures -> {
                awaiting = true
                askForScreenshots()
            }

            asksDirectly && !refused -> try {
                asker.launch(permissions)
            } catch (_: Exception) {
                app.say("Couldn't ask Android for that on this phone.")
            }

            else -> {
                awaiting = true
                // A refused question has no settings page of its own; the fallback page does the job.
                val opened = if (asksDirectly) app.openFallback(ability) else app.openSettings(ability) || app.openFallback(ability)
                if (!opened) {
                    awaiting = false
                    app.say("Couldn't open that on this phone.")
                }
            }
        }
    }
    val openAppPage: () -> Unit = {
        if (app.openAppPage()) appPagePending = true else app.say("Couldn't open that on this phone.")
    }

    // The owner is back from wherever the button sent him: look again, and if the
    // ability is still off say so (or, on Android 13+, explain "Restricted setting").
    LaunchedEffect(app.resumed) {
        if (!app.resumed) return@LaunchedEffect
        if (appPagePending) {
            appPagePending = false
            appPageVisited = true
        }
        if (awaiting) {
            delay(SETTLE_MS)
            app.refresh()
            awaiting = false
            if (!app.isOn(ability)) {
                if (restricted) helper = true else cameBack = true
            }
        }
    }

    // It turned on while this page was showing: one tick you can feel, a small hop, and
    // after a moment to enjoy it the app moves on by itself.
    LaunchedEffect(on) {
        if (on && !enteredOn) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            hop++
            // On phones with their own battery saver there is one more thing to read first.
            if (maker == null) {
                delay(DONE_HOLD_MS)
                next()
            }
        }
    }

    // The warning card arrives at the end of the page; bring it into view.
    val warn = cameBack && !on && !restricted
    LaunchedEffect(warn) {
        if (warn) {
            // After the card has finished growing, so that the end of the page is its end.
            delay(Motion.STANDARD + 50L)
            scroll.animateScrollTo(scroll.maxValue)
        }
    }

    val reveal = expandVertically(tween(Motion.STANDARD)) + fadeIn(tween(Motion.STANDARD))
    val conceal = shrinkVertically(tween(Motion.STANDARD)) + fadeOut(tween(Motion.QUICK))

    ScreenFrame(
        scrollState = scroll,
        top = {
            Column {
                TopRow(onBack = onBack, label = if (standalone) null else "Step $step of $steps")
                if (!standalone) ProgressPills(total = steps, current = step - 1)
            }
        },
        pinned = {
            Spacer(Modifier.height(Space.s))
            when {
                on -> PrimaryButton(text = "Continue", onClick = onNext)

                // The helper sends him to the app page first. Once he has been there the
                // buttons swap back, because the next thing to do is the switch itself.
                helping && !appPageVisited -> {
                    PrimaryButton(text = "Open Familiar's app page", onClick = openAppPage)
                    Spacer(Modifier.height(Space.xs))
                    SecondaryButton(text = words.button, onClick = grant, modifier = Modifier.fillMaxWidth())
                }

                helping -> {
                    PrimaryButton(text = words.button, onClick = grant)
                    Spacer(Modifier.height(Space.xs))
                    SecondaryButton(text = "Open Familiar's app page", onClick = openAppPage, modifier = Modifier.fillMaxWidth())
                }

                else -> {
                    PrimaryButton(text = words.button, onClick = grant)
                    // Android 13+ may show the switch greyed out. The helper appears by
                    // itself after one failed try; this is for the owner who can already
                    // see that it is blocked.
                    if (restricted && ability == Ability.Touch) {
                        QuietButton(text = "It's greyed out or blocked", onClick = { helper = true })
                    }
                }
            }
            // Everything but touch can be left for later; touch is what the app is for.
            if (!on && !standalone && ability != Ability.Touch) {
                QuietButton(text = "Skip for now", onClick = onNext)
            }
            Spacer(Modifier.height(Space.l))
        },
    ) {
        Spacer(Modifier.height(Space.l))
        FamiliarFigure(mood = Mood.Curious, size = 120.dp, hopKey = hop)
        Spacer(Modifier.height(Space.m))
        TagChip(text = words.tag, tone = words.tone)
        Spacer(Modifier.height(Space.xs))
        Text(
            text = words.title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(Space.xs))
        Text(
            text = words.reason,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Space.l))

        // What to do (or the "Restricted setting" helper in its place), while it is off.
        AnimatedVisibility(visible = !on, enter = reveal, exit = conceal) {
            AnimatedContent(
                targetState = helping,
                transitionSpec = { fadeIn(tween(Motion.STANDARD)) togetherWith fadeOut(tween(Motion.QUICK)) },
                label = "what to do",
            ) { showHelper ->
                if (showHelper) {
                    RestrictedHelper(ability = ability)
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Well {
                            words.steps.forEachIndexed { index, text ->
                                if (index > 0) Spacer(Modifier.height(Space.s))
                                NumberedStep(number = index + 1, text = text)
                            }
                        }
                        if (words.reassurance != null) {
                            Spacer(Modifier.height(Space.s))
                            Text(
                                text = words.reassurance,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // The tick, once it is on.
        AnimatedVisibility(visible = on, enter = reveal, exit = conceal) {
            Column(modifier = Modifier.fillMaxWidth()) {
                DoneRow(text = words.done, pop = !enteredOn && app.animations)
                if (maker != null) {
                    Spacer(Modifier.height(Space.m))
                    NoticeCard(
                        tone = Tone.Ember,
                        title = "One more thing on $maker phones",
                        body = "These phones have their own battery saver. Open Familiar's app page, tap Battery, and choose \"Unrestricted\" or \"No restrictions\".",
                    ) {
                        Spacer(Modifier.height(Space.s))
                        SecondaryButton(
                            text = "Open Familiar's app page",
                            onClick = { if (!app.openAppPage()) app.say("Couldn't open that on this phone.") },
                            // The usual soft violet would fight with the amber card.
                            container = MaterialTheme.colorScheme.surface,
                            content = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        // He came back and it is still off. A card on the page, never a dialog.
        AnimatedVisibility(visible = warn, enter = reveal, exit = conceal) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(Space.s))
                NoticeCard(
                    tone = Tone.Warning,
                    title = words.notOnTitle,
                    body = words.notOnBody,
                    icon = R.drawable.ic_warning,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}

/** The tick and the sentence that replace the steps once an ability is on. */
@Composable
private fun DoneRow(text: String, pop: Boolean) {
    // The tick springs up from nothing when the ability has just turned on; on a page
    // entered with it already on, it is simply there.
    val size = remember { Animatable(if (pop) 0f else 1f) }
    LaunchedEffect(Unit) {
        size.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 400f))
    }
    Row(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconCircle(
            icon = R.drawable.ic_check,
            modifier = Modifier.scale(size.value),
            size = 28.dp,
            iconSize = 16.dp,
            container = FamiliarTheme.colors.success,
            content = FamiliarTheme.colors.onSuccess,
        )
        Spacer(Modifier.width(Space.s))
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Android 13 and later grey out the Accessibility and notification-access switches of
 * apps that did not come from the Play Store. This card explains how to lift that. It
 * has the look of the warning card, laid out by hand so that the numbered rows get the
 * card's full width instead of sitting indented beside the icon.
 */
@Composable
private fun RestrictedHelper(ability: Ability) {
    // The same helper serves both switches; only the name of the page to go back to differs.
    val page = if (ability == Ability.Notifications) "notification access" else "Accessibility"
    val ink = Tone.Warning.content()
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = Radius.well,
        color = Tone.Warning.container(),
        contentColor = ink,
    ) {
        Column(modifier = Modifier.padding(Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_warning),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = FamiliarTheme.colors.warning,
                )
                Spacer(Modifier.width(Space.s))
                Text(
                    text = "Did Android say \"Restricted setting\"?",
                    style = MaterialTheme.typography.titleMedium,
                    color = ink,
                )
            }
            Spacer(Modifier.height(Space.xs))
            Text(
                text = "That's Android being careful with apps that didn't come from the Play Store. You can lift it in three taps.",
                style = MaterialTheme.typography.bodyMedium,
                color = ink,
            )
            Spacer(Modifier.height(Space.m))
            NumberedStep(number = 1, text = "Tap \"Open Familiar's app page\" below.", color = ink)
            Spacer(Modifier.height(Space.s))
            NumberedStep(
                number = 2,
                text = "Tap the three dots in the top corner, then \"Allow restricted settings\". Android may ask for your PIN or fingerprint.",
                color = ink,
            )
            Spacer(Modifier.height(Space.s))
            NumberedStep(number = 3, text = "Come back here and open $page again.", color = ink)
            Spacer(Modifier.height(Space.m))
            Text(
                text = "Can't see the three dots? Open $page, tap Familiar once, close the message, then try the app page again.",
                style = MaterialTheme.typography.bodySmall,
                color = ink,
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                text = "Wasn't blocked? Then the switch is just still off. Open $page and turn Familiar on.",
                style = MaterialTheme.typography.bodySmall,
                color = ink,
            )
        }
    }
}
