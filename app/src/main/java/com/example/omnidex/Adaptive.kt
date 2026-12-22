package com.example.omnidex

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Two interfaces: phone (bottom navigation, single pane) and tablet (side rail, two panes when wide enough). */
@Composable
fun isTablet(): Boolean = LocalConfiguration.current.smallestScreenWidthDp >= 600

/** Enough width for list + detail side by side (tablet landscape, large foldables). */
@Composable
fun isWide(): Boolean = isTablet() && LocalConfiguration.current.screenWidthDp >= 700

/** UI preferences shared across screens. */
object UiPrefs {
    /** Tablet navigation rail side: right edge (default, easier to reach with the thumb) or left. */
    val railRight = androidx.compose.runtime.mutableStateOf(true)
    fun init(ctx: android.content.Context) { railRight.value = ctx.getSharedPreferences("omnidex", 0).getBoolean("rail_right", true) }
    fun setRailRight(ctx: android.content.Context, v: Boolean) {
        railRight.value = v
        ctx.getSharedPreferences("omnidex", 0).edit().putBoolean("rail_right", v).apply()
    }
}

/** Tablet navigation: floating glass rail on the left or right edge; the highlight slides vertically. */
@Composable
fun GlassNavRail(items: List<NavItem>, selected: Int, onRight: Boolean, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val itemH = 68.dp
    val y by animateDpAsState(itemH * selected, spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow), label = "railSlide")
    Box(
        modifier.statusBarsPadding().navigationBarsPadding().padding(start = if (onRight) 0.dp else 12.dp, end = if (onRight) 12.dp else 0.dp, top = 12.dp, bottom = 12.dp)
            .width(88.dp).glass(RoundedCornerShape(30.dp), 0.16f).padding(6.dp)
    ) {
        Box(Modifier.offset(y = y).fillMaxWidth().height(itemH).clip(RoundedCornerShape(22.dp)).background(Color.White.copy(alpha = 0.26f)))
        Column {
            items.forEachIndexed { i, item ->
                val sel = i == selected
                val tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                Column(
                    Modifier.fillMaxWidth().height(itemH).clip(RoundedCornerShape(22.dp)).clickable { onSelect(i) },
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(item.icon, null, Modifier.scale(if (sel) 1.12f else 1f), tint = tint)
                    Text(item.label, fontSize = 11.sp, maxLines = 1, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, color = tint)
                }
            }
        }
    }
}

/** Rotates a panel by 90 degrees AND swaps its layout size (unlike Modifier.rotate, which keeps the unrotated size). */
fun Modifier.rotateQuarter(clockwise: Boolean): Modifier = this.layout { measurable, c ->
    val p = measurable.measure(
        androidx.compose.ui.unit.Constraints(minWidth = c.minHeight, maxWidth = c.maxHeight, minHeight = c.minWidth, maxHeight = c.maxWidth)
    )
    layout(p.height, p.width) {
        if (clockwise) p.placeWithLayer(p.height, 0) { rotationZ = 90f; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f) }
        else p.placeWithLayer(0, p.width) { rotationZ = -90f; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f) }
    }
}
