package net.ramadas.aiglances.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.providers.Providers
import kotlin.math.roundToInt

/** All rows are this high, so that a position in the list says which place it is. */
private val ROW = 56.dp
private val HANDLE = 56.dp

/** The chosen providers in the widget's order. Dragging a handle or an accessibility action changes it. */
@Composable
fun ProviderOrder(
    providers: List<ProviderId>,
    scroll: ScrollState,
    onMove: (ProviderId, Int) -> Unit,
    onRemove: (ProviderId) -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val row = with(density) { ROW.toPx() }
    val current by rememberUpdatedState(providers)
    val move by rememberUpdatedState(onMove)
    val drag = remember(row) { OrderDrag(row, scroll, haptics, scope, { current }) { id, index -> move(id, index) } }
    val several = providers.size > 1
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val requester = remember { BringIntoViewRequester() }

    if (drag.isHeld) LaunchedEffect(drag) { drag.scrollAtEdges(with(density) { 900.dp.toPx() }) }
    if (several) {
        Text(
            stringResource(R.string.order_hint),
            Modifier.padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Box(
        Modifier.fillMaxWidth()
            .height(ROW * providers.size)
            .bringIntoViewRequester(requester)
            .onPlaced { drag.list = it }
            // On the list and not on each handle: the list stays in place under the finger while the rows move.
            .pointerInput(drag, several, rtl) {
                if (!several) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val fromStart = if (rtl) size.width - down.position.x else down.position.x
                    val index = (down.position.y / row).toInt()
                    val id = current.getOrNull(index)
                    if (id == null || fromStart > HANDLE.toPx()) return@awaitEachGesture
                    val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                    val grab = down.position.y - index * row
                    drag.start(id, index)
                    try {
                        drag.to(start.position.y - grab)
                        verticalDrag(start.id) {
                            drag.to(it.position.y - grab)
                            it.consume()
                        }
                    } finally {
                        drag.end()
                    }
                }
            },
    ) {
        providers.forEachIndexed { index, id ->
            key(id) {
                val moved = drag.id == id
                // Only a drag needs motion. The dragged row itself is where the finger is.
                val place by animateFloatAsState(index * row, if (drag.id == null || moved) snap() else spring(stiffness = 700f))
                OrderRow(
                    name = Providers[id].name,
                    monogram = { Monogram(Providers[id], size = 32.dp) },
                    lifted = moved && drag.isHeld,
                    position = if (several) index to providers.size else null,
                    onMove = { to ->
                        onMove(id, to)
                        // Keeps the row on screen, and with it the focus of a screen reader.
                        scope.launch { requester.bringIntoView(Rect(0f, to * row, 1f, (to + 1) * row)) }
                    },
                    onRemove = { onRemove(id) },
                    modifier = Modifier.zIndex(if (moved) 1f else 0f)
                        .offset { IntOffset(0, (if (moved) drag.top else place).roundToInt()) },
                )
            }
        }
    }
}

@Composable
private fun OrderRow(
    name: String,
    monogram: @Composable () -> Unit,
    lifted: Boolean,
    /** Its index and how many there are, or null when it is the only one. */
    position: Pair<Int, Int>?,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(if (lifted) colors.surfaceContainerHighest else colors.surfaceContainer)
    val elevation by animateDpAsState(if (lifted) 6.dp else 0.dp)
    val up = stringResource(R.string.move_up)
    val down = stringResource(R.string.move_down)
    val spoken = position?.let { (index, count) -> stringResource(R.string.order_position, index + 1, count) }
    Surface(
        modifier.fillMaxWidth().height(ROW).padding(vertical = 2.dp).semantics(mergeDescendants = true) {
            if (position == null || spoken == null) return@semantics
            val (index, count) = position
            stateDescription = spoken
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction(up) { onMove(index - 1); true })
                if (index < count - 1) add(CustomAccessibilityAction(down) { onMove(index + 1); true })
            }
        },
        shape = RoundedCornerShape(16.dp),
        color = color,
        shadowElevation = elevation,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (position != null) {
                Box(Modifier.size(HANDLE), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_drag_handle), null, tint = colors.onSurfaceVariant)
                }
            } else {
                Spacer(Modifier.width(16.dp))
            }
            monogram()
            Text(
                name,
                Modifier.weight(1f).padding(horizontal = 12.dp),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                style = MaterialTheme.typography.bodyLarge,
            )
            IconButton(onRemove, Modifier.padding(end = 4.dp)) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_named, name), Modifier.size(20.dp))
            }
        }
    }
}

/** One row being dragged, from the first move until it has settled in its new place. */
private class OrderDrag(
    private val row: Float,
    private val scroll: ScrollState,
    private val haptics: HapticFeedback,
    private val scope: CoroutineScope,
    private val providers: () -> List<ProviderId>,
    private val move: (ProviderId, Int) -> Unit,
) {
    var id by mutableStateOf<ProviderId?>(null)
        private set
    var isHeld by mutableStateOf(false)
        private set

    /** Where the row is drawn. It can't leave the list. */
    var top by mutableFloatStateOf(0f)
        private set
    var list: LayoutCoordinates? = null

    /** Where the finger wants the row, which can be outside the list. */
    private var wanted = 0f
    private var index = 0
    private var settling: Job? = null

    fun start(id: ProviderId, index: Int) {
        settling?.cancel()
        this.index = index
        top = index * row
        this.id = id
        isHeld = true
        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }

    fun to(y: Float) {
        val id = id ?: return
        wanted = y
        top = y.coerceIn(0f, (providers().size - 1).coerceAtLeast(0) * row)
        val over = (top / row).roundToInt()
        if (over == index) return
        index = over
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        move(id, over)
    }

    fun end() {
        isHeld = false
        haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
        settling = scope.launch {
            animate(top, index * row, animationSpec = spring(stiffness = 700f)) { value, _ -> top = value }
            id = null
        }
    }

    /** Scrolls while the row is held near an edge of the visible part, faster the closer it gets. [speed] is per second. */
    suspend fun scrollAtEdges(speed: Float) {
        val margin = row / 2
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val seconds = (now - last) / 1e9f
                last = now
                val list = list?.takeIf { it.isAttached } ?: return@withFrameNanos
                // Clipped to what the scrolling settings show of the list.
                val visible = list.boundsInRoot().translate(-list.positionInRoot())
                val above = visible.top + margin - top
                val below = top + row + margin - visible.bottom
                val share = when {
                    visible.top > 0.5f && above > 0 -> -above / margin
                    visible.bottom < list.size.height - 0.5f && below > 0 -> below / margin
                    else -> return@withFrameNanos
                }
                // The list moves under a finger that stays where it is.
                to(wanted + scroll.dispatchRawDelta(share.coerceIn(-1f, 1f) * speed * seconds))
            }
        }
    }
}
