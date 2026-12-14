package dev.familiar.app.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.familiar.app.Ability
import dev.familiar.app.ActivityLog
import dev.familiar.app.Deed
import dev.familiar.app.Phase
import dev.familiar.app.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// The activity feed: one row per thing Claude did, and the words for "when". Home shows
// the newest five rows in a card, Activity shows all of them, Success shows three.

// ----------------------------------------------------------------------------- rows

/**
 * One feed row as it sits inside a card: 20dp at the sides, a 32dp icon circle, one line
 * of text and the time. A running row gets ember colours and pulsing dots in place of
 * the time; a failed one is red; a refused one is amber with a pause mark.
 *
 * @param now the coarse clock ([AppState.now]) the time text is measured against.
 * @param divider draws the hairline under the row, inset so it starts under the text.
 * @param onClick makes the row tappable; null leaves it as plain text.
 */
@Composable
fun FeedRow(
    deed: Deed,
    now: Long,
    modifier: Modifier = Modifier,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    FeedLine(deed = deed, now = now, modifier = modifier, divider = divider, onClick = onClick, side = Space.card)
}

/**
 * The row itself, with the side padding left to the caller: 20dp inside a card
 * ([FeedRow]), none on the Activity page, where rows line up with the day headers.
 */
@Composable
internal fun FeedLine(
    deed: Deed,
    now: Long,
    modifier: Modifier,
    divider: Boolean,
    onClick: (() -> Unit)?,
    side: Dp,
) {
    val scheme = MaterialTheme.colorScheme
    val extra = FamiliarTheme.colors
    // The circle's colour says how the step went before a word is read.
    val (container, ink) = when {
        deed.phase == Phase.Running -> extra.emberContainer to extra.onEmberContainer
        deed.phase == Phase.Failed -> scheme.errorContainer to scheme.onErrorContainer
        deed.phase == Phase.Blocked -> extra.warningContainer to extra.onWarningContainer
        deed.tool == ActivityLog.FIRST -> extra.success to extra.onSuccess
        else -> scheme.surfaceContainer to scheme.onSurfaceVariant
    }
    val icon = if (deed.phase == Phase.Blocked) R.drawable.ic_pause else iconRes(deed.icon)
    val context = LocalContext.current
    val time = remember(deed.at, now) { feedTime(context, deed.at, now) }
    // "Claude needed "See and touch the screen", which is off" names the ability at its
    // far end, and is the one row you act on: it may wrap rather than lose the name.
    val lines = if (deed.tool == ActivityLog.NEEDS) 2 else 1

    Column(modifier = modifier.fillMaxWidth()) {
        val press = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(press)
                .heightIn(min = 56.dp)
                .padding(horizontal = side, vertical = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconCircle(icon = icon, size = 32.dp, iconSize = 18.dp, container = container, content = ink)
            Spacer(Modifier.width(Space.m))
            Text(
                text = deed.line,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(Space.s))
            if (deed.phase == Phase.Running) {
                PulsingDots()
            } else {
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (divider) {
            // Starts under the text: side padding + 32dp circle + 16dp gap (68dp in a card).
            FeedDivider(Modifier.padding(start = side + 48.dp))
        }
    }
}

/** A 1dp line in the divider colour. */
@Composable
internal fun FeedDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

/**
 * Lets a new feed row unfold into place (fade and grow, 300 ms) while rows that were
 * already there simply appear. [seen] holds the ids that have been shown before; the
 * caller remembers it, starting with every id in the feed when the screen opened.
 */
@Composable
internal fun FeedEntering(id: Long, seen: MutableSet<Long>, content: @Composable () -> Unit) {
    val animated = LocalAnimations.current
    val state = remember(id) {
        MutableTransitionState(!animated || id in seen).apply { targetState = true }
    }
    // Remembered after the first draw, so a row that scrolls away and back does not unfold again.
    SideEffect { seen.add(id) }
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn(tween(Motion.STANDARD)) +
            expandVertically(tween(Motion.STANDARD, easing = FastOutSlowInEasing)),
    ) {
        content()
    }
}

/**
 * Where a tap on this row leads, or null if nowhere. Only the "Claude needed …, which
 * is off" row leads somewhere: to the page that turns that ability on.
 */
internal fun feedNeedsPage(app: AppState, deed: Deed): Page? {
    if (deed.tool != ActivityLog.NEEDS) return null
    val ability = Ability.fromKey(deed.detail) ?: return null
    return if (ability in app.abilities) Page.AbilityPage(ability) else null
}

// ---------------------------------------------------------------------------- times

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 86_400_000L

/** Midnight at the start of the day [at] falls on, in the phone's time zone. */
internal fun feedDayStart(at: Long): Long {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = at
    calendar.set(Calendar.HOUR_OF_DAY, 0)
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
}

/** 0 for today, 1 for yesterday, and so on. Rounded, because a day is 23 or 25 hours when the clocks change. */
internal fun feedDaysAgo(at: Long, now: Long): Int =
    Math.round((feedDayStart(now) - feedDayStart(at)) / DAY_MS.toDouble()).toInt()

/** "14:32" or "2:32 pm", whichever the phone is set to. */
internal fun feedClock(context: Context, at: Long): String =
    android.text.format.DateFormat.getTimeFormat(context).format(Date(at))

private fun feedDate(at: Long, pattern: String): String =
    SimpleDateFormat(pattern, Locale.getDefault()).format(Date(at))

/** The time at the end of a feed row: "Just now", "5 min ago", "14:32", "3 Dec, 14:32". */
internal fun feedTime(context: Context, at: Long, now: Long): String {
    val age = now - at
    return when {
        age < MINUTE_MS -> "Just now"
        age < HOUR_MS -> "${age / MINUTE_MS} min ago"
        feedDaysAgo(at, now) == 0 -> feedClock(context, at)
        else -> "${feedDate(at, "d MMM")}, ${feedClock(context, at)}"
    }
}

/** A clock time today, a date and time before that: for "Paused since {time}." */
internal fun feedSince(context: Context, at: Long, now: Long): String =
    if (feedDaysAgo(at, now) == 0) feedClock(context, at) else "${feedDate(at, "d MMM")}, ${feedClock(context, at)}"

/**
 * When Claude was last here, to finish the sentence "Last here …": "just now",
 * "5 min ago", "today at 14:32", "yesterday", "on 3 December".
 */
internal fun feedLastHere(context: Context, at: Long, now: Long): String {
    val age = now - at
    return when {
        age < MINUTE_MS -> "just now"
        age < HOUR_MS -> "${age / MINUTE_MS} min ago"
        feedDaysAgo(at, now) == 0 -> "today at ${feedClock(context, at)}"
        feedDaysAgo(at, now) == 1 -> "yesterday"
        else -> "on ${feedDate(at, "d MMMM")}"
    }
}

/** The header over one day of the Activity list: "Today", "Yesterday", "3 December". */
internal fun feedDayLabel(at: Long, now: Long): String = when (feedDaysAgo(at, now)) {
    0 -> "Today"
    1 -> "Yesterday"
    else -> feedDate(at, "d MMMM")
}
