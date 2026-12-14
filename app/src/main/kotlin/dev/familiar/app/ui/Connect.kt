package dev.familiar.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.familiar.app.LinkStatus
import dev.familiar.app.Phase
import dev.familiar.app.R
import kotlinx.coroutines.delay

// Giving Claude this phone's link, and the moment Claude first gets through.

/** How long the strip says "Claude just said hello." before the Success screen fades in. */
private const val HELLO_MS = 300L

/** How long a freshly saved bridge address gets to connect before the card says it can't be reached. */
private const val BRIDGE_PATIENCE_MS = 8000L

/** On Success, actions older than this before the screen opened are history, not "happening now". */
private const val RECENT_MS = 10 * 60_000L

// --------------------------------------------------------------------------- connect

/** What the strip pinned to the bottom of Connect is saying. */
private enum class Listening { Hello, Paused, NotOnline, BeenHere, Waiting }

/**
 * The three steps for adding this phone to Claude, with a strip at the bottom that
 * shows whether Claude has got through yet.
 *
 * [setup] is true as the last step of setup. [onContact] is called when Claude reaches
 * the phone: in setup whenever that is so, otherwise only if it happened while this
 * screen was open (which is what follows a new key).
 */
@Composable
fun ConnectScreen(app: AppState, setup: Boolean, onBack: () -> Unit, onLater: () -> Unit, onContact: () -> Unit) {
    // Whether Claude had already been here when this screen opened decides both what the
    // strip says and whether a visit is news.
    val visitedOnEntry = remember { app.everVisited }
    var hello by remember { mutableStateOf(false) }
    val contact by rememberUpdatedState(onContact)
    LaunchedEffect(app.everVisited) {
        if (!app.everVisited) return@LaunchedEffect
        if (!visitedOnEntry) {
            // Claude got through while the owner was watching: let the strip say so first.
            hello = true
            delay(HELLO_MS)
            contact()
        } else if (setup) {
            // Setup was waiting for exactly this and it has already happened.
            contact()
        }
    }

    // Until a bridge address exists there is no link to hand out, so the bridge card
    // comes first. Once it has been used it stays, collapsed, for as long as this screen
    // is open, so the owner can see it was saved and can change it.
    val needsBridge = app.link == LinkStatus.NotSetUp
    var bridgeUsed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(needsBridge) {
        if (needsBridge) bridgeUsed = true
    }

    val listening = when {
        hello -> Listening.Hello
        app.paused -> Listening.Paused
        app.link != LinkStatus.Connected -> Listening.NotOnline
        visitedOnEntry && !setup -> Listening.BeenHere
        else -> Listening.Waiting
    }
    val haptics = LocalHapticFeedback.current

    ScreenFrame(
        top = { TopRow(onBack = onBack, label = if (setup) "Last step" else null) },
        strip = {
            ListeningStrip(
                state = listening,
                onResume = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    app.setPaused(false)
                },
            )
        },
        stripColor = if (hello) FamiliarTheme.colors.successContainer else MaterialTheme.colorScheme.surface,
    ) {
        Text(
            text = "Introduce it to Claude",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(Space.xs))
        Text(
            text = "Give Claude this phone's link. You only do this once.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Space.m))

        // The pill draws nothing while there is no address; the bridge card stands in for it.
        if (!needsBridge) {
            LinkStatusPill(app)
            Spacer(Modifier.height(Space.cards))
        }
        if (needsBridge || bridgeUsed) {
            BridgeCard(app)
            Spacer(Modifier.height(Space.cards))
        }

        // Without an address the steps cannot be followed yet: shown faintly, and not pressable.
        val fade by animateFloatAsState(if (needsBridge) 0.4f else 1f, tween(Motion.STANDARD), label = "steps")
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().alpha(fade),
                verticalArrangement = Arrangement.spacedBy(Space.cards),
            ) {
                StepCard(number = 1, title = "Copy this phone's link", done = app.linkCopied) {
                    LinkShare(app)
                }
                StepCard(number = 2, title = "Add it in Claude") {
                    NumberedStep(number = 1, text = "Open Claude and go to Settings, then Connectors.")
                    Spacer(Modifier.height(Space.s))
                    NumberedStep(number = 2, text = "Tap \"Add custom connector\".")
                    Spacer(Modifier.height(Space.s))
                    NumberedStep(number = 3, text = "Name it \"My phone\", paste the link, and tap Add.")
                    Spacer(Modifier.height(Space.m))
                    SecondaryButton(
                        text = "Open Claude settings",
                        onClick = { app.openClaudeSettings() },
                        icon = R.drawable.ic_open,
                    )
                    Spacer(Modifier.height(Space.s))
                    Text(
                        text = "Easiest on a computer: send yourself the link, then follow these steps there.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StepCard(number = 3, title = "Say hello") {
                    Text(
                        text = "In a new chat, ask Claude:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(Space.xs))
                    QuoteBox(app)
                }
            }
            if (needsBridge) {
                // An invisible sheet over the cards that takes the touches meant for them.
                // It does not consume them, so the page still scrolls under a finger here.
                Box(modifier = Modifier.matchParentSize().pointerInput(Unit) { })
            }
        }

        Spacer(Modifier.height(Space.cards))
        ClaudeCodeSection(app)

        if (setup) {
            Spacer(Modifier.height(Space.xs))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton(text = "I'll do this later", onClick = onLater)
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}

/** One of the three numbered cards. When [done], the number becomes a green tick. */
@Composable
private fun StepCard(
    number: Int,
    title: String,
    done: Boolean = false,
    content: @Composable () -> Unit,
) {
    FamiliarCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Crossfade(targetState = done, animationSpec = tween(Motion.STANDARD), label = "step number") { ticked ->
                if (ticked) {
                    IconCircle(
                        icon = R.drawable.ic_check,
                        size = 28.dp,
                        iconSize = 16.dp,
                        container = FamiliarTheme.colors.success,
                        content = FamiliarTheme.colors.onSuccess,
                    )
                } else {
                    NumberCircle(number = number, size = 28.dp)
                }
            }
            Spacer(Modifier.width(Space.s))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(Space.m))
        content()
    }
}

/**
 * The strip pinned under Connect: the familiar at 48dp, a title and one line. It is
 * the honest answer to "has Claude got through yet?".
 */
@Composable
private fun ListeningStrip(state: Listening, onResume: () -> Unit) {
    // Hello only shows for a moment, so it has to arrive faster than the other changes.
    val speed = if (state == Listening.Hello) Motion.QUICK else Motion.STANDARD
    Crossfade(targetState = state, animationSpec = tween(speed), label = "listening") { shown ->
        val mood = when (shown) {
            Listening.Paused -> Mood.Paused
            Listening.NotOnline -> Mood.Asleep
            else -> Mood.Awake
        }
        val title = when (shown) {
            Listening.Hello -> "Claude just said hello."
            Listening.Paused -> "Familiar is paused"
            Listening.NotOnline -> "Not online yet"
            Listening.BeenHere -> "Claude has been here before"
            Listening.Waiting -> "Listening for Claude"
        }
        val line = when (shown) {
            Listening.Hello -> null
            Listening.Paused -> "Claude can't get through while it's paused."
            Listening.NotOnline -> "Finish getting this phone online first."
            Listening.BeenHere -> "These steps are here if you need to add it again."
            Listening.Waiting -> "This page changes the moment Claude gets through."
        }
        val onGreen = shown == Listening.Hello
        val titleColor = if (onGreen) FamiliarTheme.colors.onSuccessContainer else MaterialTheme.colorScheme.onSurface
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // A still pose without its glow: at this size motion would only be noise.
            FamiliarFigure(mood = mood, size = 48.dp, still = true, glow = false)
            Spacer(Modifier.width(Space.m))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = titleColor,
                        // Read out when it changes: this is the news the owner is waiting for.
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (shown == Listening.Waiting) {
                        Spacer(Modifier.width(Space.xs))
                        PulsingDots()
                    }
                }
                if (line != null) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (shown == Listening.Paused) {
                QuietButton(text = "Resume", onClick = onResume)
            }
        }
    }
}

// ----------------------------------------------------------------------- bridge card

/**
 * Asks for the bridge address on a build that came without one. Once an address is
 * saved it folds down to a single row that can open it again.
 *
 * What the owner types is kept here and only here; the once-a-second refresh never
 * writes into the field.
 */
@Composable
private fun BridgeCard(app: AppState) {
    var text by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    // The owner pressed Change on the folded row.
    var changing by rememberSaveable { mutableStateOf(false) }
    // Counts successful saves; each one starts the wait for "can't reach that address".
    var saves by rememberSaveable { mutableStateOf(0) }
    var unreachable by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    val editing = app.link == LinkStatus.NotSetUp || changing

    LaunchedEffect(saves) {
        unreachable = false
        if (saves > 0) {
            delay(BRIDGE_PATIENCE_MS)
            unreachable = true
        }
    }

    val save: () -> Unit = {
        if (app.saveBridgeAddress(text)) {
            error = false
            changing = false
            saves++
            // Puts the keyboard away so the steps underneath can be seen.
            focus.clearFocus()
        } else {
            error = true
        }
    }

    // Padding is applied per state: the folded row is much shallower than the open card.
    FamiliarCard(padding = 0.dp) {
        AnimatedContent(
            targetState = editing,
            transitionSpec = { fadeIn(tween(Motion.STANDARD)) togetherWith fadeOut(tween(Motion.QUICK)) },
            label = "bridge",
        ) { open ->
            if (open) {
                Column(modifier = Modifier.fillMaxWidth().padding(Space.card)) {
                    Text(
                        text = "Where should Claude find this phone?",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = "Familiar needs the web address of your bridge, the small go-between that passes Claude's requests to this phone. Whoever set this up for you will have it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Space.m))
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            // The complaint was about the old text.
                            error = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Bridge address") },
                        placeholder = { Text("https://") },
                        isError = error,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                        singleLine = true,
                        shape = Radius.well,
                    )
                    if (error) {
                        Spacer(Modifier.height(Space.xxs))
                        Text(
                            text = AppState.BRIDGE_ERROR,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Spacer(Modifier.height(Space.m))
                    PrimaryButton(text = "Save", onClick = save)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = Space.card, end = Space.xs, top = Space.xs, bottom = Space.xs),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = FamiliarTheme.colors.success,
                        )
                        Spacer(Modifier.width(Space.s))
                        Text(
                            text = "Bridge address saved",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        QuietButton(
                            text = "Change",
                            onClick = {
                                // Start from the address in use if the field has lost it (the app was restarted).
                                if (text.isBlank()) text = app.customRelayUrl
                                changing = true
                            },
                        )
                    }
                    if (unreachable && app.link != LinkStatus.Connected) {
                        Text(
                            text = "Can't reach that address yet. Check it's typed correctly and that this phone is online.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = FamiliarTheme.colors.warning,
                            modifier = Modifier
                                .padding(end = Space.s, bottom = Space.xs)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------------------------- success

/**
 * Claude has reached this phone for the first time. The familiar celebrates, and if
 * Claude is already doing things they appear here as they happen. [onDone] only
 * navigates; the shell finishes setup.
 */
@Composable
fun SuccessScreen(app: AppState, onDone: () -> Unit) {
    // "Happening now" must not show last week's actions (this screen also follows a new
    // key on a phone with history), so only what is recent as of opening counts.
    val since = rememberSaveable { System.currentTimeMillis() - RECENT_MS }
    val latest = app.feed
        .filter { !it.isEvent && (it.phase == Phase.Running || it.at >= since) }
        .take(3)

    ScreenFrame(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        pinned = {
            Spacer(Modifier.height(Space.s))
            PrimaryButton(text = "Done", onClick = onDone)
            Spacer(Modifier.height(Space.l))
        },
    ) {
        Spacer(Modifier.height(Space.l))
        // Plays the celebration once (with its own haptic), then shows the real mood.
        FamiliarFigure(mood = Mood.Celebrate, size = 220.dp, settle = app.mood, twitchKey = app.newestId)
        Spacer(Modifier.height(Space.xl))
        Text(
            text = "Claude is here",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(Space.s))
        Text(
            text = "Claude can now reach this phone. Ask it for something and watch.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.l))
        // Padding is applied per state: feed rows run the full width of the card.
        FamiliarCard(padding = 0.dp) {
            AnimatedContent(
                targetState = latest.isNotEmpty(),
                transitionSpec = { fadeIn(tween(Motion.STANDARD)) togetherWith fadeOut(tween(Motion.QUICK)) },
                label = "first actions",
            ) { busy ->
                if (busy) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Happening now",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = Space.card, end = Space.card, top = Space.card, bottom = Space.xs),
                        )
                        latest.forEachIndexed { index, deed ->
                            key(deed.id) {
                                FeedRow(deed = deed, now = app.now, divider = index < latest.size - 1)
                            }
                        }
                        Spacer(Modifier.height(Space.xs))
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth().padding(Space.card)) {
                        Text(
                            text = "Try asking Claude:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(Space.xs))
                        QuoteBox(app)
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.l))
    }
}
