package com.spydermahn.nuvioremote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** The feeds the PC serves, as the chips name them. Wire names match the PC's PhoneRemoteLibraryLines. */
private enum class YouTubeFeed(val wire: String, val label: String) {
    Home("home", "Home"),
    Subscriptions("subscriptions", "Subscriptions"),
    History("history", "History"),
}

/** How long typing has to pause before YouTube is searched on the PC. */
private const val YOUTUBE_SEARCH_PAUSE_MS = 600L

/**
 * The PC's signed-in YouTube account: its Home, Subscriptions and History feeds, and YouTube search. Tapping a video
 * plays it in the PC's YouTube player, then goes back to the remote to drive it.
 */
@Composable
fun YouTubeScreen(state: UiState, viewModel: RemoteViewModel, onPlayed: () -> Unit) {
    var feedName by rememberSaveable { mutableStateOf(YouTubeFeed.Home.name) }
    val feed = YouTubeFeed.entries.firstOrNull { it.name == feedName } ?: YouTubeFeed.Home
    var query by rememberSaveable { mutableStateOf("") }
    val searching = query.trim().length >= 2

    LaunchedEffect(state.link, feed) {
        if (state.link == Link.Connected) viewModel.loadYouTube(feed.wire)
    }
    LaunchedEffect(query) {
        delay(YOUTUBE_SEARCH_PAUSE_MS)
        viewModel.searchYouTube(query)
    }

    val feedState = state.youtube[feed.wire]
    val search = state.youtubeSearch?.takeIf { searching && it.query.equals(query.trim(), ignoreCase = true) }
    val videos = if (searching) search?.videos.orEmpty() else feedState?.videos.orEmpty()
    val loading = if (searching) search?.loading ?: true else feedState?.loading ?: true
    val error = if (searching) search?.error else feedState?.error
    val play: (YouTubeVideoInfo) -> Unit = { video ->
        viewModel.playYouTube(video)
        onPlayed()
    }

    Column(Modifier.fillMaxSize()) {
        val voice = rememberVoiceInput("Search YouTube", onText = { query = it })
        LibraryHeader(
            "YouTube",
            "Your YouTube account on ${state.current?.name ?: "the PC"}",
            query,
            { query = it },
            "Search YouTube",
            loading && videos.isNotEmpty(),
            onRefresh = {
                if (searching) {
                    viewModel.searchYouTube("")
                    viewModel.searchYouTube(query)
                } else {
                    viewModel.loadYouTube(feed.wire, force = true)
                }
            },
            onMic = voice,
        )
        if (!searching) Chips(YouTubeFeed.entries.map { it.label }, feed.label) { label ->
            YouTubeFeed.entries.firstOrNull { it.label == label }?.let { feedName = it.name }
        }
        if (videos.isEmpty()) {
            YouTubeEmpty(
                loading = loading && error == null,
                error = error,
                empty = if (searching) "Nothing found on YouTube for \"${query.trim()}\"." else "Nothing in ${feed.label} yet.",
                onRetry = {
                    if (searching) {
                        viewModel.searchYouTube("")
                        viewModel.searchYouTube(query)
                    } else {
                        viewModel.loadYouTube(feed.wire, force = true)
                    }
                },
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "header") {
                    SectionRow(
                        when {
                            searching && loading -> "YouTube · searching…"
                            searching -> "YouTube"
                            else -> feed.label
                        },
                        if (videos.size == 1) "1 video" else "${videos.size} videos",
                    )
                    error?.let { Text(it, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
                }
                // A feed can list the same video twice (a re-upload, History); the index keeps keys unique.
                items(videos.withIndex().toList(), key = { (i, v) -> "${v.videoId}#$i" }) { (_, video) ->
                    YouTubeVideoRow(video) { play(video) }
                }
            }
        }
    }
}

@Composable
private fun YouTubeVideoRow(video: YouTubeVideoInfo, onClick: () -> Unit) {
    val g = LocalGlass.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).tapOrHold(onHold = null, onTap = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(156.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))) {
            RemoteImage(url = video.thumbnail, fallback = null, placeholder = video.title, modifier = Modifier.fillMaxSize())
            video.duration?.let { duration ->
                Text(
                    duration,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .background(Color(0xCC0E0F14), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            video.watchedPercent?.takeIf { it > 0 }?.let { percent ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxWidth(percent / 100f).height(3.dp).background(Color(0xFFE53935)))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(video.title, color = g.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            video.channel?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            video.details?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun YouTubeEmpty(loading: Boolean, error: String?, empty: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when {
            loading -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("Asking YouTube on the PC…", color = Muted)
            }
            error != null -> {
                Text(error, color = Muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onRetry) { Text("Try again") }
            }
            else -> Text(empty, color = Muted, textAlign = TextAlign.Center)
        }
    }
}
