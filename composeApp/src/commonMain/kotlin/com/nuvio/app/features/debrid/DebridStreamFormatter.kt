package com.nuvio.app.features.debrid

import com.nuvio.app.features.debrid.DebridStreamPresentation.isManagedDebridStream
import com.nuvio.app.features.streams.StreamClientResolve
import com.nuvio.app.features.streams.StreamClientResolveParsed
import com.nuvio.app.features.streams.StreamDebridCacheState
import com.nuvio.app.features.streams.StreamBadge
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamScorer
import com.nuvio.app.features.streams.StreamScoring
import com.nuvio.app.features.streams.StreamTraitDetector
import com.nuvio.app.features.streams.StreamUnformattedText
import com.nuvio.app.features.streams.isScorableStream
import com.nuvio.app.features.usenet.UsenetStreamFormat
import kotlin.math.abs

/**
 * What the list is showing, for the `metadata.*` fields: the title being browsed or played. [scoring]
 * fills the score fields and [runtimeMinutes] the bitrate, when the stream gives no length of its own.
 */
data class DebridTemplateContext(
    val title: String? = null,
    val year: Int? = null,
    val isSeries: Boolean? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val scoring: StreamScoring? = null,
    val runtimeMinutes: Int? = null,
)

class DebridStreamFormatter(
    private val engine: DebridStreamTemplateEngine = DebridStreamTemplateEngine(),
) {

    fun format(
        stream: StreamItem,
        settings: DebridSettings,
    ): StreamItem = format(stream, settings, facts = null)

    /** [facts] are the ones computed while filtering (upstream def203a96); null computes them here. */
    internal fun format(
        stream: StreamItem,
        settings: DebridSettings,
        facts: DebridStreamFacts?,
        context: DebridTemplateContext? = null,
    ): StreamItem {
        if (!stream.isManagedDebridStream) return stream
        val matchedBadges = stream.badges
        val preferences = DebridStreamMetadata.effectivePreferences(settings)
        val values = buildValues(
            stream = stream,
            matchedBadges = matchedBadges,
            facts = facts ?: DebridStreamMetadata.facts(stream = stream, preferences = preferences),
            preferences = preferences,
            context = context,
            withScore = settings.templatesUseScore(),
        )
        val formattedName = renderName(settings.streamNameTemplate, values)
        val formattedDescription = renderDescription(settings.streamDescriptionTemplate, values)

        return stream.copy(
            name = formattedName.ifBlank { stream.name ?: DebridProviders.displayName(serviceId(stream)) },
            description = formattedDescription.ifBlank { stream.description ?: stream.title },
            badges = stream.badges,
            unformattedText = stream.unformattedText ?: StreamUnformattedText(stream.name, stream.description),
        )
    }

    /**
     * A debrid link [DebridStreamPresentation] formatted when it loaded, formatted again from the
     * addon's own text: the list knows the title, episode and score, and the templates may have been
     * edited since. Any other stream comes back unchanged.
     */
    fun reformat(stream: StreamItem, settings: DebridSettings, context: DebridTemplateContext?): StreamItem {
        val text = stream.unformattedText ?: return stream
        if (!settings.canResolvePlayableLinks) return stream
        val original = stream.copy(name = text.name, description = text.description, unformattedText = null)
        return if (original.isManagedDebridStream) format(original, settings, facts = null, context = context) else stream
    }

    /**
     * The templates applied to any result, for Settings > Streams > Stream formatter: Custom.
     *
     * Debrid links shown by [DebridStreamPresentation] always use these templates; see [reformat]. A
     * name template left at its default keeps the row's own name: that default ("2160p RD Instant") describes a debrid link.
     * Built-in Usenet rows are formatted like any other, and keep the HTPC layout they come with while
     * no template is set. Notice rows (no release in them) are left alone.
     */
    fun formatAnyResult(
        stream: StreamItem,
        settings: DebridSettings,
        context: DebridTemplateContext? = null,
    ): StreamItem {
        if (!stream.isScorableStream) return stream
        if (settings.canResolvePlayableLinks && stream.isManagedDebridStream) return reformat(stream, settings, context)
        val keepName = settings.streamNameTemplate.trim() == DebridStreamFormatterDefaults.NAME_TEMPLATE.trim()
        if (keepName && settings.streamDescriptionTemplate.isBlank()) return stream
        val preferences = DebridStreamMetadata.effectivePreferences(settings)
        val values = buildValues(
            stream = stream,
            matchedBadges = stream.badges,
            facts = DebridStreamMetadata.facts(stream = stream, preferences = preferences),
            preferences = preferences,
            context = context,
            withScore = settings.templatesUseScore(),
        )
        val formattedName = if (keepName) "" else renderName(settings.streamNameTemplate, values)
        val formattedDescription = renderDescription(settings.streamDescriptionTemplate, values)
        return stream.copy(
            name = formattedName.ifBlank { stream.name },
            description = formattedDescription.ifBlank { stream.description },
        )
    }

    /** Scoring every row costs far more than rendering it, so only for a template that prints the score. */
    private fun DebridSettings.templatesUseScore(): Boolean =
        listOf(streamNameTemplate, streamDescriptionTemplate).any {
            it.contains("seScore", ignoreCase = true) || it.contains("debug.", ignoreCase = true)
        }

    // Not trimmed at the start: templates indent their lines with spaces, the first one included.
    private fun renderName(template: String, values: Map<String, Any?>): String =
        engine.render(template, values).trimEnd()

    private fun renderDescription(template: String, values: Map<String, Any?>): String =
        engine.render(template, values).trimEnd()

    /**
     * The fields of AIOStreams' formatter that this app can fill (formatters/engine/fields.ts,
     * read 2026-12-08). Structured data from a debrid resolver (`clientResolve`) wins; otherwise the
     * stream's traits, its file name and the addon's text. The score fields carry the app's own score
     * (Settings > Stream scoring), which plays the part of AIOStreams' stream expressions. What only an
     * AIOStreams server knows (SeaDex, matched expressions, track lists) is absent, or false where
     * AIOStreams always says yes or no.
     */
    private fun buildValues(
        stream: StreamItem,
        matchedBadges: List<StreamBadge>,
        facts: DebridStreamFacts,
        preferences: DebridStreamPreferences,
        context: DebridTemplateContext?,
        withScore: Boolean,
    ): Map<String, Any?> {
        val resolve = stream.clientResolve
        val raw = resolve?.stream?.raw
        val parsed = raw?.parsed
        val filename = raw?.filename
            ?: resolve?.filename
            ?: stream.behaviorHints.filename
            ?: stream.debridCacheStatus?.cachedName
        val releaseText = filename ?: stream.description?.lineSequence()?.firstOrNull { it.isNotBlank() }
        val fileEpisode = releaseText?.let { SEASON_EPISODE.find(it) }
        val seasons = parsed?.seasons.orEmpty().ifEmpty {
            listOfNotNull(resolve?.season ?: fileEpisode?.groupValues?.get(1)?.toIntOrNull())
        }
        val episodes = parsed?.episodes.orEmpty().ifEmpty {
            listOfNotNull(resolve?.episode ?: fileEpisode?.groupValues?.get(2)?.toIntOrNull())
        }
        val folderSeasons = parsed?.folderSeasons.orEmpty()
        val folderEpisodes = parsed?.folderEpisodes.orEmpty()
        val languages = languageNames(parsed, facts)
        val userLanguages = preferences.preferredLanguages
            .filterNot { it == DebridStreamLanguage.UNKNOWN }
            .map { TemplateLanguages.name(it.label) }
        val userLanguageKeys = userLanguages.map { it.lowercase() }.toSet()
        val uLanguages = languages.filter { it.lowercase() in userLanguageKeys }
        val editions = editions(parsed, releaseText)
        val isPack = context?.isSeries != false && (parsed?.seasonPack ?: facts.traits.isSeasonPack)
        val wholeSize = raw?.folderSize ?: facts.traits.packSizeBytes
        // Many addons give the size only in their text. A film's torrent size stands in for its file.
        val size = facts.size?.takeIf { it > 0 }
            ?: StreamTraitDetector.listSortSizeBytes(stream)
            ?: wholeSize?.takeIf { context?.isSeries == false }
        // As AIOStreams: a folder about as big as its file is that file.
        val folderSize = wholeSize?.takeUnless { size != null && abs(size - it) < size * 0.05 }
        val durationSeconds = facts.traits.durationSeconds
            ?: context?.runtimeMinutes?.takeIf { it > 0 && !isPack }?.let { it * 60L }
        val service = if (serviceId(stream) == null) TemplateService.find(stream) else null
        val serviceId = serviceId(stream) ?: service?.id
        val type = streamType(stream, resolve, service)
        val isUsenet = type == "usenet"
        val score = context?.scoring?.takeIf { withScore && it.profile.enabled }?.let { StreamScorer.score(stream, it.profile, it.context).total }
        val bestScore = context?.scoring?.profile?.let(StreamScorer::topScore)?.takeIf { it > 0 }
        val ageHours = stream.usenetPublishedAt?.takeIf { it > 0 }
            ?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) / 3_600_000L }
        val extension = filename?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) }
        val year = parsed?.year?.toString() ?: releaseText?.let { YEAR.find(it)?.value }
        val matchedBadgeNames = matchedBadges.map { it.name }
        val flags = releaseText.orEmpty()

        return linkedMapOf(
            "config.addonName" to stream.addonName,
            "stream.title" to (parsed?.parsedTitle ?: resolve?.title ?: releaseText?.let(::titleFromRelease) ?: stream.title),
            "stream.year" to year,
            "stream.filename" to filename,
            "stream.folderName" to (raw?.torrentName ?: resolve?.torrentName ?: stream.resolvedTorrentName)
                ?.takeIf { it != filename },
            "stream.size" to size,
            "stream.folderSize" to folderSize,
            "stream.bitrate" to if (size != null && durationSeconds != null && durationSeconds > 0) {
                size * 8 / durationSeconds
            } else {
                null
            },
            "stream.duration" to durationSeconds?.let { it * 1000 },
            // A Usenet release whose NZB is already kept reads 📖 in the HTPC layout.
            "stream.library" to (stream.nzbUrl != null && stream.description?.startsWith(UsenetStreamFormat.KEPT) == true),
            "stream.proxied" to false,
            "stream.private" to false,
            "stream.preloading" to false,
            "stream.seadex" to false,
            "stream.seadexBest" to false,
            "stream.age" to ageHours?.let { if (it < 24) "${it}h" else "${it / 24}d" },
            "stream.ageHours" to ageHours,
            "stream.seScore" to score?.toLong(),
            "stream.nSeScore" to if (score != null && bestScore != null) {
                (score * 100L / bestScore).coerceIn(0L, 100L)
            } else {
                null
            },
            "stream.resolution" to facts.resolution.labelUnlessUnknown(),
            "stream.quality" to facts.quality.labelUnlessUnknown(),
            "stream.encode" to facts.encode.labelUnlessUnknown(),
            "stream.visualTags" to visualTags(facts.visualTags),
            "stream.audioTags" to UsenetStreamFormat.bestAudio(facts.audioTags),
            "stream.audioChannels" to facts.audioChannels.mapNotUnknown { it.label },
            "stream.releaseGroup" to facts.releaseGroup.takeIf { it.isNotBlank() }?.let { asWritten(it, releaseText) },
            "stream.languages" to languages,
            "stream.uLanguages" to uLanguages,
            "stream.languageEmojis" to emojis(languages),
            "stream.uLanguageEmojis" to emojis(uLanguages),
            "stream.wedontknowwhatakilometeris" to emojis(languages).map { if (it == "🇬🇧") "🇺🇸🦅" else it },
            "stream.uWedontknowwhatakilometeris" to emojis(uLanguages).map { if (it == "🇬🇧") "🇺🇸🦅" else it },
            "stream.languageCodes" to languages.map(TemplateLanguages::code).distinct(),
            "stream.uLanguageCodes" to uLanguages.map(TemplateLanguages::code).distinct(),
            "stream.smallLanguageCodes" to languages.map { smallCaps(TemplateLanguages.code(it)) }.distinct(),
            "stream.uSmallLanguageCodes" to uLanguages.map { smallCaps(TemplateLanguages.code(it)) }.distinct(),
            "stream.subtitles" to stream.externalSubtitles.map { TemplateLanguages.name(it.language) }.distinct(),
            "stream.edition" to editions.firstOrNull(),
            "stream.editions" to editions,
            "stream.network" to (parsed?.network ?: raw?.network),
            "stream.indexer" to (raw?.indexer ?: raw?.tracker ?: stream.usenetIndexer ?: indexer(stream) ?: stream.sourceName),
            "stream.site" to (raw?.tracker ?: raw?.indexer),
            "stream.container" to extension,
            "stream.extension" to extension,
            "stream.season" to seasons.firstOrNull()?.toLong(),
            "stream.episode" to episodes.firstOrNull()?.toLong(),
            "stream.seasons" to seasons.map { it.toLong() },
            "stream.episodes" to episodes.map { it.toLong() },
            "stream.folderSeasons" to folderSeasons.map { it.toLong() },
            "stream.folderEpisodes" to folderEpisodes.map { it.toLong() },
            "stream.seasonEpisode" to listOfNotNull(formatRange("S", seasons), formatRange("E", episodes)),
            "stream.formattedSeasons" to formatRange("S", seasons),
            "stream.formattedEpisodes" to formatRange("E", episodes),
            "stream.formattedFolderSeasons" to formatRange("S", folderSeasons),
            "stream.formattedFolderEpisodes" to formatRange("E", folderEpisodes),
            "stream.seasonPack" to isPack,
            "stream.seeders" to seeders(stream),
            "stream.infoHash" to (stream.infoHash ?: resolve?.infoHash),
            "stream.type" to type,
            "stream.repack" to REPACK.containsMatchIn(flags),
            "stream.proper" to PROPER.containsMatchIn(flags),
            "stream.unrated" to (parsed?.unrated == true || UNRATED.containsMatchIn(flags)),
            "stream.uncensored" to UNCENSORED.containsMatchIn(flags),
            "stream.upscaled" to facts.traits.isAiEnhanced,
            "stream.regraded" to REGRADED.containsMatchIn(flags),
            "stream.dubbed" to DUBBED.containsMatchIn(flags),
            "stream.subbed" to SUBBED.containsMatchIn(flags),
            "stream.regexMatched" to matchedBadgeNames.firstOrNull(),
            "stream.rankedRegexMatched" to matchedBadgeNames,
            // Not the badges: they are drawn on the row, and templates print this list as text.
            "stream.rseMatched" to emptyList<String>(),
            "service.id" to serviceId,
            // Usenet plays at once, so it counts as cached, as it does for scoring.
            "service.cached" to (serviceCached(stream, resolve) ?: service?.cached ?: true.takeIf { isUsenet }),
            "service.shortName" to TemplateService.shortName(serviceId),
            "service.name" to TemplateService.displayName(serviceId),
            "addon.name" to stream.addonName,
            "addon.presetId" to stream.addonId,
            "metadata.title" to context?.title,
            "metadata.year" to context?.year?.toLong(),
            "metadata.type" to context?.isSeries?.let { if (it) "series" else "movie" },
            "metadata.queryType" to context?.isSeries?.let { if (it) "series" else "movie" },
            "metadata.season" to (context?.season ?: seasons.firstOrNull().takeIf { context?.isSeries == true })?.toLong(),
            "metadata.episode" to (context?.episode ?: episodes.firstOrNull().takeIf { context?.isSeries == true })?.toLong(),
            "user.languages" to userLanguages,
        )
    }

    private fun serviceId(stream: StreamItem): String? =
        stream.debridCacheStatus?.providerId
            ?: stream.clientResolve?.service
            ?: stream.streamData?.serviceId

    private fun serviceCached(stream: StreamItem, resolve: StreamClientResolve?): Boolean? =
        when (stream.debridCacheStatus?.state) {
            StreamDebridCacheState.CACHED -> true
            StreamDebridCacheState.NOT_CACHED -> false
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.UNKNOWN,
            // Falls through to the addon's own flags so the displayed cache state matches the one
            // StreamTraitDetector scores.
            null -> resolve?.isCached ?: stream.streamData?.serviceCached
        }

    /** AIOStreams' stream types: debrid, usenet, p2p, youtube, http. */
    private fun streamType(stream: StreamItem, resolve: StreamClientResolve?, service: TemplateService?): String? =
        when {
            stream.debridCacheStatus != null -> "debrid"
            !stream.streamData?.type.isNullOrBlank() -> stream.streamData?.type?.lowercase()
            resolve?.type.equals("debrid", ignoreCase = true) -> "debrid"
            stream.nzbUrl != null -> "usenet"
            service != null -> "debrid"
            resolve?.type.equals("torrent", ignoreCase = true) -> "p2p"
            stream.infoHash != null -> "p2p"
            stream.ytId != null -> "youtube"
            stream.url != null -> "http"
            else -> resolve?.type?.lowercase()
        }

    private fun editions(parsed: StreamClientResolveParsed?, releaseText: String?): List<String> {
        parsed?.edition?.takeIf { it.isNotBlank() }?.let { return listOf(it) }
        val text = releaseText.orEmpty()
        return buildList {
            if (parsed?.extended == true || EXTENDED.containsMatchIn(text)) add("Extended")
            if (parsed?.theatrical == true || THEATRICAL.containsMatchIn(text)) add("Theatrical")
            if (parsed?.remastered == true || REMASTERED.containsMatchIn(text)) add("Remastered")
            if (parsed?.unrated == true || UNRATED.containsMatchIn(text)) add("Unrated")
            if (DIRECTORS_CUT.containsMatchIn(text)) add("Director's Cut")
            if (IMAX.containsMatchIn(text)) add("IMAX")
        }
    }

    /** "S01", or "S01-05" for a run, as AIOStreams writes them; null when there are none. */
    private fun formatRange(prefix: String, numbers: List<Int>): String? {
        if (numbers.isEmpty()) return null
        val first = numbers.first().twoDigits()
        return if (numbers.size == 1) "$prefix$first" else "$prefix$first-${numbers.last().twoDigits()}"
    }

    private fun Int.twoDigits(): String = toString().padStart(2, '0')

    private fun languageNames(parsed: StreamClientResolveParsed?, facts: DebridStreamFacts): List<String> =
        parsed?.languages.orEmpty()
            .ifEmpty { facts.languages.filterNot { it == DebridStreamLanguage.UNKNOWN }.map { it.label } }
            .map(TemplateLanguages::name)
            .distinctBy { it.lowercase() }

    private fun emojis(languages: List<String>): List<String> =
        languages.map { TemplateLanguages.emoji(it) ?: it }.distinct()

    private fun smallCaps(text: String): String =
        text.map { char -> SMALL_CAPS[char.uppercaseChar()] ?: char }.joinToString("")

    /**
     * The tags as AIOStreams lists them: one per format. "HDR+DV", "DV Only" and "HDR Only" exist for
     * filtering, and HDR10+ is not also HDR10 and HDR.
     */
    private fun visualTags(tags: List<DebridStreamVisualTag>): List<String> {
        val implied = buildSet {
            add(DebridStreamVisualTag.HDR_DV)
            add(DebridStreamVisualTag.DV_ONLY)
            add(DebridStreamVisualTag.HDR_ONLY)
            if (DebridStreamVisualTag.HDR10_PLUS in tags) add(DebridStreamVisualTag.HDR10)
            if (DebridStreamVisualTag.HDR10_PLUS in tags || DebridStreamVisualTag.HDR10 in tags) add(DebridStreamVisualTag.HDR)
        }
        return tags.filterNot { it in implied }.mapNotUnknown { it.label }
    }

    /** [group] with the capitals the release name gives it; the trait parser works in lower case. */
    private fun asWritten(group: String, releaseText: String?): String {
        val start = releaseText?.lastIndexOf(group, ignoreCase = true) ?: -1
        return if (start < 0) group else releaseText!!.substring(start, start + group.length)
    }

    /** Torrentio and others name the tracker after an emoji: "⚙️ ThePirateBay". */
    private fun indexer(stream: StreamItem): String? =
        listOfNotNull(stream.title, stream.description)
            .firstNotNullOfOrNull { INDEXER.find(it)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty) }

    /** Torrentio, Comet and AIOStreams put seeders in the text as "👤 42". */
    private fun seeders(stream: StreamItem): Long? =
        listOfNotNull(stream.name, stream.title, stream.description)
            .firstNotNullOfOrNull { SEEDERS.find(it)?.groupValues?.get(1)?.toLongOrNull() }

    /** The words of a release name before its year or episode: "The.Bear.S03E01..." gives "The Bear". */
    private fun titleFromRelease(release: String): String? {
        val name = release.substringAfterLast('/').substringAfterLast('\\').replace(SITE_TAG, "")
        val cut = listOfNotNull(SEASON_EPISODE.find(name)?.range?.first, YEAR.find(name)?.range?.first).minOrNull()
            ?: return null
        return name.substring(0, cut).replace('.', ' ').replace('_', ' ').trim(' ', '-', '(', '[').takeIf { it.isNotBlank() }
    }

    private inline fun <T> List<T>.mapNotUnknown(label: (T) -> String): List<String> =
        map(label).filterNot { it.equals("Unknown", ignoreCase = true) }

    private fun DebridStreamResolution.labelUnlessUnknown(): String? =
        label.takeUnless { this == DebridStreamResolution.UNKNOWN }

    private fun DebridStreamQuality.labelUnlessUnknown(): String? =
        label.takeUnless { this == DebridStreamQuality.UNKNOWN }

    private fun DebridStreamEncode.labelUnlessUnknown(): String? =
        label.takeUnless { this == DebridStreamEncode.UNKNOWN }

    private companion object {
        val SEASON_EPISODE = Regex("\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})\\b", RegexOption.IGNORE_CASE)
        val YEAR = Regex("\\b(19\\d{2}|20\\d{2})\\b")
        val SEEDERS = Regex("(?:👤|👥)\\s*(\\d+)")
        val INDEXER = Regex("(?:⚙\\uFE0F?|🔎|🔍)\\s*([\\p{L}\\p{N}][\\p{L}\\p{N} ._+'-]*)")
        val REPACK = Regex("\\bREPACK\\d?\\b", RegexOption.IGNORE_CASE)
        val PROPER = Regex("\\bPROPER\\b", RegexOption.IGNORE_CASE)
        val UNCENSORED = Regex("\\bUNCENSORED\\b", RegexOption.IGNORE_CASE)
        val REGRADED = Regex("\\bREGRADED?\\b", RegexOption.IGNORE_CASE)
        val DUBBED = Regex("\\bDUB(BED)?\\b", RegexOption.IGNORE_CASE)
        val SUBBED = Regex("\\bSUB(BED|S)?\\b", RegexOption.IGNORE_CASE)
        val EXTENDED = Regex("\\bEXTENDED\\b", RegexOption.IGNORE_CASE)
        val THEATRICAL = Regex("\\bTHEATRICAL\\b", RegexOption.IGNORE_CASE)
        val REMASTERED = Regex("\\bREMASTERED\\b", RegexOption.IGNORE_CASE)
        val UNRATED = Regex("\\bUNRATED\\b", RegexOption.IGNORE_CASE)
        val DIRECTORS_CUT = Regex("\\bDIRECTOR'?S[ .]CUT\\b", RegexOption.IGNORE_CASE)
        val IMAX = Regex("\\bIMAX\\b", RegexOption.IGNORE_CASE)
        /** A site's or fansub group's tag before the title: "【www.example.com】", "[Group] ". */
        val SITE_TAG = Regex("^(?:\\s*(?:【[^】]*】|\\[[^\\]]*\\]))+[ ._-]*")
        val SMALL_CAPS: Map<Char, Char> = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".zip("ᴀʙᴄᴅᴇғɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ").toMap()
    }
}
