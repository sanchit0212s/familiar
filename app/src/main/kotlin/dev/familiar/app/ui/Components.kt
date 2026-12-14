package dev.familiar.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.familiar.app.LinkStatus
import dev.familiar.app.R
import kotlinx.coroutines.delay

// The pieces more than one screen is built from. Screens compose these and add words;
// they do not restyle buttons, cards or pills themselves.

// ---------------------------------------------------------------------------- icons

/**
 * The drawable for an icon name such as "ic_eye" (see [dev.familiar.app.Deed.icon]).
 * Unknown names get the touch icon, the same fallback the feed's vocabulary uses.
 */
fun iconRes(name: String): Int = when (name) {
    "ic_check" -> R.drawable.ic_check
    "ic_back" -> R.drawable.ic_back
    "ic_chevron" -> R.drawable.ic_chevron
    "ic_expand" -> R.drawable.ic_expand
    "ic_pause" -> R.drawable.ic_pause
    "ic_play" -> R.drawable.ic_play
    "ic_copy" -> R.drawable.ic_copy
    "ic_share" -> R.drawable.ic_share
    "ic_warning" -> R.drawable.ic_warning
    "ic_open" -> R.drawable.ic_open
    "ic_eye" -> R.drawable.ic_eye
    "ic_type" -> R.drawable.ic_type
    "ic_scroll" -> R.drawable.ic_scroll
    "ic_apps" -> R.drawable.ic_apps
    "ic_bell" -> R.drawable.ic_bell
    "ic_folder" -> R.drawable.ic_folder
    "ic_bolt" -> R.drawable.ic_bolt
    "ic_clock" -> R.drawable.ic_clock
    "ic_chat" -> R.drawable.ic_chat
    "ic_key" -> R.drawable.ic_key
    "ic_code" -> R.drawable.ic_code
    else -> R.drawable.ic_touch
}

/** An icon in a filled circle: 40dp with a 20dp glyph in lists, 32/18 in the feed, 28 for ticks. */
@Composable
fun IconCircle(
    icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = content,
        )
    }
}

/** A step number in a filled circle: 24dp in "What to do" lists, 28dp in step card headers. */
@Composable
fun NumberCircle(number: Int, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

/** One numbered instruction. Put 12dp between consecutive rows. */
@Composable
fun NumberedStep(
    number: Int,
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(modifier = modifier.fillMaxWidth()) {
        NumberCircle(number)
        Spacer(Modifier.width(Space.s))
        // The 2dp lines the first line of text up with the middle of the 24dp circle.
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            modifier = Modifier.weight(1f).padding(top = 2.dp),
        )
    }
}

// -------------------------------------------------------------------------- buttons

@Composable
private fun RowScope.ButtonLabel(text: String, icon: Int?) {
    if (icon != null) {
        Icon(painter = painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Space.xs))
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The one main action of a screen: filled violet, 56dp high, as wide as it is allowed
 * to be. Give it `Modifier.weight(1f)` to share a row with another button.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: Int? = null,
    height: Dp = 56.dp,
) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(height),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        // Nothing in the app casts a shadow.
        elevation = null,
        contentPadding = PaddingValues(horizontal = Space.l),
    ) {
        ButtonLabel(text, icon)
    }
}

/**
 * A supporting action: soft violet, 48dp high, as wide as its label unless the caller
 * says otherwise. Pass other colours for the one destructive button ("Make a new key").
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: Int? = null,
    height: Dp = 48.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.height(height),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = container, contentColor = content),
        elevation = null,
        contentPadding = PaddingValues(horizontal = Space.card),
    ) {
        ButtonLabel(text, icon)
    }
}

/** The quietest action: just words in violet (or [color], such as error inside a dialog). */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = Space.touch),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(contentColor = color),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// -------------------------------------------------------------------- screen layout

/**
 * The frame every screen sits in: keeps clear of the status bar, the navigation bar and
 * the keyboard, holds the content to 560dp centred with 24dp at the sides, and scrolls it.
 *
 * @param top fixed above the scrolling part; normally a [TopRow].
 * @param pinned fixed below the scrolling part, inside the side padding; for the main
 *   button of setup pages. Its children are centred.
 * @param strip fixed at the very bottom, edge to edge, on [stripColor] under a hairline;
 *   for Connect's listening strip. It is padded 20dp at the sides and 16dp above and below.
 * @param scrollState pass your own to scroll by code; pass null when the content scrolls
 *   by itself (a LazyColumn), which then gets the whole remaining height.
 * @param verticalArrangement use Arrangement.Center to centre content shorter than the
 *   screen. (Weights do not work inside the scrolling part; this does.)
 */
@Composable
fun ScreenFrame(
    modifier: Modifier = Modifier,
    top: (@Composable () -> Unit)? = null,
    pinned: (@Composable ColumnScope.() -> Unit)? = null,
    strip: (@Composable () -> Unit)? = null,
    stripColor: Color = MaterialTheme.colorScheme.surface,
    scrollState: ScrollState? = rememberScrollState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val safe = WindowInsets.safeDrawing
    // With a strip, the strip owns the bottom edge (and so the navigation bar and keyboard).
    val bodyInsets = if (strip == null) safe else safe.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(bodyInsets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = Space.maxWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = Space.screen),
            ) {
                if (top != null) top()
                var body = Modifier.weight(1f).fillMaxWidth()
                if (scrollState != null) body = body.verticalScroll(scrollState)
                Column(
                    modifier = body,
                    verticalArrangement = verticalArrangement,
                    horizontalAlignment = horizontalAlignment,
                    content = content,
                )
                if (pinned != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        content = pinned,
                    )
                }
            }
        }
        if (strip != null) {
            val color by animateColorAsState(stripColor, tween(Motion.STANDARD), label = "strip")
            Column(modifier = Modifier.fillMaxWidth().background(color)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = Space.maxWidth)
                            .fillMaxWidth()
                            .padding(horizontal = Space.card, vertical = Space.m),
                    ) {
                        strip()
                    }
                }
            }
        }
    }
}

/**
 * The hand-built top row: 56dp high, a back arrow at the left and, at the right, either
 * a short [label] ("Step 2 of 6") or an [action] (the Quiet "Clear" button).
 */
@Composable
fun TopRow(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().height(56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The button is 48dp wide but its arrow is 24dp: pulled left so the arrow, not
        // the invisible touch area, lines up with the text below it.
        IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_back),
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.weight(1f))
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (action != null) {
            // Same idea at the right edge: a text button has 12dp of padding of its own.
            Box(Modifier.offset(x = 12.dp)) { action() }
        }
    }
}

/**
 * Setup progress: [total] thin pills. Those before [current] (counted from 0) are done,
 * the current one fills from the left as the page arrives, the rest are still to come.
 */
@Composable
fun ProgressPills(total: Int, current: Int, modifier: Modifier = Modifier) {
    val animated = LocalAnimations.current
    val fill = remember { Animatable(if (animated) 0f else 1f) }
    LaunchedEffect(Unit) {
        fill.animateTo(1f, tween(Motion.STANDARD, easing = FastOutSlowInEasing))
    }
    val shape = RoundedCornerShape(2.dp)
    Row(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        for (index in 0 until total) {
            val track = if (index < current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            Box(Modifier.weight(1f).height(4.dp).clip(shape).background(track)) {
                if (index == current) {
                    Box(
                        Modifier
                            .fillMaxWidth(fill.value)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    )
                }
            }
        }
    }
}

// ----------------------------------------------------------------- cards and wells

/**
 * A card: the surface colour, 24dp corners, no shadow. In the light theme a hairline
 * border separates it from the page; in the dark theme its lighter colour already does.
 * Pass `padding = 0.dp` for cards made of full-width rows (the feed, the settings list).
 */
@Composable
fun FamiliarCard(
    modifier: Modifier = Modifier,
    padding: Dp = Space.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = Radius.card,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (FamiliarTheme.colors.dark) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

/** A sunken box with 16dp corners: "What to do" lists, the link box, quotes, commands. */
@Composable
fun Well(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    padding: Dp = Space.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = Radius.well, color = color, contentColor = contentColor) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

/**
 * A tinted message with 16dp corners and 16dp padding: the "not on yet" warning
 * (Tone.Warning with ic_warning), the phone-maker tip and Home's banners (Tone.Ember).
 * [content] goes under the text, for numbered rows, small print or a Quiet action.
 */
@Composable
fun NoticeCard(
    tone: Tone,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: Int? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val ink = tone.content()
    Surface(modifier = modifier.fillMaxWidth(), shape = Radius.well, color = tone.container(), contentColor = ink) {
        Row(modifier = Modifier.padding(Space.m)) {
            if (icon != null) {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    // The warning triangle is drawn in the stronger warning colour, not the text colour.
                    tint = if (tone == Tone.Warning) FamiliarTheme.colors.warning else ink,
                )
                Spacer(Modifier.width(Space.s))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                if (body != null) {
                    Spacer(Modifier.height(Space.xxs))
                    Text(text = body, style = MaterialTheme.typography.bodyMedium)
                }
                if (content != null) content()
            }
        }
    }
}

/** A small label such as "Needed" (Tone.Violet), "Recommended" (Tone.Ember) or "Optional" (Tone.Neutral). */
@Composable
fun TagChip(text: String, tone: Tone, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = tone.content(),
        modifier = modifier.clip(Radius.chip).background(tone.container()).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Text in monospace inside a well: the Claude Code command, or a command Claude ran. */
@Composable
fun MonoWell(text: String, modifier: Modifier = Modifier, maxLines: Int = 4) {
    Well(modifier = modifier, padding = Space.m) {
        Text(text = text, style = FamiliarTheme.mono, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** The sentence to say to Claude, in serif italic, with a button that copies it. */
@Composable
fun QuoteBox(app: AppState, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = Radius.well,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(start = Space.m, top = Space.xs, bottom = Space.xs, end = Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = AppState.HELLO_SENTENCE,
                style = FamiliarTheme.quote,
                modifier = Modifier.weight(1f).padding(vertical = Space.xs),
            )
            IconButton(onClick = { app.copySentence() }) {
                Icon(
                    painter = painterResource(R.drawable.ic_copy),
                    contentDescription = "Copy this sentence",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A row that opens to show more: an arrow and a line in violet. Used for "Using Claude
 * Code instead?" and "Advanced". It remembers whether it is open across rotation.
 */
@Composable
fun Collapsible(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(Motion.STANDARD), label = "arrow")
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(Radius.well)
                .clickable(onClickLabel = if (open) "Close" else "Open") { open = !open }
                .heightIn(min = Space.touch)
                .padding(horizontal = Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_expand),
                contentDescription = null,
                modifier = Modifier.size(24.dp).rotate(turn),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(Space.xs))
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(Motion.STANDARD)) + fadeIn(tween(Motion.STANDARD)),
            exit = shrinkVertically(tween(Motion.STANDARD)) + fadeOut(tween(Motion.QUICK)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(top = Space.xs), content = content)
        }
    }
}

// ------------------------------------------------------------------- small signals

/**
 * Three ember dots that light up one after another: "something is happening". Used
 * after "Listening for Claude" and in place of the time on a feed row that is running.
 */
@Composable
fun PulsingDots(modifier: Modifier = Modifier, color: Color = FamiliarTheme.colors.ember, dot: Dp = 5.dp) {
    val moving = LocalAnimations.current && LocalResumed.current
    // One turn lights each dot in its own third: 400 ms apart.
    val phase = if (moving) {
        rememberInfiniteTransition(label = "dots").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
            label = "phase",
        )
    } else {
        null
    }
    Canvas(modifier = modifier.size(width = dot * 5, height = dot).clearAndSetSemantics { }) {
        val radius = size.height / 2f
        for (index in 0..2) {
            val alpha = if (phase == null) {
                0.7f
            } else {
                // A triangle wave per dot, each a third of a turn behind the one before.
                val local = (phase.value - index / 3f + 1f) % 1f
                val wave = if (local < 0.5f) local * 2f else 2f - local * 2f
                0.3f + 0.7f * wave
            }
            drawCircle(color = color, radius = radius, center = Offset(radius + index * radius * 4f, radius), alpha = alpha)
        }
    }
}

/**
 * Whether this phone is online, as a full-width pill. Shows nothing when no bridge
 * address is known yet (the bridge card takes its place). Identical on Connect and Connection.
 */
@Composable
fun LinkStatusPill(app: AppState, modifier: Modifier = Modifier) {
    val status = app.link
    if (status == LinkStatus.NotSetUp) return
    val failing = status == LinkStatus.Retrying || status == LinkStatus.Offline
    val tone = when {
        status == LinkStatus.Connected -> Tone.Success
        failing -> Tone.Error
        else -> Tone.Neutral
    }
    val container by animateColorAsState(tone.container(), tween(Motion.STANDARD), label = "pill")
    val ink = if (tone == Tone.Neutral) MaterialTheme.colorScheme.onSurface else tone.content()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Space.touch)
            .clip(Radius.well)
            .background(container)
            .padding(start = Space.m, end = if (failing) Space.xxs else Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dotColor = when {
            status == LinkStatus.Connected -> FamiliarTheme.colors.success
            failing -> MaterialTheme.colorScheme.error
            else -> FamiliarTheme.colors.ember
        }
        // Only the "getting online" dot pulses; a settled state sits still.
        val pulse = if (status == LinkStatus.Connecting && LocalAnimations.current && LocalResumed.current) {
            rememberInfiniteTransition(label = "connecting").animateFloat(
                initialValue = 0.4f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "dot",
            )
        } else {
            null
        }
        Canvas(Modifier.size(10.dp)) {
            drawCircle(color = dotColor, alpha = pulse?.value ?: 1f)
        }
        Spacer(Modifier.width(Space.s))
        Text(
            text = when {
                status == LinkStatus.Connected -> "This phone is online and ready"
                failing -> "This phone can't get online. Check Wi-Fi or mobile data."
                else -> "Getting this phone online…"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = ink,
            modifier = Modifier.weight(1f).padding(vertical = Space.s),
        )
        if (failing) {
            QuietButton(text = "Try again", onClick = { app.retry() }, color = ink)
        }
    }
}

// ------------------------------------------------- the link, shared by two screens

/**
 * This phone's link with its two buttons and the warning line: the inside of step card 1
 * on Connect and of "This phone's link" on Connection. Until the phone is online the
 * box says so and the buttons are off, because a link that leads nowhere helps nobody.
 */
@Composable
fun LinkShare(app: AppState, modifier: Modifier = Modifier) {
    val ready = app.link == LinkStatus.Connected && app.linkPreview.isNotEmpty()
    // "Copied" shows for two seconds after each tap on Copy link.
    var copiedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(copiedAt) {
        if (copiedAt != 0L) {
            delay(2000)
            copiedAt = 0L
        }
    }
    val copied = copiedAt != 0L
    Column(modifier = modifier.fillMaxWidth()) {
        Well(padding = Space.m) {
            Text(
                text = if (ready) app.linkPreview else "Getting the link ready…",
                style = FamiliarTheme.mono,
                color = if (ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(Space.s))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val copy: @Composable (Modifier) -> Unit = { place ->
                PrimaryButton(
                    text = if (copied) "Copied" else "Copy link",
                    onClick = {
                        app.copyLink()
                        copiedAt = System.currentTimeMillis()
                    },
                    modifier = place,
                    enabled = ready,
                    icon = if (copied) R.drawable.ic_check else R.drawable.ic_copy,
                    height = 48.dp,
                )
            }
            val send: @Composable (Modifier) -> Unit = { place ->
                SecondaryButton(
                    text = "Send to my computer",
                    onClick = { app.shareLink() },
                    modifier = place,
                    enabled = ready,
                    icon = R.drawable.ic_share,
                )
            }
            // Side by side where both labels fit on one line; on a narrow phone, where
            // "Send to my computer" would be cut off at half width, one above the other.
            if (maxWidth >= 400.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    copy(Modifier.weight(1f))
                    send(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    copy(Modifier.fillMaxWidth())
                    send(Modifier.fillMaxWidth())
                }
            }
        }
        Spacer(Modifier.height(Space.s))
        Text(
            text = "This link is the key to this phone. Only paste it into Claude.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The collapsed "Using Claude Code instead?" section, the same on Connect and Connection.
 * The key is shown as dots; the copy buttons copy the real command.
 */
@Composable
fun ClaudeCodeSection(app: AppState, modifier: Modifier = Modifier) {
    Collapsible(title = "Using Claude Code instead?", modifier = modifier) {
        if (app.relayUrl.isNotEmpty()) {
            Text(text = "Run this once on your computer:", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(Space.xs))
            MonoWell(text = app.command(local = false, hideKey = true))
            Spacer(Modifier.height(Space.xs))
            SecondaryButton(text = "Copy command", onClick = { app.copyCommand(local = false) }, icon = R.drawable.ic_copy)
        }
        val wifi = app.wifiAddress
        if (app.serverError != null) {
            Spacer(Modifier.height(Space.m))
            Text(
                text = if (app.relayUrl.isNotEmpty()) {
                    "The same-Wi-Fi option isn't available right now. The command above still works."
                } else {
                    "The same-Wi-Fi option isn't available right now."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (wifi != null) {
            if (app.relayUrl.isNotEmpty()) Spacer(Modifier.height(Space.m))
            Text(
                text = "On the same Wi-Fi as this phone? This one works without the internet:",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(Space.xs))
            MonoWell(text = app.command(local = true, hideKey = true))
            Spacer(Modifier.height(Space.xs))
            SecondaryButton(text = "Copy command", onClick = { app.copyCommand(local = true) }, icon = R.drawable.ic_copy)
        }
        Spacer(Modifier.height(Space.xs))
    }
}

/** Centred secondary text under something: captions, "Takes about 3 minutes.", the version. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth(),
    )
}
