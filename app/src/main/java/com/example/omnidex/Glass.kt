package com.example.omnidex

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.scale as scaleModifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Material "undo" glyph (not part of material-icons-core), so it doesn't look like the Back arrow. */
val UndoIcon: ImageVector by lazy {
    ImageVector.Builder("Undo", 24.dp, 24.dp, 24f, 24f).addPath(
        PathParser().parsePathString(
            "M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L2,7v9h9l-3.62,-3.62c1.39,-1.16 3.16,-1.88 5.12,-1.88 3.54,0 6.55,2.31 7.6,5.5l2.37,-0.78C21.08,11.03 17.15,8 12.5,8z"
        ).toNodes(),
        fill = SolidColor(Color.Black)
    ).build()
}

/** Glass-style colour scheme: translucent surfaces over the gradient background, opaque-ish menus/dialogs. */
val GlassColors = darkColorScheme(
    primary = Color(0xFF9AD0FF), onPrimary = Color(0xFF06223A),
    secondary = Color(0xFFE8B84A),
    background = Color.Transparent, onBackground = Color(0xFFF1F4FF),
    surface = Color(0x26FFFFFF), onSurface = Color(0xFFF1F4FF),
    surfaceVariant = Color(0x2EFFFFFF), onSurfaceVariant = Color(0xFFD5DBF0),
    surfaceContainerLowest = Color(0x14FFFFFF), surfaceContainerLow = Color(0x1AFFFFFF),
    surfaceContainer = Color(0xF21A2140),          // menus
    surfaceContainerHigh = Color(0xEB1A2140),      // dialogs
    surfaceContainerHighest = Color(0x2EFFFFFF),   // cards
    secondaryContainer = Color(0x4DBBD0FF), onSecondaryContainer = Color(0xFFF1F4FF),
    outline = Color(0x66FFFFFF), outlineVariant = Color(0x33FFFFFF),
)

/** Frosted-glass surface: translucent white gradient + light edge highlight. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(24.dp), fill: Float = 0.14f): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = fill + 0.08f), Color.White.copy(alpha = fill))))
    .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(0.55f), Color.White.copy(0.08f), Color.White.copy(0.28f))), shape)

/** App background: deep gradient with soft "liquid" colour blobs that the glass panels sit on. */
@Composable
fun GlassBackground(modifier: Modifier = Modifier.fillMaxSize(), content: @Composable BoxScope.() -> Unit) {
    Box(modifier.background(Brush.linearGradient(listOf(Color(0xFF0A0F24), Color(0xFF1B1247), Color(0xFF0B2B3D)),
        start = Offset(0f, 0f), end = Offset(900f, 2400f)))) {
        Canvas(Modifier.fillMaxSize()) {
            fun blob(c: Color, cx: Float, cy: Float, r: Float) =
                drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), Offset(cx, cy), r), r, Offset(cx, cy))
            blob(Color(0x6633D6E8), size.width * 0.10f, size.height * 0.14f, size.width * 0.80f)
            blob(Color(0x66A24BFF), size.width * 0.95f, size.height * 0.45f, size.width * 0.75f)
            blob(Color(0x55FF7A9C), size.width * 0.20f, size.height * 0.92f, size.width * 0.70f)
        }
        content()
    }
}

data class NavItem(val label: String, val icon: ImageVector)

/** Space the floating navigation takes at the bottom; scrolling screens add it as bottom content padding. */
val LocalBottomInset = compositionLocalOf { 0.dp }

/** Press feedback for every clickable that uses the default indication: shrinks on press, springs back with a little bounce. */
object BounceIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = BounceNode(interactionSource)
    override fun equals(other: Any?) = other === BounceIndication
    override fun hashCode() = 7

    private class BounceNode(private val source: InteractionSource) : androidx.compose.ui.Modifier.Node(), DrawModifierNode {
        private val s = Animatable(1f)
        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect { i ->
                    when (i) {
                        is PressInteraction.Press -> s.animateTo(0.92f, spring(stiffness = Spring.StiffnessHigh)) { invalidateDraw() }
                        is PressInteraction.Release, is PressInteraction.Cancel ->
                            s.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) { invalidateDraw() }
                    }
                }
            }
        }
        override fun ContentDrawScope.draw() {
            scale(s.value) { this@draw.drawContent() }
        }
    }
}

/** Floating glass bottom navigation. The blur samples whatever scrolls behind it (via [hazeState]);
 *  the highlight pill slides (spring, slight overshoot) to the selected item. */
@Composable
fun GlassNavBar(items: List<NavItem>, selected: Int, hazeState: HazeState, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    BoxWithConstraints(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(shape)
            .hazeChild(state = hazeState, style = HazeStyle(
                backgroundColor = Color(0xFF0B1220),
                tints = listOf(HazeTint(Color(0x990B1220))),   // dark tint so labels stay readable
                blurRadius = 24.dp,
                noiseFactor = 0f
            ))
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.10f))))
            .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(0.6f), Color.White.copy(0.1f), Color.White.copy(0.3f))), shape)
            .padding(6.dp)
    ) {
        val itemW = maxWidth / items.size
        val x by animateDpAsState(itemW * selected, spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow), label = "navSlide")
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset(x = x).width(itemW).fillMaxHeight().clip(RoundedCornerShape(22.dp)).background(Color.White.copy(alpha = 0.26f)))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            items.forEachIndexed { i, item ->
                val sel = i == selected
                val pop by animateFloatAsState(if (sel) 1.14f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "pop")
                val tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).clickable { onSelect(i) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(item.icon, null, Modifier.scaleModifier(pop), tint = tint)
                    Text(item.label, fontSize = 10.sp, maxLines = 1, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, color = tint)
                }
            }
        }
    }
}

/** Round icon button for the floating Omnidex controls (bounces on press). */
@Composable
fun GlassIconButton(icon: ImageVector, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f)) }
}
