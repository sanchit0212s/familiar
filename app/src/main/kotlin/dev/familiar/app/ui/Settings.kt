package dev.familiar.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.familiar.app.Ability
import dev.familiar.app.Deed
import dev.familiar.app.R

// The three pages behind Home's bottom card: what Claude may do (Abilities), how it
// reaches the phone (Connection), and everything it has done (Activity).

// The opening and closing of extra lines inside a row, the same everywhere on these pages.
private val settingsReveal = expandVertically(tween(Motion.STANDARD)) + fadeIn(tween(Motion.STANDARD))
private val settingsHide = shrinkVertically(tween(Motion.STANDARD)) + fadeOut(tween(Motion.QUICK))

/** A page title with the standard 8dp above the body text that follows. */
@Composable
private fun SettingsTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

// ======================================================================== Abilities

private fun abilityIcon(ability: Ability): Int = when (ability) {
    Ability.Touch -> R.drawable.ic_touch
    Ability.Pictures -> R.drawable.ic_eye
    Ability.Awake -> R.drawable.ic_bolt
    Ability.Notifications -> R.drawable.ic_bell
    Ability.Files -> R.drawable.ic_folder
    Ability.Notes -> R.drawable.ic_chat
}

/** The line under an ability's name. [lapsed] = it was on once and Android turned it off. */
private fun abilityLine(ability: Ability, lapsed: Boolean): String = when (ability) {
    Ability.Touch -> "Needed for everything Claude does."
    Ability.Pictures ->
        if (lapsed) "Android turned this off when the phone restarted." else "Lets Claude see pictures, not just words."
    Ability.Awake -> "Keeps Claude able to reach the phone."
    Ability.Notifications -> "For sign-in codes and new messages."
    Ability.Files -> "Photos, downloads and documents."
    Ability.Notes -> "Notifications from Claude."
}

@Composable
fun AbilitiesScreen(app: AppState, onBack: () -> Unit, go: (Page) -> Unit) {
    // The key of the one row whose "how to turn this off" line is open; "" for none.
    var open by rememberSaveable { mutableStateOf("") }

    ScreenFrame(top = { TopRow(onBack = onBack) }) {
        SettingsTitle("Abilities")
        Spacer(Modifier.height(Space.xs))
        Text(
            text = "What Claude is allowed to do on this phone.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Space.l))

        FamiliarCard(padding = 0.dp) {
            // Setup order already puts "See and touch the screen" first, which is where
            // it has to be when it is the one thing that is broken.
            val list = app.abilities
            list.forEachIndexed { index, ability ->
                AbilityRow(
                    ability = ability,
                    on = app.isOn(ability),
                    lapsed = ability in app.lapsed,
                    open = open == ability.key,
                    onToggle = { open = if (open == ability.key) "" else ability.key },
                    onTurnOn = { go(Page.AbilityPage(ability)) },
                    onOpenSettings = {
                        if (!app.openFallback(ability)) app.say("Couldn't open that on this phone.")
                    },
                )
                if (index < list.lastIndex) FeedDivider(Modifier.padding(horizontal = Space.card))
            }
        }

        Spacer(Modifier.height(Space.l))
        Well(padding = Space.m) {
            Text(text = "What Claude can't do", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Space.xxs))
            Text(
                text = "Unlock the phone if it has a PIN. See inside apps that block screenshots, like banking apps. " +
                    "Do anything while Familiar is paused.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(Space.xl))
    }
}

/**
 * One ability: what it is, and either a tick or a "Turn on" button. A row that is on
 * can be tapped to learn how to turn it off, which only Android's settings can do.
 */
@Composable
private fun AbilityRow(
    ability: Ability,
    on: Boolean,
    lapsed: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    onTurnOn: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // Without this one nothing works, so its row is the only one that turns red.
    val broken = ability == Ability.Touch && !on
    val tint by animateColorAsState(
        targetValue = if (broken) scheme.errorContainer else scheme.surface,
        animationSpec = tween(Motion.STANDARD),
        label = "abilityTint",
    )
    val titleColor = if (broken) scheme.onErrorContainer else scheme.onSurface
    val lineColor = if (broken) scheme.onErrorContainer else scheme.onSurfaceVariant

    Column(modifier = Modifier.fillMaxWidth().background(tint)) {
        val press = if (on) {
            Modifier.clickable(onClickLabel = if (open) "Close" else "Open", onClick = onToggle)
        } else {
            Modifier
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(press)
                .heightIn(min = 76.dp)
                .padding(horizontal = Space.card, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconCircle(
                icon = abilityIcon(ability),
                container = if (broken) scheme.error else scheme.primaryContainer,
                content = if (broken) scheme.onError else scheme.onPrimaryContainer,
            )
            Spacer(Modifier.width(Space.m))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = ability.title, style = MaterialTheme.typography.titleMedium, color = titleColor)
                Text(
                    text = abilityLine(ability, lapsed && !on),
                    style = MaterialTheme.typography.bodyMedium,
                    color = lineColor,
                )
            }
            Spacer(Modifier.width(Space.s))
            if (on) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = FamiliarTheme.colors.success,
                )
                Spacer(Modifier.width(Space.xxs))
                Text(
                    text = "On",
                    style = MaterialTheme.typography.labelMedium,
                    color = FamiliarTheme.colors.success,
                )
            } else {
                SecondaryButton(text = "Turn on", onClick = onTurnOn, height = 40.dp)
            }
        }
        AnimatedVisibility(visible = on && open, enter = settingsReveal, exit = settingsHide) {
            // Indented to start under the name: side padding + 40dp circle + 16dp gap.
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = Space.card + 56.dp, end = Space.card, bottom = Space.xs),
            ) {
                Text(
                    text = "To turn this off, use Android's settings.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                QuietButton(text = "Open settings", onClick = onOpenSettings, modifier = Modifier.offset(x = (-12).dp))
            }
        }
    }
}

// ======================================================================= Connection

@Composable
fun ConnectionScreen(app: AppState, toKey: Boolean, onBack: () -> Unit, go: (Page) -> Unit) {
    val scroll = rememberScrollState()
    val animated = LocalAnimations.current

    // Opened from Home's "Access key" row: bring that card into view, once. Where it
    // sits is only known after the page has been laid out.
    var keyCardTop by remember { mutableIntStateOf(-1) }
    var broughtIntoView by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(keyCardTop) {
        if (toKey && !broughtIntoView && keyCardTop >= 0) {
            broughtIntoView = true
            if (animated) scroll.animateScrollTo(keyCardTop) else scroll.scrollTo(keyCardTop)
        }
    }

    var confirmNewKey by rememberSaveable { mutableStateOf(false) }

    ScreenFrame(top = { TopRow(onBack = onBack) }, scrollState = scroll) {
        SettingsTitle("Connection")
        Spacer(Modifier.height(Space.m))

        // 1. Is this phone online?
        LinkStatusPill(app)
        Spacer(Modifier.height(Space.cards))

        // 2. The link.
        FamiliarCard(padding = 0.dp) {
            Column(modifier = Modifier.fillMaxWidth().padding(Space.card)) {
                Text(text = "This phone's link", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(Space.s))
                LinkShare(app)
            }
            FeedDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { go(Page.Connect()) }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = Space.card),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Show the steps again",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    painter = painterResource(R.drawable.ic_chevron),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 3. The other way in.
        Spacer(Modifier.height(Space.cards))
        ClaudeCodeSection(app)

        // 4. The key.
        Spacer(Modifier.height(Space.cards))
        FamiliarCard(
            modifier = Modifier.onGloballyPositioned { keyCardTop = it.positionInParent().y.toInt() },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_key),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(Space.s))
                Text(text = "Access key", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(Space.xs))
            Text(
                text = "Think someone else has your link? Make a new key and the old link stops working.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.m))
            SecondaryButton(
                text = "Make a new key",
                onClick = { confirmNewKey = true },
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        }

        // 5. For whoever runs the bridge.
        Spacer(Modifier.height(Space.cards))
        Collapsible(title = "Advanced") {
            BridgeAddressEditor(app)
        }
        Spacer(Modifier.height(Space.xl))
    }

    if (confirmNewKey) {
        AlertDialog(
            onDismissRequest = { confirmNewKey = false },
            confirmButton = {
                QuietButton(
                    text = "Make a new key",
                    onClick = {
                        confirmNewKey = false
                        app.makeNewKey()
                        // Straight to the steps: the new link has to be given to Claude again.
                        go(Page.Connect())
                        app.say("New key made. The old link no longer works.")
                    },
                    color = MaterialTheme.colorScheme.error,
                )
            },
            dismissButton = { QuietButton(text = "Cancel", onClick = { confirmNewKey = false }) },
            title = { Text("Make a new key?") },
            text = {
                Text(
                    "The old link stops working straight away. In Claude, remove \"My phone\" from your " +
                        "connectors and add it again with the new link.",
                )
            },
            shape = Radius.dialog,
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            tonalElevation = 0.dp,
        )
    }
}

/**
 * The inside of "Advanced": the bridge address, for the rare owner who runs his own.
 * What is typed stays in the field until it is saved; the once-a-second check never
 * writes over it.
 */
@Composable
private fun BridgeAddressEditor(app: AppState) {
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf(app.customRelayUrl) }
    var error by rememberSaveable { mutableStateOf(false) }

    val save: () -> Unit = {
        if (app.saveBridgeAddress(text)) {
            error = false
            focus.clearFocus()
            app.say("Saved. Reconnecting…")
        } else {
            error = true
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            error = false
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Bridge address") },
        placeholder = { Text("https://") },
        supportingText = if (error) {
            { Text(AppState.BRIDGE_ERROR) }
        } else {
            null
        },
        isError = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save() }),
        singleLine = true,
        shape = Radius.well,
    )
    Spacer(Modifier.height(Space.s))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xxs)) {
        SecondaryButton(text = "Save", onClick = { save() })
        if (app.customRelayUrl.isNotEmpty() && app.hasBuiltInAddress) {
            QuietButton(
                text = "Use the built-in address",
                onClick = {
                    app.useBuiltInAddress()
                    text = ""
                    error = false
                    focus.clearFocus()
                    app.say("Saved. Reconnecting…")
                },
            )
        }
    }
}

// ========================================================================= Activity

/** One line of the Activity list: a day header, or a feed row with what surrounds it. */
private sealed class ActivityEntry(val key: String) {
    class Day(val label: String, val first: Boolean, anchor: Long) : ActivityEntry("day:$anchor")

    /**
     * @param newVisit more than two minutes passed since the row above: a gap and a line
     *   go before it, so each of Claude's visits reads as one group.
     * @param divider the inset hairline under the row; left out at the end of a group.
     */
    class Step(val deed: Deed, val newVisit: Boolean, val divider: Boolean) : ActivityEntry("step:${deed.id}")
}

private const val VISIT_GAP_MS = 120_000L

/** Turns the feed (newest first) into days, visits and rows. */
private fun activityEntries(feed: List<Deed>, now: Long): List<ActivityEntry> {
    val out = ArrayList<ActivityEntry>(feed.size + 8)
    for (index in feed.indices) {
        val deed = feed[index]
        val day = feedDayStart(deed.at)
        val above = feed.getOrNull(index - 1)
        val below = feed.getOrNull(index + 1)
        val sameDayAbove = above != null && feedDayStart(above.at) == day
        val sameDayBelow = below != null && feedDayStart(below.at) == day
        if (!sameDayAbove) {
            // Keyed by its first row, not its date: around midnight a running action can
            // put the same date in the list twice, and list keys must never repeat.
            out.add(ActivityEntry.Day(feedDayLabel(deed.at, now), first = index == 0, anchor = deed.id))
        }
        val newVisit = sameDayAbove && above != null && Math.abs(above.at - deed.at) > VISIT_GAP_MS
        val endsVisit = !sameDayBelow || (below != null && Math.abs(deed.at - below.at) > VISIT_GAP_MS)
        out.add(ActivityEntry.Step(deed, newVisit = newVisit, divider = !endsVisit))
    }
    return out
}

@Composable
fun ActivityScreen(app: AppState, onBack: () -> Unit, go: (Page) -> Unit) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    // The id of the one "Ran a command" row that is open; 0 for none.
    var openCommand by rememberSaveable { mutableStateOf(0L) }

    val feed = app.feed
    val now = app.now
    // Day headers only change at midnight, so the list is rebuilt when the feed or the date does.
    val today = feedDayStart(now)
    val entries = remember(feed, today) { activityEntries(feed, now) }
    val seen = remember { HashSet<Long>().apply { feed.forEach { add(it.id) } } }

    ScreenFrame(
        top = {
            TopRow(
                onBack = onBack,
                action = {
                    QuietButton(text = "Clear", onClick = { confirmClear = true }, enabled = feed.isNotEmpty())
                },
            )
        },
        // The list scrolls by itself.
        scrollState = null,
    ) {
        SettingsTitle("Activity")
        Spacer(Modifier.height(Space.xs))

        if (feed.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FamiliarFigure(mood = app.mood, size = 120.dp)
                Spacer(Modifier.height(Space.m))
                Text(
                    text = "Nothing yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                // Lifts the pair a little above true centre, where it looks centred.
                Spacer(Modifier.height(Space.xxl))
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = Space.xl),
            ) {
                items(items = entries, key = { it.key }) { entry ->
                    when (entry) {
                        is ActivityEntry.Day -> Text(
                            text = entry.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = if (entry.first) Space.xs else Space.l, bottom = Space.xs),
                        )

                        is ActivityEntry.Step -> FeedEntering(id = entry.deed.id, seen = seen) {
                            ActivityStep(
                                app = app,
                                entry = entry,
                                now = now,
                                open = openCommand == entry.deed.id,
                                onToggle = { openCommand = if (openCommand == entry.deed.id) 0L else entry.deed.id },
                                go = go,
                            )
                        }
                    }
                }
                item(key = "footer") {
                    Text(
                        text = "Familiar keeps the last 200 actions on this phone. What Claude typed is never recorded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = Space.l),
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            confirmButton = {
                QuietButton(
                    text = "Clear",
                    onClick = {
                        confirmClear = false
                        openCommand = 0L
                        app.clearActivity()
                    },
                    color = MaterialTheme.colorScheme.error,
                )
            },
            dismissButton = { QuietButton(text = "Cancel", onClick = { confirmClear = false }) },
            title = { Text("Clear activity?") },
            text = { Text("This only clears the list. It doesn't change what Claude can do.") },
            shape = Radius.dialog,
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            tonalElevation = 0.dp,
        )
    }
}

/**
 * One row of the Activity list. Two kinds can be tapped: "Ran a command" opens to show
 * the command (the only place it is ever shown), and "Claude needed …, which is off"
 * leads to the page that turns that ability on.
 */
@Composable
private fun ActivityStep(
    app: AppState,
    entry: ActivityEntry.Step,
    now: Long,
    open: Boolean,
    onToggle: () -> Unit,
    go: (Page) -> Unit,
) {
    val deed = entry.deed
    val command = if (deed.tool == "shell") deed.detail else null
    val target = feedNeedsPage(app, deed)
    val onClick: (() -> Unit)? = when {
        command != null -> onToggle
        target != null -> ({ go(target) })
        else -> null
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        if (entry.newVisit) {
            Spacer(Modifier.height(Space.xs))
            FeedDivider()
            Spacer(Modifier.height(Space.xs))
        }
        // No side padding: on this page rows line up with the day headers above them.
        FeedLine(
            deed = deed,
            now = now,
            modifier = Modifier,
            // An open command sits between its row and the next; a line there would cut it off from its row.
            divider = entry.divider && !(open && command != null),
            onClick = onClick,
            side = 0.dp,
        )
        AnimatedVisibility(visible = open && command != null, enter = settingsReveal, exit = settingsHide) {
            MonoWell(
                text = command.orEmpty(),
                modifier = Modifier.padding(start = 48.dp, bottom = Space.s),
                maxLines = Int.MAX_VALUE,
            )
        }
    }
}
