package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_track_number
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

data class AudioTrack(
    val index: Int,
    val id: String,
    val label: String,
    val language: String? = null,
    val isSelected: Boolean = false,
)

data class SubtitleTrack(
    val index: Int,
    val id: String,
    val label: String,
    val language: String? = null,
    val isSelected: Boolean = false,
    val isForced: Boolean = false,
    val formatBadge: SubtitleFormatBadge? = null,
)

enum class SubtitleFormatBadge(val label: String) {
    ASS("ASS"),
    PGS("PGS"),
    VOBSUB("VobSub"),
    DVB("DVB"),
}

internal fun subtitleFormatBadgeForCodec(codec: String?): SubtitleFormatBadge? =
    when (codec?.trim()?.lowercase()) {
        "ass", "ssa" -> SubtitleFormatBadge.ASS
        "hdmv_pgs_subtitle", "pgssub" -> SubtitleFormatBadge.PGS
        "dvd_subtitle", "dvdsub" -> SubtitleFormatBadge.VOBSUB
        "dvb_subtitle", "dvbsub" -> SubtitleFormatBadge.DVB
        else -> null
    }

data class AddonSubtitle(
    val id: String,
    val url: String,
    val language: String,
    val display: String,
    val addonName: String? = null,
    val isSelected: Boolean = false,
) {
    val formatBadge: SubtitleFormatBadge?
        get() {
            val path = url.substringBefore('#').substringBefore('?').trimEnd('/').lowercase()
            return if (path.endsWith(".ass") || path.endsWith(".ssa")) SubtitleFormatBadge.ASS else null
        }
}

enum class SubtitleTab {
    BuiltIn,
    Addons,
    Style,
}

enum class AddonSubtitleStartupMode {
    FAST_STARTUP,
    PREFERRED_ONLY,
    ALL_SUBTITLES,
}

/**
 * The kind of subtitle track automatic selection reaches for first *within* a language.
 *
 * Language is the hard constraint and this is the tiebreaker inside it, so the cascade is always
 * "primary language, preferred kind → primary language, any kind → secondary language, ...". It
 * never jumps languages to satisfy the kind, and it never leaves subtitles off because the kind is
 * missing: a release with no forced track still gets the full translation.
 *
 * The three are one choice rather than independent switches because they name different viewers.
 * Forced is for someone who understands the audio and wants only the foreign lines; SDH is for
 * someone who cannot hear it and wants everything plus the sound cues. No release ships a track
 * that is both, so a preference for both has no track to point at.
 */
enum class SubtitleTrackKind(val storageValue: String) {
    /** A plain translation: neither forced nor captioned. Avoids the other two when it can. */
    STANDARD("standard"),

    /** SDH / CC / HI / HOH tracks, read from the track name. */
    SDH("sdh"),

    /** Forced tracks, read from the container flag or the track name. */
    FORCED("forced"),
    ;

    /**
     * Where [kind] lands when this is the preference. The preferred kind wins outright; a plain
     * track is always the next-best because it at least covers the whole dialogue; SDH then
     * outranks forced because a captioned full translation still serves someone who wanted a
     * plain one, while a forced-only track leaves most of the dialogue untranslated.
     */
    fun rankOf(kind: SubtitleTrackKind): Int = when {
        kind == this -> 0
        kind == STANDARD -> 1
        kind == SDH -> 2
        else -> 3
    }

    companion object {
        val DEFAULT = STANDARD

        fun fromStorage(value: String?): SubtitleTrackKind? =
            entries.firstOrNull { it.storageValue.equals(value, ignoreCase = true) }
    }
}

const val SUBTITLE_DELAY_MIN_MS = -60_000
const val SUBTITLE_DELAY_MAX_MS = 60_000
const val SUBTITLE_DELAY_STEP_MS = 100
const val SUBTITLE_AUTO_SYNC_REACTION_COMPENSATION_MS = 300L

data class SubtitleStyleState(
    val textColor: Color = Color.White,
    val backgroundColor: Color = Color.Transparent,
    val outlineColor: Color = Color.Black,
    val outlineEnabled: Boolean = true,
    val outlineWidth: Int = 2,
    // Drop shadow behind the subtitle text (mpv sub-shadow-offset). Independent of the outline.
    val shadowEnabled: Boolean = false,
    // Shadow colour + intensity. The alpha channel is the "intensity"; the default #66000000 is a
    // soft black (0x66 ≈ 40% opacity). Only takes visible effect on a transparent background — mpv
    // aliases sub-shadow-color to sub-back-color, so an opaque background wins (see applySubtitleStyle).
    val shadowColor: Color = Color(0x66000000),
    // Shadow offset in tenths of a scaled pixel (15 = 1.5 px). Divided by 10 for mpv sub-shadow-offset.
    val shadowOffset: Int = SUBTITLE_SHADOW_OFFSET_DEFAULT,
    // Gaussian edge blur (mpv sub-blur). 0 = crisp edges.
    val blur: Int = 0,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val fontSizeSp: Int = 18,
    val bottomOffset: Int = 20,
    // Subtitle font family. Empty = player default. Values are resolved by the platform's
    // font system (mpv/libass on desktop), so only widely-available families are offered.
    val fontFamily: String = "",
    val showOnlyPreferredLanguages: Boolean = false,
    // How much of the above applies to ASS/SSA tracks, which carry their own styling. See
    // [SubtitleAssStyleMode].
    val assStyleMode: SubtitleAssStyleMode = SubtitleAssStyleMode.Original,
    // ASS/SSA font-size factor as a percentage (mpv sub-scale × 100). Only reaches ASS tracks in
    // the Resize and Override modes; plain-text tracks are sized by [fontSizeSp] as before.
    val assScalePercent: Int = SUBTITLE_ASS_SCALE_DEFAULT,
) {
    companion object {
        val DEFAULT = SubtitleStyleState()
    }
}

/** Bottom offset range. Below 0 is the floor added on Dec 11: see [subtitleMarginY]. */
const val SUBTITLE_BOTTOM_OFFSET_MIN = -10
const val SUBTITLE_BOTTOM_OFFSET_MAX = 200

/** mpv's default `sub-margin-y` (720p-relative units): the gap it keeps under a subtitle at offset 0. */
const val SUBTITLE_MPV_MARGIN_Y_DEFAULT = 22

/**
 * The `sub-margin-y` for this style, or null to leave mpv's own. Offsets 0..200 move `sub-pos` and
 * keep that margin, as they always have; offsets below 0 keep `sub-pos` at 100 and shrink the margin
 * instead, down to 0 at [SUBTITLE_BOTTOM_OFFSET_MIN]: subtitles sitting on the bottom edge.
 */
fun SubtitleStyleState.subtitleMarginY(): Int? {
    if (bottomOffset >= 0) return null
    val left = (bottomOffset - SUBTITLE_BOTTOM_OFFSET_MIN).coerceAtLeast(0)
    return SUBTITLE_MPV_MARGIN_Y_DEFAULT * left / -SUBTITLE_BOTTOM_OFFSET_MIN
}

/**
 * How much of the user's subtitle styling reaches an ASS/SSA track.
 *
 * ASS/SSA scripts are not just text: they carry their own fonts, colours, per-line `\pos()`
 * placement, signs typeset over the picture, and `	()`/`ad()` animations. Overriding them is a
 * spectrum rather than a switch, and mpv exposes exactly that spectrum through `sub-ass-override`,
 * so this maps onto it one-to-one instead of inventing its own vocabulary.
 *
 * [Original] is the default and is what the player has always done — the script decides
 * everything, and none of the style controls apply. It is the only mode that cannot break a
 * fansubbed release's typesetting, which is why nothing here is opt-out.
 */
enum class SubtitleAssStyleMode(val mpvValue: String, val label: String) {
    /** `no` — the script's own styling, positioning and animation, untouched. */
    Original("no", "Original"),

    /**
     * `scale` — the script keeps its fonts, colours, placement and animation; only
     * [SubtitleStyleState.assScalePercent] is applied on top. The mode to reach for when the only
     * complaint is that the subtitles are too small.
     */
    Resize("scale", "Resize"),

    /**
     * `force` — every `sub-*` option is forced onto the track, so the size, vertical position,
     * colours, outline and font chosen above all apply. This is the only mode that can *move* ASS
     * subtitles, and the cost is that a script's own placement goes with it: signs typeset over the
     * picture and karaoke/transform effects can end up misplaced or static.
     */
    Override("force", "Override"),
}

const val SUBTITLE_ASS_SCALE_DEFAULT = 100
const val SUBTITLE_ASS_SCALE_MIN = 50
const val SUBTITLE_ASS_SCALE_MAX = 250
const val SUBTITLE_ASS_SCALE_STEP = 5

// Shadow offset is stored in tenths so it can round-trip through the integer settings store while
// still expressing sub-pixel offsets. The default mirrors the long-standing hardcoded 1.5 px offset.
const val SUBTITLE_SHADOW_OFFSET_DEFAULT = 15
const val SUBTITLE_SHADOW_OFFSET_MIN = 0
const val SUBTITLE_SHADOW_OFFSET_MAX = 60
const val SUBTITLE_SHADOW_OFFSET_STEP = 5
const val SUBTITLE_OUTLINE_WIDTH_MIN = 0
const val SUBTITLE_OUTLINE_WIDTH_MAX = 6
const val SUBTITLE_BLUR_MIN = 0
const val SUBTITLE_BLUR_MAX = 10

/** Formats a tenths-of-a-pixel shadow offset (15 -> "1.5") for display and for mpv. */
fun subtitleShadowOffsetLabel(offsetTenths: Int): String {
    val clamped = offsetTenths.coerceIn(SUBTITLE_SHADOW_OFFSET_MIN, SUBTITLE_SHADOW_OFFSET_MAX)
    return "${clamped / 10}.${clamped % 10}"
}

/**
 * Curated subtitle font families, kept to ones that ship by default on essentially every
 * desktop so they resolve reliably. The empty entry is the player's built-in default.
 */
val SubtitleFontFamilies: List<String> = listOf(
    "",
    "Arial",
    "Verdana",
    "Tahoma",
    "Trebuchet MS",
    "Georgia",
    "Times New Roman",
    "Courier New",
)

fun subtitleFontDisplayName(fontFamily: String): String = fontFamily.ifBlank { "Default" }

/** Cycles to the next/previous curated font family, wrapping around. */
fun cycleSubtitleFontFamily(current: String, delta: Int): String {
    val index = SubtitleFontFamilies.indexOf(current).let { if (it < 0) 0 else it }
    val size = SubtitleFontFamilies.size
    val next = ((index + delta) % size + size) % size
    return SubtitleFontFamilies[next]
}

/**
 * The selectable subtitle font families for this platform. The first entry is always ""
 * (the player default). On desktop this is the user's installed system fonts, so people can
 * use any font they install (e.g. Netflix Sans) without it being shipped with the app.
 */
expect fun availableSubtitleFontFamilies(): List<String>

data class SubtitleSyncCue(
    val startTimeMs: Long,
    val endTimeMs: Long = startTimeMs + 5_000L,
    val text: String,
)

data class SubtitleAutoSyncUiState(
    val capturedPositionMs: Long? = null,
    val cues: List<SubtitleSyncCue> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

val SubtitleColorSwatches = listOf(
    Color.White,
    Color(0xFFFFD700),
    Color(0xFF00E5FF),
    Color(0xFFFF5C5C),
    Color(0xFF00FF88),
    Color(0xFF9B59B6),
    Color(0xFFF97316),
    Color(0xFF22C55E),
    Color(0xFF3B82F6),
    Color.Black,
)

val SubtitleBackgroundColorSwatches = listOf(
    Color.Transparent,
    Color.Black.copy(alpha = 0.55f),
    Color(0xFF111827).copy(alpha = 0.72f),
    Color(0xFF7F1D1D).copy(alpha = 0.68f),
    Color(0xFF064E3B).copy(alpha = 0.68f),
    Color(0xFF1E3A8A).copy(alpha = 0.68f),
)

// Shadow colour swatches keep the RGB only; the drop-shadow intensity is controlled separately via
// the alpha stepper, so these are shown at full opacity and the current alpha is preserved on pick.
val SubtitleShadowColorSwatches = listOf(
    Color.Black,
    Color(0xFF1F2937),
    Color(0xFF4B5563),
    Color(0xFF3B82F6),
    Color(0xFF7C3AED),
    Color(0xFFDC2626),
    Color.White,
)

fun Color.toStorageHexString(): String {
    fun component(value: Float): String =
        (value * 255f).roundToInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()

    return buildString {
        append('#')
        append(component(alpha))
        append(component(red))
        append(component(green))
        append(component(blue))
    }
}

fun subtitleColorFromStorage(value: String?): Color? {
    val normalized = value
        ?.trim()
        ?.removePrefix("#")
        ?.takeIf { it.length == 6 || it.length == 8 }
        ?: return null

    val argb = if (normalized.length == 6) {
        "FF$normalized"
    } else {
        normalized
    }

    val parsed = argb.toLongOrNull(16) ?: return null
    return Color(
        red = ((parsed shr 16) and 0xFF).toFloat() / 255f,
        green = ((parsed shr 8) and 0xFF).toFloat() / 255f,
        blue = (parsed and 0xFF).toFloat() / 255f,
        alpha = ((parsed shr 24) and 0xFF).toFloat() / 255f,
    )
}

/**
 * Rebuilds a colour from one packed 0xAARRGGBB integer.
 *
 * The native controls bridge only carries numbers, so the HUD's custom-colour prompt sends a colour
 * this way rather than opening a string channel through the native player. Nothing is lost: a
 * Double holds every 32-bit integer exactly.
 */
fun subtitleColorFromArgb(value: Double): Color = Color((value.toLong() and 0xFFFFFFFFL).toInt())

data class SubtitleAudioUiState(
    val audioTracks: List<AudioTrack> = emptyList(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val addonSubtitles: List<AddonSubtitle> = emptyList(),
    val isLoadingAddonSubtitles: Boolean = false,
    val addonSubtitleError: String? = null,
    val selectedAudioIndex: Int = -1,
    val selectedSubtitleIndex: Int = -1,
    val selectedAddonSubtitleId: String? = null,
    val useCustomSubtitles: Boolean = false,
    val subtitleStyle: SubtitleStyleState = SubtitleStyleState.DEFAULT,
    val showAudioModal: Boolean = false,
    val showSubtitleModal: Boolean = false,
    val activeSubtitleTab: SubtitleTab = SubtitleTab.BuiltIn,
)

@Composable
fun localizedTrackDisplayName(label: String?, language: String?, index: Int): String {
    if (!label.isNullOrBlank()) return label
    if (!language.isNullOrBlank()) return languageLabelForCode(language)
    return stringResource(Res.string.compose_player_track_number, index + 1)
}
