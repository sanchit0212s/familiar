package dev.familiar.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.familiar.app.Ability
import dev.familiar.app.ActivityLog
import dev.familiar.app.Hub
import dev.familiar.app.LinkStatus
import dev.familiar.app.R
import kotlinx.coroutines.delay

// Home: the screen the owner sees every day. It answers three questions in order: can
// Claude reach this phone right now, how do I stop it, and what has it been doing.

// --------------------------------------------------------------------------- status

/** The one thing Home can offer to fix, shown as a button under the status line. */
private enum class HomeFix(val label: String) {
    None(""),
    Touch("Turn it back on"),
    Connect("Finish connecting"),
    Retry("Try now"),
}

private class HomeStatus(val headline: String, val line: String, val fix: HomeFix)

/**
 * The status table: the first row that matches wins. The order is the same as
 * [AppState.mood], so the words and the character always agree.
 *
 * @param lastHere how long ago Claude last did something ("5 min ago"), or null if it never has.
 */
private fun homeStatus(app: AppState, lastHere: String?): HomeStatus = when {
    app.paused -> HomeStatus("Paused", "Claude can't use this phone until you resume.", HomeFix.None)
    !app.touchOn -> HomeStatus("Asleep", "Familiar can no longer see and touch the screen.", HomeFix.Touch)
    app.link == LinkStatus.NotSetUp ->
        HomeStatus("Not set up yet", "One step left: give Claude this phone's link.", HomeFix.Connect)
    app.link == LinkStatus.Offline -> HomeStatus(
        "Offline",
        "This phone isn't on the internet. Familiar will wake up by itself when it's back.",
        HomeFix.None,
    )
    app.link != LinkStatus.Connected -> HomeStatus(
        "Reconnecting…",
        "Trying to get back online. This usually sorts itself out within a minute.",
        HomeFix.Retry,
    )
    !app.everVisited -> HomeStatus(
        "Waiting for Claude",
        "This phone is ready, but Claude hasn't been introduced yet.",
        HomeFix.Connect,
    )
    app.working -> HomeStatus(
        "Working",
        // Between two steps nothing is running for a moment: show the step that just
        // ended rather than let the line blink empty.
        app.currentAction ?: app.feed.firstOrNull { !it.isEvent }?.line ?: "Working…",
        HomeFix.None,
    )
    lastHere == null -> HomeStatus("Awake", "Claude can reach this phone.", HomeFix.None)
    else -> HomeStatus("Awake", "Claude can reach this phone. Last here $lastHere.", HomeFix.None)
}

// Remembered facts about first contact (see FirstContactWatch below).
private const val FLAG_WAITING = "home_waiting"
private const val FLAG_GREETED = "first_greeted"

// --------------------------------------------------------------------------- screen

@Composable
fun HomeScreen(app: AppState, go: (Page) -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current

    val lastAt = app.lastActionAt
    val now = app.now
    val lastHere = remember(lastAt, now) { if (lastAt > 0L) feedLastHere(context, lastAt, now) else null }
    val status = homeStatus(app, lastHere)

    // Changing this number plays the star burst on the figure (with its own haptic tick).
    var celebrate by remember { mutableIntStateOf(0) }
    // The "first time" banner. Saved, so it is still there after a look at another page.
    var firstBanner by rememberSaveable { mutableStateOf(false) }
    // True once this showing of Home has seen "Claude has not been here with this key".
    var sawWaiting by remember { mutableStateOf(false) }

    // First contact and "Claude is back".
    //
    // Home is where the owner lands when he skips the last step of setup, so Claude's
    // first visit can happen while he is anywhere, or while the app is closed. A saved
    // flag remembers that Home was once shown still waiting; the next time Home sees
    // that Claude got through, it celebrates, exactly once.
    //
    // After a new key the same wait happens again, but then it is a return, not a first
    // time, and it is only announced if it happens while Home is open.
    val visited = app.everVisited
    LaunchedEffect(visited) {
        if (!visited) {
            sawWaiting = true
            if (!app.flag(FLAG_WAITING)) app.setFlag(FLAG_WAITING, true)
        } else {
            val wasWaiting = app.flag(FLAG_WAITING)
            if (wasWaiting) app.setFlag(FLAG_WAITING, false)
            val first = !app.flag(FLAG_GREETED)
            if (first) app.setFlag(FLAG_GREETED, true)
            // If the Success screen already celebrated this visit, its feed line is
            // there and Home has nothing to add.
            val celebrated = app.feed.any { it.tool == ActivityLog.FIRST }
            if (first && wasWaiting && !celebrated) {
                app.markFirstContact()
                firstBanner = true
                celebrate++
            } else if (!first && sawWaiting) {
                celebrate++
                app.say("Claude is back.")
            }
            sawWaiting = false
        }
    }
    // The banner is news, not a state: it steps aside by itself.
    LaunchedEffect(firstBanner) {
        if (firstBanner) {
            delay(10_000)
            firstBanner = false
        }
    }

    // Rows that are already in the feed when Home opens just appear; later ones unfold.
    val seen = remember { HashSet<Long>().apply { app.feed.forEach { add(it.id) } } }

    ScreenFrame(horizontalAlignment = Alignment.CenterHorizontally) {
        // 1. Header.
        Row(modifier = Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Familiar",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        // 2. The familiar itself.
        Spacer(Modifier.height(Space.xs))
        FamiliarFigure(
            mood = app.mood,
            size = 200.dp,
            celebrateKey = celebrate,
            twitchKey = app.newestId,
            tappable = true,
            description = status.headline,
        )

        // 3. The same truth in words.
        Spacer(Modifier.height(Space.m))
        Crossfade(
            targetState = status.headline,
            modifier = Modifier.fillMaxWidth(),
            animationSpec = tween(Motion.STANDARD),
            label = "headline",
        ) { headline ->
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Spacer(Modifier.height(6.dp))
        Crossfade(
            targetState = status.line,
            modifier = Modifier.fillMaxWidth(),
            animationSpec = tween(Motion.STANDARD),
            label = "line",
        ) { line ->
            // Always two lines tall, so the pause button below does not jump when a
            // short line ("Opening WhatsApp…") replaces a long one. The third line is
            // only a safety net for the longest sentence on the narrowest phones.
            Text(
                text = line,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 4. The fix, when there is one.
        AnimatedContent(
            targetState = status.fix,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { fadeIn(tween(Motion.STANDARD)) togetherWith fadeOut(tween(Motion.QUICK)) },
            contentAlignment = Alignment.Center,
            label = "fix",
        ) { fix ->
            if (fix == HomeFix.None) {
                Spacer(Modifier.fillMaxWidth())
            } else {
                Box(modifier = Modifier.fillMaxWidth().padding(top = Space.m), contentAlignment = Alignment.Center) {
                    SecondaryButton(
                        text = fix.label,
                        onClick = {
                            when (fix) {
                                HomeFix.Touch -> go(Page.AbilityPage(Ability.Touch))
                                HomeFix.Connect -> go(Page.Connect())
                                HomeFix.Retry -> app.retry()
                                HomeFix.None -> Unit
                            }
                        },
                    )
                }
            }
        }

        // 5. Pause. Always here, always the same size, acts at once.
        Spacer(Modifier.height(Space.l))
        HomePauseControl(
            paused = app.paused,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                app.setPaused(!app.paused)
            },
        )
        Spacer(Modifier.height(Space.xs))
        val pausedAt = app.pausedAt
        val since = remember(pausedAt, now) { if (pausedAt > 0L) feedSince(context, pausedAt, now) else null }
        Caption(
            text = when {
                !app.paused -> "Stops Claude straight away. Nothing new will start."
                since != null -> "Paused since $since."
                else -> "Paused since earlier."
            },
        )

        // 6. Things that need him, if any. Each brings its own 12dp of space, which with
        // the 4dp here makes 16dp under the caption.
        Spacer(Modifier.height(Space.xxs))
        HomeBanner(visible = firstBanner) {
            NoticeCard(tone = Tone.Ember, title = "Claude just used this phone for the first time.")
        }
        HomeBanner(visible = Ability.Pictures in app.lapsed) {
            NoticeCard(
                tone = Tone.Ember,
                title = "Screenshots are off since the phone restarted",
                body = "Claude can read words but can't see pictures.",
            ) {
                HomeBannerAction("Allow again") { go(Page.AbilityPage(Ability.Pictures)) }
            }
        }
        HomeBanner(visible = Ability.Awake in app.lapsed) {
            NoticeCard(
                tone = Tone.Ember,
                title = "Familiar might fall asleep",
                body = "Android can put it to sleep to save battery.",
            ) {
                HomeBannerAction("Keep it awake") { go(Page.AbilityPage(Ability.Awake)) }
            }
        }

        // 7. Recent activity.
        Spacer(Modifier.height(Space.section - Space.xxs))
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "What Claude's been doing",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (app.feed.size > 5) {
                // Pulled right by the button's own padding, so its text ends at the card's edge.
                QuietButton(text = "See all", onClick = { go(Page.Activity) }, modifier = Modifier.offset(x = 12.dp))
            }
        }
        Spacer(Modifier.height(Space.xs))
        FamiliarCard(padding = 0.dp) {
            val rows = app.feed.take(5)
            if (rows.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.card, vertical = Space.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = "Nothing yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(Space.xxs))
                    Text(
                        text = "Ask Claude to do something on this phone and each step shows up here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                rows.forEachIndexed { index, deed ->
                    key(deed.id) {
                        FeedEntering(id = deed.id, seen = seen) {
                            val target = feedNeedsPage(app, deed)
                            FeedRow(
                                deed = deed,
                                now = now,
                                divider = index < rows.lastIndex,
                                onClick = if (target != null) ({ go(target) }) else null,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.xs))
        Caption(text = "What Claude types is never shown here, only how much.")

        // 8. The rest of the app.
        Spacer(Modifier.height(Space.l))
        FamiliarCard(padding = 0.dp) {
            val onCount = app.on.size
            val total = app.abilities.size
            HomeNavRow(
                icon = R.drawable.ic_touch,
                title = "Abilities",
                summary = when {
                    !app.touchOn -> "Needs your attention"
                    onCount == total -> "All $total on"
                    else -> "$onCount of $total on"
                },
                summaryColor = if (app.touchOn) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                onClick = { go(Page.Abilities) },
            )
            FeedDivider(Modifier.padding(horizontal = Space.card))
            HomeNavRow(
                icon = R.drawable.ic_open,
                title = "Connection",
                summary = when (app.link) {
                    LinkStatus.Connected -> "Online"
                    LinkStatus.Connecting, LinkStatus.Retrying -> "Trying to reconnect"
                    LinkStatus.Offline -> "Offline"
                    LinkStatus.NotSetUp -> "Not set up"
                },
                summaryColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { go(Page.Connection()) },
            )
            FeedDivider(Modifier.padding(horizontal = Space.card))
            HomeNavRow(
                icon = R.drawable.ic_key,
                title = "Access key",
                summary = "Make a new one if your link got out",
                summaryColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { go(Page.Connection(toKey = true)) },
            )
        }

        // 9. Version.
        Spacer(Modifier.height(Space.l))
        Caption(
            text = "Familiar ${dev.familiar.app.BuildConfig.VERSION_NAME}",
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(Space.xl))
    }
}

// ---------------------------------------------------------------------------- parts

/**
 * The big pause pill. Soft violet "Pause Claude" while running; solid violet "Resume"
 * while paused, so the way back is the loudest thing on the screen.
 */
@Composable
private fun HomePauseControl(paused: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (paused) scheme.primary else scheme.primaryContainer,
        animationSpec = tween(Motion.STANDARD),
        label = "pauseContainer",
    )
    val content by animateColorAsState(
        targetValue = if (paused) scheme.onPrimary else scheme.onPrimaryContainer,
        animationSpec = tween(Motion.STANDARD),
        label = "pauseContent",
    )
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(64.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        // Nothing in the app casts a shadow.
        elevation = null,
        contentPadding = PaddingValues(horizontal = Space.l),
    ) {
        Icon(
            painter = painterResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(Space.s))
        Text(
            text = if (paused) "Resume" else "Pause Claude",
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp, lineHeight = 22.sp),
            maxLines = 1,
        )
    }
}

/** One attention banner that unfolds when it applies and folds away when it no longer does. */
@Composable
private fun HomeBanner(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(Motion.STANDARD)) + fadeIn(tween(Motion.STANDARD)),
        exit = shrinkVertically(tween(Motion.STANDARD)) + fadeOut(tween(Motion.QUICK)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(top = Space.s)) {
            content()
        }
    }
}

/** The Quiet action at the foot of a banner, pulled left so its words line up with the text above. */
@Composable
private fun HomeBannerAction(text: String, onClick: () -> Unit) {
    QuietButton(text = text, onClick = onClick, modifier = Modifier.offset(x = (-12).dp))
}

/** A row of the card at the bottom of Home: icon circle, title, one line, and an arrow. */
@Composable
private fun HomeNavRow(icon: Int, title: String, summary: String, summaryColor: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = Space.card, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconCircle(icon = icon)
        Spacer(Modifier.width(Space.m))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = summaryColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(Space.xs))
        Icon(
            painter = painterResource(R.drawable.ic_chevron),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
