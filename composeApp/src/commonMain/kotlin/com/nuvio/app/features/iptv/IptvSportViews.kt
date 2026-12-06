package com.nuvio.app.features.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.NuvioAsyncImage

/**
 * fork:live-tv-sport-art - the pieces any Live TV page draws for a fixture: one side's badge or photo ([IptvCrest]) and
 * the two sides together ([IptvMatchup]). They take an [IptvSportArt] from [rememberSportArt] and keep no state, so a
 * restyled page only places them.
 */

private fun initials(name: String): String =
    name.split(Regex("\\s+")).filter { w -> w.firstOrNull()?.isLetterOrDigit() == true }.let { words ->
        if (words.size == 1) words[0].take(3) else words.take(3).joinToString("") { it.take(1) }
    }.uppercase()

/** Deterministic accent colour for a team or event name, used for monogram discs and optional card tinting. */
internal fun sportSideColor(name: String, saturation: Float = 0.52f, value: Float = 0.48f): Color {
    val hue = ((name.hashCode() % 360) + 360) % 360
    return Color.hsv(hue.toFloat(), saturation, value)
}

/**
 * One side: a badge sits whole on a soft disc; a fighter's photo fills a circle from the top. With no picture yet, the
 * side's initials on a tint of its own name, so the space never jumps when the picture arrives.
 */
@Composable
fun IptvCrest(side: IptvSportSide, size: Dp, modifier: Modifier = Modifier, circular: Boolean = false) {
    val shape = if (circular || side.person) CircleShape else RoundedCornerShape(size * 0.22f)
    val bg = if (side.picture != null && !side.person) {
        Color.White.copy(alpha = if (circular) 0.08f else 0.06f)
    } else {
        sportSideColor(side.name, saturation = 0.45f, value = 0.34f)
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg)
            .border(1.dp, Color.White.copy(alpha = if (circular) 0.16f else 0.10f), shape),
        contentAlignment = Alignment.Center,
    ) {
        val picture = side.picture
        if (picture != null) {
            val inset = if (circular) size * 0.16f else size * 0.12f
            NuvioAsyncImage(
                model = picture,
                contentDescription = side.name,
                modifier = if (side.person) Modifier.size(size) else Modifier.size(size).padding(inset),
                contentScale = if (side.person) ContentScale.Crop else ContentScale.Fit,
            )
        } else {
            Text(
                initials(side.name),
                style = MaterialTheme.typography.labelSmall,
                fontSize = (size.value * 0.28f).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.92f),
                maxLines = 1,
            )
        }
    }
}

/**
 * The two sides, badge "v" badge. [names] puts each side's name under its badge (for big art); without, the badges
 * stand alone (a tile already has the title).
 */
@Composable
fun IptvMatchup(art: IptvSportArt, crest: Dp, modifier: Modifier = Modifier, names: Boolean = false) {
    val sides = art.sides.take(2)
    if (sides.size < 2) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(crest * 0.22f)) {
        sides.forEachIndexed { i, side ->
            if (i == 1) {
                Text(
                    "v",
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = (crest.value * 0.26f).coerceAtLeast(11f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.55f),
                )
            }
            if (names) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IptvCrest(side, crest)
                    Text(
                        side.name,
                        modifier = Modifier.width(crest * 1.6f),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.92f),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                IptvCrest(side, crest)
            }
        }
    }
}
