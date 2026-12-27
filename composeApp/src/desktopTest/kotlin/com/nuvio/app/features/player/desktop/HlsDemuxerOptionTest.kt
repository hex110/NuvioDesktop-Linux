package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HlsDemuxerOptionTest {

    @Test
    fun hlsPlaylistsGetAConnectionPerRequest() {
        assertEquals(
            "demuxer-lavf-o=http_persistent=0,extension_picky=0",
            hlsDemuxerMpvOption("https://cdn.example/tv/1/S03/E01/master.m3u8"),
        )
        assertEquals(
            "demuxer-lavf-o=http_persistent=0,extension_picky=0",
            hlsDemuxerMpvOption("https://cdn.example/v/index.m3u8?token=abc"),
        )
    }

    @Test
    fun otherSourcesAreLeftAlone() {
        assertNull(hlsDemuxerMpvOption("https://cdn.example/movie.mkv"))
        assertNull(hlsDemuxerMpvOption("https://cdn.example/manifest.mpd"))
    }

    @Test
    fun youtubeGooglevideoHlsKeepsPersistentConnections() {
        assertNull(
            hlsDemuxerMpvOption("https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8"),
        )
        assertNull(
            hlsDemuxerMpvOption("https://rr1---sn-abc.googlevideo.com/api/manifest/hls_playlist/expire/1/file/index.m3u8"),
        )
    }
}
