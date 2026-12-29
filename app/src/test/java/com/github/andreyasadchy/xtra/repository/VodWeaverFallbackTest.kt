package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VodWeaverFallbackTest {

    @Test
    fun resolveVodAccessTokenHeaders_stripsDeviceIdCaseInsensitivelyWhenIntegrityOff() {
        val raw = mapOf(
            C.HEADER_CLIENT_ID to PlayerRepository.ANDROID_MOBILE_CLIENT_ID,
            C.HEADER_TOKEN to "OAuth secret",
            "x-device-id" to "abc123",
        )
        val cleaned = PlayerRepository.resolveVodAccessTokenHeaders(raw, enableIntegrity = false)
        assertFalse(cleaned.keys.any { it.equals("X-Device-Id", ignoreCase = true) })
        assertEquals("OAuth secret", cleaned[C.HEADER_TOKEN])

        val integrity = PlayerRepository.resolveVodAccessTokenHeaders(raw, enableIntegrity = true)
        assertEquals("abc123", integrity["x-device-id"])
    }

    @Test
    fun buildAnonymousAndroidVodHeaders_containsOnlyAndroidClientId() {
        val headers = PlayerRepository.buildAnonymousAndroidVodHeaders()
        assertEquals(mapOf(C.HEADER_CLIENT_ID to PlayerRepository.ANDROID_MOBILE_CLIENT_ID), headers)
        assertFalse(headers.containsKey(C.HEADER_TOKEN))
        assertFalse(headers.containsKey("X-Device-Id"))
    }

    @Test
    fun isWeaverVodMaster_detectsWeaverClusterAndElasticWeaverOnly() {
        val weaverCluster = """
            #EXTM3U
            #EXT-X-TWITCH-INFO:NODE="video-weaver.fra02",MANIFEST-NODE-TYPE="weaver_cluster"
            #EXT-X-STREAM-INF:BANDWIDTH=6500000,RESOLUTION=1920x1080
            https://video-weaver.fra02.hls.ttvnw.net/v1/playlist/abc.m3u8
        """.trimIndent()
        assertTrue(PlayerRepository.isWeaverVodMaster(weaverCluster))

        val elasticWeaver = """
            #EXTM3U
            https://d123.elastic-weaver.ttvnw.net/v1/playlist/xyz.m3u8
        """.trimIndent()
        assertTrue(PlayerRepository.isWeaverVodMaster(elasticWeaver))

        val cloudfront = """
            #EXTM3U
            #EXT-X-TWITCH-INFO:CLUSTER="cloudfront_vod",MANIFEST-NODE-TYPE="cloudfront_vod"
            #EXT-X-STREAM-INF:BANDWIDTH=6500000,RESOLUTION=1920x1080
            https://d2nvs31859zcd8.cloudfront.net/abc/chunked/index-dvr.m3u8
        """.trimIndent()
        assertFalse(PlayerRepository.isWeaverVodMaster(cloudfront))
        assertFalse(PlayerRepository.isWeaverVodMaster(null))
        assertFalse(PlayerRepository.isWeaverVodMaster(""))
    }

    @Test
    fun buildVodUsherQueryParams_includesPlatformAndTokenFields() {
        val params = PlayerRepository.buildVodUsherQueryParams(
            platform = "android",
            supportedCodecs = "av1,h265,h264",
            signature = "sig1",
            token = "tok1",
            randomP = 4242,
        ).toMap()
        assertEquals("android", params["platform"])
        assertEquals("4242", params["p"])
        assertEquals("sig1", params["sig"])
        assertEquals("tok1", params["token"])
        assertEquals("av1,h265,h264", params["supported_codecs"])
        assertEquals("true", params["allow_source"])
    }

    @Test
    fun parseVodRestrictedBitrates_extractsQualitiesAndHandlesMalformedJson() {
        val token = """{"chansub":{"restricted_bitrates":["chunked","720p60",""]}}"""
        assertEquals(listOf("chunked", "720p60"), PlayerRepository.parseVodRestrictedBitrates(token))
        assertEquals(emptyList<String>(), PlayerRepository.parseVodRestrictedBitrates("{invalid"))
        assertEquals(emptyList<String>(), PlayerRepository.parseVodRestrictedBitrates(null))
    }

    @Test
    fun resolveNonWeaverVodCandidate_returnsWebImmediatelyWhenNotWeaver() = runTest {
        val calls = mutableListOf<String>()
        val result = PlayerRepository.resolveNonWeaverVodCandidate(
            baseHeaders = mapOf(C.HEADER_CLIENT_ID to "cid"),
            enableIntegrity = false,
            fetchCandidate = { platform, _, _ ->
                calls.add(platform)
                "https://usher.ttvnw.net/vod/v2/1.m3u8?platform=$platform" to listOf("chunked")
            },
            probeMaster = { "#EXTM3U\nhttps://d1.cloudfront.net/chunked/index-dvr.m3u8" },
        )
        assertEquals(listOf("web"), calls)
        assertTrue(result.first.contains("platform=web"))
    }

    @Test
    fun resolveNonWeaverVodCandidate_fallsBackToAuthenticatedAndroidOnWeaver() = runTest {
        val calls = mutableListOf<Pair<String, Boolean>>()
        var detected = false
        val result = PlayerRepository.resolveNonWeaverVodCandidate(
            baseHeaders = mapOf(C.HEADER_CLIENT_ID to "cid", C.HEADER_TOKEN to "OAuth tok"),
            enableIntegrity = true,
            fetchCandidate = { platform, headers, integrity ->
                calls.add(platform to headers.containsKey(C.HEADER_TOKEN))
                if (platform == "android") assertFalse(integrity)
                "https://usher.ttvnw.net/vod/v2/1.m3u8?platform=$platform" to emptyList()
            },
            probeMaster = { url ->
                if (url.contains("platform=web")) {
                    "#EXTM3U\n#EXT-X-TWITCH-INFO:MANIFEST-NODE-TYPE=\"weaver_cluster\""
                } else {
                    "#EXTM3U\nhttps://d1.cloudfront.net/chunked/index-dvr.m3u8"
                }
            },
            onWeaverDetected = { detected = true },
        )
        assertTrue(detected)
        assertEquals(listOf("web" to true, "android" to true), calls)
        assertTrue(result.first.contains("platform=android"))
    }

    @Test
    fun resolveNonWeaverVodCandidate_fallsBackToAnonymousAndroidWhenAuthAndroidAlsoHitsWeaver() = runTest {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = PlayerRepository.resolveNonWeaverVodCandidate(
            baseHeaders = mapOf(C.HEADER_CLIENT_ID to "cid", C.HEADER_TOKEN to "OAuth tok"),
            enableIntegrity = false,
            fetchCandidate = { platform, headers, _ ->
                val hasAuth = headers.containsKey(C.HEADER_TOKEN)
                calls.add(platform to hasAuth)
                "https://usher.ttvnw.net/vod/v2/1.m3u8?platform=$platform&auth=$hasAuth" to emptyList()
            },
            probeMaster = { url ->
                if (url.contains("auth=false")) {
                    "#EXTM3U\nhttps://d1.cloudfront.net/chunked/index-dvr.m3u8"
                } else {
                    "#EXTM3U\nhttps://elastic-weaver.ttvnw.net/v1/playlist/30s.m3u8"
                }
            },
        )
        assertEquals(listOf("web" to true, "android" to true, "android" to false), calls)
        assertTrue(result.first.contains("platform=android&auth=false"))
    }

    @Test
    fun resolveNonWeaverVodCandidate_returnsWebCandidateWhenAllFallbacksFailOrHitWeaver() = runTest {
        val result = PlayerRepository.resolveNonWeaverVodCandidate(
            baseHeaders = mapOf(C.HEADER_CLIENT_ID to "cid"),
            enableIntegrity = false,
            fetchCandidate = { platform, _, _ ->
                if (platform == "android") throw IllegalStateException("network failure")
                "https://usher.ttvnw.net/vod/v2/1.m3u8?platform=$platform" to listOf("720p60")
            },
            probeMaster = { "#EXTM3U\nweaver_cluster" },
        )
        assertTrue(result.first.contains("platform=web"))
        assertEquals(listOf("720p60"), result.second)
    }

    @Test(expected = CancellationException::class)
    fun resolveNonWeaverVodCandidate_rethrowsCancellationException() = runTest {
        PlayerRepository.resolveNonWeaverVodCandidate(
            baseHeaders = mapOf(C.HEADER_CLIENT_ID to "cid"),
            enableIntegrity = false,
            fetchCandidate = { platform, _, _ ->
                if (platform == "android") throw CancellationException("cancelled")
                "https://usher.ttvnw.net/vod/v2/1.m3u8?platform=$platform" to emptyList()
            },
            probeMaster = { "#EXTM3U\nweaver_cluster" },
        )
    }
}
