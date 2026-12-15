package com.example.omnidex

import androidx.compose.foundation.Canvas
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
fun GlassBackground(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF0A0F24), Color(0xFF1B1247), Color(0xFF0B2B3D)),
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

/** Floating glass bottom navigation. */
@Composable
fun GlassNavBar(items: List<NavItem>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .glass(RoundedCornerShape(30.dp), 0.16f).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { i, it ->
            val sel = i == selected
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(22.dp))
                    .background(if (sel) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable(remember { MutableInteractionSource() }, null) { onSelect(i) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(it.icon, null, tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
                Text(it.label, fontSize = 10.sp, maxLines = 1, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
            }
        }
    }
}

/** Small round glass button used by the floating Omnidex controls. */
@Composable
fun GlassIconButton(icon: ImageVector, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) {
        Icon(icon, desc, tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f))
    }
}
