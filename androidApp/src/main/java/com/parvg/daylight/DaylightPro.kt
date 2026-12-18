package com.parvg.daylight

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

internal fun dragOrb(position: Offset, delta: Offset, width: Float, height: Float) = Offset(
    if (width > 0) (position.x + delta.x / width).coerceIn(0f, 1f) else 0f,
    if (height > 0) (position.y + delta.y / height).coerceIn(0f, 1f) else 0f
)

/** After a drag the orb settles on the nearer side edge, so it never parks over the middle of a row. */
internal fun snapOrb(position: Offset) = position.copy(x = if (position.x < .5f) 0f else 1f)

/** Released at (or very near) the bottom, the orb docks beside the capture bar instead of resting over list rows. */
internal fun orbDocked(position: Offset) = position.y >= .95f

/** Where a released orb rests: on the nearer side edge, and pulled fully into the dock when close to the bottom. */
internal fun settleOrb(position: Offset) = snapOrb(position).let { if (orbDocked(it)) it.copy(y = 1f) else it }

/** Extra room at the end of a scrolling page so its last rows can scroll clear of the orb. */
internal fun orbClearance(model: Planner) = if (model.pro.assistantEnabled && !model.pro.hideOrb) 72.dp else 0.dp

internal fun Modifier.keepClearOfOrb(model: Planner) = composed {
    if (!model.pro.assistantEnabled || model.pro.hideOrb) return@composed this
    val key = remember { Any() }
    DisposableEffect(model) { onDispose { model.pro.reserved.remove(key) } }
    onGloballyPositioned { model.pro.reserved[key] = it.boundsInWindow() }
}

// Prefer the user's saved point. Move only as far as needed to uncover a control.
internal fun freeOrbPosition(preferred: Offset, width: Float, height: Float, diameter: Float, reserved: List<Rect>): Offset {
    fun available(p: Offset) = reserved.none { it.overlaps(Rect(p.x, p.y, p.x + diameter, p.y + diameter)) }
    if (available(preferred)) return preferred
    val x = mutableSetOf(preferred.x, 0f, width)
    val y = mutableSetOf(preferred.y, 0f, height)
    for (area in reserved) {
        x.add((area.left - diameter).coerceIn(0f, width))
        x.add(area.right.coerceIn(0f, width))
        y.add((area.top - diameter).coerceIn(0f, height))
        y.add(area.bottom.coerceIn(0f, height))
    }
    return x.asSequence().flatMap { left -> y.asSequence().map { top -> Offset(left, top) } }
        .filter(::available).minByOrNull { (it - preferred).getDistanceSquared() } ?: preferred
}

/** The space at one end of the capture bar where a docked orb rests, so it covers neither rows nor the bar. */
@Composable internal fun OrbSlot(model: Planner, modifier: Modifier = Modifier) {
    DisposableEffect(model) { onDispose { model.pro.dock = null } }
    Spacer(modifier.size(56.dp).onGloballyPositioned { model.pro.dock = it.boundsInWindow() })
}

/** The capture bar leaves room for the orb while it is docked at the bottom. */
internal fun orbUsesSlot(model: Planner, shown: Boolean) = shown && orbDocked(model.pro.orbPosition)

/**
 * Covers the page and the capture bar below it. A floating orb stays within the page ([pageHeight], in px);
 * a docked one sits in the [OrbSlot] beside the capture bar when that bar is on screen.
 */
@Composable internal fun AssistantOrb(model: Planner, pageHeight: Int) {
    val pro = model.pro
    var origin by remember { mutableStateOf(Offset.Zero) }
    // While a finger moves the orb it follows in pixels, down to the dock if there is one; null at rest.
    var drag by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp).onGloballyPositioned { origin = it.positionInWindow() }) {
        val diameter = with(LocalDensity.current) { 56.dp.toPx() }
        val inset = with(LocalDensity.current) { 16.dp.toPx() }
        val area = if (pageHeight > 0) (pageHeight - 2 * inset).coerceAtMost(constraints.maxHeight.toFloat()) else constraints.maxHeight.toFloat()
        val width = (constraints.maxWidth - diameter).coerceAtLeast(0f)
        val height = (area - diameter).coerceAtLeast(0f)
        val margin = with(LocalDensity.current) { 5.dp.toPx() }
        fun docked(): Offset? = pro.dock?.let { Offset(it.center.x - origin.x - diameter / 2, it.center.y - origin.y - diameter / 2) }
        fun rest(): Offset {
            val position = pro.orbPosition
            val preferred = Offset(width * position.x, height * position.y)
            val dock = docked()
            return if (dock != null && orbDocked(position)) dock
            else freeOrbPosition(preferred, width, height, diameter,
                pro.reserved.values.filterNot { it.isEmpty }.map { it.translate(-origin).inflate(margin) })
        }
        fun place(position: Offset) {
            drag = null
            pro.placeOrb(settleOrb(position))
        }
        fun save() {
            val point = drag ?: return
            place(Offset(if (width > 0) point.x / width else 1f, if (height > 0) (point.y / height).coerceAtMost(1f) else 1f))
        }
        OrbMark(modifier = Modifier.offset {
            val point = drag ?: rest()
            IntOffset(point.x.roundToInt(), point.y.roundToInt())
        }, hit = Modifier.testTag("assistant-orb").semantics {
                contentDescription = "Daylight Assistant"
                customActions = listOf(
                    CustomAccessibilityAction("Move to other side") {
                        val position = pro.orbPosition
                        place(position.copy(x = if (position.x < .5f) 1f else 0f))
                        true
                    }
                )
            }
            .pointerInput(width, height) {
                detectDragGestures(onDragStart = { drag = rest() }, onDragEnd = ::save, onDragCancel = ::save) { change, amount ->
                    change.consume()
                    val point = drag ?: rest()
                    val floor = maxOf(height, docked()?.y ?: height)
                    drag = Offset((point.x + amount.x).coerceIn(0f, width), (point.y + amount.y).coerceIn(0f, floor))
                }
            }
            .clickable(role = Role.Button) { model.sheet("assistant") })
    }
}

// hit sits inside the circular clip, so touches on the transparent corners reach the content underneath.
@Composable private fun OrbMark(modifier: Modifier = Modifier, large: Boolean = false, hit: Modifier = Modifier) {
    val ring = if (colors.background == Color(0xff141518))
        listOf(Color(0xff4a536f), Color(0xff373945), Color(0xff695381), Color(0xff4a536f))
    else listOf(Color(0xffdce6f7), Color(0xfffbfaf6), Color(0xffe7ddf2), Color(0xffdce6f7))
    Box(modifier.size(if (large) 72.dp else 56.dp).shadow(8.dp, CircleShape).clip(CircleShape).then(hit)
        .background(colors.surface, CircleShape),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(if (large) 54.dp else 50.dp).background(Brush.sweepGradient(ring), CircleShape)
            .padding(2.5.dp).background(colors.surface, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (large) 12.dp else 10.dp).background(colors.primary, CircleShape))
        }
    }
}

@Composable private fun Benefit(icon: ImageVector, text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(text, style = type.bodyMedium)
    }
}

@Composable private fun PlanChoice(plan: ProPlan, label: String, chosen: Boolean, savings: Int?, select: () -> Unit) {
    val radius = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(radius).background(colors.surface)
            .border(if (chosen) 2.dp else 1.dp, if (chosen) colors.primary else colors.outlineVariant, radius)
            .selectable(chosen, role = Role.RadioButton, onClick = select).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(plan.label, Modifier.weight(1f), style = type.titleMedium)
            Icon(if (chosen) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                Modifier.size(21.dp), tint = if (chosen) colors.primary else colors.outlineVariant)
        }
        Text(label, style = type.bodyMedium)
        if (savings != null) Text("Save $savings%", Modifier.background(colors.tertiaryContainer, CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp), color = colors.tertiary, style = type.labelMedium)
    }
}

@Composable internal fun ProScreen(model: Planner) {
    val pro = model.pro
    var plan by rememberSaveable { mutableStateOf(ProPlan.YEAR) }
    var detail by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header("Daylight Pro", model::back)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OrbMark(large = true)
            Text("Plan by asking", style = type.headlineMedium)
            Text("Type or say what you need. Daylight shows the changes first and applies them only when you confirm.",
                Modifier.widthIn(max = 310.dp), textAlign = TextAlign.Center, style = type.bodyMedium, color = colors.secondary)
            Panel {
                Benefit(Icons.Rounded.EditNote, "Change tasks, plans and trackers in one sentence")
                HorizontalDivider(color = colors.outlineVariant)
                Benefit(Icons.Rounded.Visibility, "Every change previewed, one tap to undo")
                HorizontalDivider(color = colors.outlineVariant)
                Benefit(Icons.Rounded.Lock, "Private lists and trackers are never sent to the assistant")
            }
            if (pro.active) {
                Text("Daylight Pro demo · " + pro.plan?.label, style = type.titleLarge)
                // The demo has no end date: say so instead of leaving the term blank.
                Text("Local preview · No charge or renewal · Runs until you clear it".keepPhrases(), style = type.bodySmall,
                    color = colors.secondary, textAlign = TextAlign.Center)
                Primary("Open Assistant") { model.sheet("assistant") }
                for ((label, lapsed) in listOf("Clear demo access" to false, "Simulate subscription lapse" to true)) {
                    OutlinedButton({ pro.deactivate(lapsed) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = shape,
                        border = BorderStroke(1.dp, colors.outlineVariant)) { Text(label) }
                }
            } else {
                Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (choice in ProPlan.entries) Box(Modifier.weight(1f)) {
                        PlanChoice(choice, choice.price, plan == choice, 16.takeIf { choice == ProPlan.YEAR }) { plan = choice }
                    }
                }
                Text("Everything else in Daylight stays free.", style = type.bodySmall, color = colors.secondary)
                if (BuildConfig.DEBUG) {
                    Text("Local demo only · No charges", style = type.labelLarge, color = colors.primary)
                    Primary("Start Pro · " + plan.price) { confirm = true }
                } else Text("Daylight Pro is not available yet.", color = colors.secondary)
            }
            if (BuildConfig.DEBUG) TextButton(pro::restore) { Text("Restore Purchases") }
            pro.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center) }
            // Release builds have no demo and are sideloaded by testers, so describe the future plan
            // (same wording as iOS) instead of a renewal that cannot happen.
            Text(if (BuildConfig.DEBUG) "Renews automatically. Cancel anytime in Google Play. The local demo never renews."
                 else "When subscriptions launch, plans will renew automatically until cancelled. Cancel anytime in Google Play.",
                color = colors.secondary, style = type.bodySmall, textAlign = TextAlign.Center)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ detail = "Terms" }) { Text("Terms") }
                Text("·")
                TextButton({ detail = "Privacy" }) { Text("Privacy") }
            }
        }
    }
    if (confirm && BuildConfig.DEBUG) {
        Ask("Start the Pro demo?", plan.label + " · " + plan.price +
            ". This local preview has no subscription, payment or automatic renewal.",
            "Start demo", close = { confirm = false }) { pro.activate(plan) }
    }
    detail?.let { title ->
        AlertDialog(onDismissRequest = { detail = null }, title = { Text(title) }, text = {
            Text(if (title == "Terms")
                "The prices shown are for the planned subscription. Purchases are unavailable. The demo is local to this device, costs nothing and ends when you simulate a lapse. Your tasks stay on this device."
            else "Daylight excludes Private lists, trackers and their contents from assistant requests. With Use Daylight server on, your request and the related public tasks it needs are sent to the Daylight assistant server to answer it. Turn it off in Settings to keep every request on this device. Microphone input uses on-device recognition.")
        }, confirmButton = { TextButton({ detail = null }) { Text("Done") } })
    }
}
