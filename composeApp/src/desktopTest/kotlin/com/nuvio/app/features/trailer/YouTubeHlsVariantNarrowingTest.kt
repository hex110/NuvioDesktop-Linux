package com.nuvio.app.features.trailer

import com.nuvio.app.features.preroll.StreamLoudnessBook
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeHlsVariantNarrowingTest {

    @AfterTest
    fun tearDown() {
        StreamLoudnessBook.clearForTest()
    }

    private fun extractor(requester: TrailerRequester = { _, _, _, _, _ -> error("unexpected request") }) =
        InAppYouTubeExtractor(performRequest = requester, nowMs = { 1_000_000L })

    private val sampleMaster = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="Spanish",LANGUAGE="es",DEFAULT=NO,AUTOSELECT=YES,URI="https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/234/lang/es/file/index.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="English original",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/234/lang/en/file/index.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1500000,CODECS="avc1.640028",RESOLUTION=1920x1080,FRAME-RATE=30,VIDEO-RANGE=SDR,AUDIO="234"
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/270/file/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS="vp09.00.41.08",RESOLUTION=1920x1080,FRAME-RATE=30,VIDEO-RANGE=SDR,AUDIO="234"
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/616/file/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=6000000,CODECS="vp09.00.50.08",RESOLUTION=2560x1440,FRAME-RATE=60,VIDEO-RANGE=SDR,AUDIO="234"
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/308/file/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=8000000,CODECS="vp09.02.50.10",RESOLUTION=2560x1440,FRAME-RATE=60,VIDEO-RANGE=PQ,AUDIO="234"
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/336/file/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=14000000,CODECS="vp09.00.51.08",RESOLUTION=3840x2160,FRAME-RATE=60,VIDEO-RANGE=SDR,AUDIO="234"
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/315/file/index.m3u8
    """.trimIndent()

    @Test
    fun selectsPreferredResolutionAndOriginalAudioWhileSkippingPremiumItag616() {
        val ext = extractor()
        val masterUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/id/abc/file/index.m3u8"

        val sdr1440 = ext.selectHlsVariantFromMaster(
            manifestUrl = masterUrl,
            body = sampleMaster,
            preferredHeights = listOf(1440, 2160, 1080),
            preferHdr = false,
            maxShortSide = null,
            allAudioTracks = true,
        )
        assertNotNull(sdr1440)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/308/file/index.m3u8", sdr1440.url)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/234/lang/en/file/index.m3u8", sdr1440.audioUrl)
        assertEquals(1, sdr1440.extraAudioTracks.size)
        assertEquals("es", sdr1440.extraAudioTracks.single().language)

        val hdr1440 = ext.selectHlsVariantFromMaster(
            manifestUrl = masterUrl,
            body = sampleMaster,
            preferredHeights = listOf(1440, 2160, 1080),
            preferHdr = true,
            maxShortSide = null,
        )
        assertNotNull(hdr1440)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/336/file/index.m3u8", hdr1440.url)

        val capped1080 = ext.selectHlsVariantFromMaster(
            manifestUrl = masterUrl,
            body = sampleMaster,
            preferredHeights = listOf(1440, 2160, 1080),
            preferHdr = false,
            maxShortSide = 1080,
        )
        assertNotNull(capped1080)
        // itag 616 (Premium) must be skipped even though its bandwidth is higher than itag 270.
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/270/file/index.m3u8", capped1080.url)
    }

    @Test
    fun refusesToNarrowWhenAudioGroupHasNoUri() {
        val ext = extractor()
        val masterUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/id/abc/file/index.m3u8"
        val brokenMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1920x1080,AUDIO="missing"
            https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/270/file/index.m3u8
        """.trimIndent()

        assertNull(ext.selectHlsVariantFromMaster(masterUrl, brokenMaster))
    }

    @Test
    fun masterUrlDetectionDistinguishesMasterFromAlreadyNarrowedPlaylist() {
        val ext = extractor()
        assertTrue(ext.isHlsMasterManifestUrl("https://manifest.googlevideo.com/api/manifest/hls_variant/id/x/file/index.m3u8"))
        assertFalse(ext.isHlsMasterManifestUrl("https://manifest.googlevideo.com/api/manifest/hls_playlist/id/x/file/index.m3u8"))
        assertFalse(ext.isHlsMasterManifestUrl("https://rr1---sn-a.googlevideo.com/videoplayback?itag=248"))
    }

    @Test
    fun narrowHlsManifestSourcePreservesMasterFallbackAndLoudness() = runBlocking {
        val masterUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/id/abc/file/index.m3u8"
        StreamLoudnessBook.record(listOf(masterUrl), loudnessDb = 2.0)
        val ext = extractor { url, _, _, _, _ ->
            assertEquals(masterUrl, url)
            TrailerRequestResponse(ok = true, status = 200, statusText = "OK", url = url, body = sampleMaster)
        }

        val original = TrailerPlaybackSource(videoUrl = masterUrl)
        val narrowed = ext.narrowHlsManifestSource(original)

        // NUVIO-LINUX: only Windows prefers 1440p (itag 308); elsewhere 1080p (itag 270) is picked.
        val itag = if (TrailerExtractionPlatform.preferredSeparateVideoHeights.first() == 1440) 308 else 270
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/$itag/file/index.m3u8", narrowed.videoUrl)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/234/lang/en/file/index.m3u8", narrowed.audioUrl)
        assertEquals(original, narrowed.fallback)
        assertEquals(StreamLoudnessBook.lufsFor(masterUrl), StreamLoudnessBook.lufsFor(narrowed.videoUrl))
        assertEquals(StreamLoudnessBook.lufsFor(masterUrl), StreamLoudnessBook.lufsFor(narrowed.audioUrl))
    }
}
