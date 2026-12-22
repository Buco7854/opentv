package com.buco7854.opentv.core.xtream

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XtreamTest {
    private val creds = XtreamCredentials("http://host.example:8080", "alice", "secret")

    @Test
    fun normalize_server_adds_scheme_and_explicit_port() {
        assertEquals("http://host.example:8080", Xtream.normalizeServer("host.example:8080"))
        assertEquals("http://host.example:80", Xtream.normalizeServer("http://host.example/"))
        assertEquals("https://host.example:443", Xtream.normalizeServer("https://host.example"))
        assertNull(Xtream.normalizeServer(""))
        assertNull(Xtream.normalizeServer("ht tp://bad"))
    }

    @Test
    fun owns_stream_requires_the_exact_subscription_origin_and_credentials() {
        val owned = XtreamCredentials("http://Panel.example:8080/base", "ann", "p/w")
        assertTrue(Xtream.ownsStream(owned, "http://panel.example:8080/base/movie/ann/p%2Fw/7.mkv"))
        assertTrue(Xtream.ownsStream(owned, "http://PANEL.example:8080/base/live/ann/p%2Fw/1.ts"))
        listOf(
            "https://panel.example:8080/base/movie/ann/p%2Fw/7.mkv", // another scheme
            "http://panel.example/base/movie/ann/p%2Fw/7.mkv", // another port
            "http://mirror.example:8080/base/movie/ann/p%2Fw/7.mkv", // same login, another host
            "http://panel.example:8080/movie/ann/p%2Fw/7.mkv", // outside the base path
            "http://panel.example:8080/base/movie/joann/p%2Fw/7.mkv", // a longer username
            "http://panel.example:8080/base/movie/ann/old/7.mkv", // a replaced password
            "http://panel.example:8080/base/get.php?username=ann&password=p%2Fw",
        ).forEach { assertFalse(Xtream.ownsStream(owned, it), it) }
    }

    @Test
    fun stream_url_builders() {
        assertEquals("http://host.example:8080/live/alice/secret/42.ts", Xtream.liveUrl(creds, 42))
        assertEquals("http://host.example:8080/movie/alice/secret/7.mkv", Xtream.vodUrl(creds, 7, "mkv"))
        assertEquals("http://host.example:8080/movie/alice/secret/7.mp4", Xtream.vodUrl(creds, 7, ""))
        assertEquals(
            "http://host.example:8080/series/alice/secret/991.mp4",
            Xtream.episodeUrl(creds, "991", "mp4"),
        )
    }

    @Test
    fun stream_urls_escape_credentials_that_a_path_segment_cannot_carry() {
        val awkward = XtreamCredentials("http://host.example:8080", "a/b", "p ss#1")
        // Raw, "a/b" would add a path segment and "#1" would start a fragment.
        assertEquals(
            "http://host.example:8080/live/a%2Fb/p%20ss%231/42.ts",
            Xtream.liveUrl(awkward, 42),
        )
        // Everything a segment may legally hold is left byte-identical.
        val legal = XtreamCredentials("http://host.example:8080", "a.b-c~d", "p+s=w!")
        assertEquals(
            "http://host.example:8080/live/a.b-c~d/p+s=w!/42.ts",
            Xtream.liveUrl(legal, 42),
        )
    }

    @Test
    fun catchup_url_shape() {
        val url = Xtream.catchupUrl(creds, 42, startMs = 1_700_000_000_000, durationMinutes = 90)
        assertTrue(url.startsWith("http://host.example:8080/timeshift/alice/secret/90/"))
        assertTrue(url.endsWith("/42.ts"))
        // start segment is yyyy-MM-dd:HH-mm
        val start = url.removePrefix("http://host.example:8080/timeshift/alice/secret/90/")
            .removeSuffix("/42.ts")
        assertTrue(start.matches(Regex("""\d{4}-\d{2}-\d{2}:\d{2}-\d{2}""")))
    }

    @Test
    fun detect_parses_get_php_urls_only() {
        val detected = Xtream.detect("http://host.example:8080/get.php?username=alice&password=secret&type=m3u_plus")
        assertEquals("http://host.example:8080", detected?.base)
        assertEquals("alice", detected?.user)
        assertEquals("secret", detected?.pass)
        assertNull(Xtream.detect("http://host.example/playlist.m3u8"))
    }

    @Test
    fun xmltv_url_encodes_credentials() {
        val awkward = XtreamCredentials("http://host.example:8080", "a&b", "p ss#1")
        assertEquals(
            "http://host.example:8080/xmltv.php?username=a%26b&password=p%20ss%231",
            Xtream.xmltvUrl(awkward),
        )
    }

    @Test
    fun epg_text_decodes_real_base64_and_leaves_plain_words_alone() = runTest {
        val body = """
            {"epg_listings":[
              {"start_timestamp":"1700000000","stop_timestamp":"1700003600",
               "title":"TGUgSm91cm5hbCBkdSBTb2ly","description":"TcOpdMOpbw=="},
              {"start_timestamp":"1700003600","stop_timestamp":"1700007200",
               "title":"Documentaire","description":"News"}
            ]}
        """.trimIndent()
        val api = XtreamApi { body }

        val entries = api.fetchChannelEpg(creds, 42)

        assertEquals("Le Journal du Soir", entries[0].title)
        assertEquals("M\u00e9t\u00e9o", entries[0].description)
        assertEquals("Documentaire", entries[1].title)
        assertEquals("News", entries[1].description)
    }

    @Test
    fun provider_ids_above_javascript_safe_integer_are_preserved() = runTest {
        val providerId = 9_007_199_254_740_993L
        val api = XtreamApi {
            """[{"stream_id":"$providerId","name":"Precise"}]"""
        }

        assertEquals(providerId, api.fetchLiveStreams(creds).single().streamId)
    }

    @Test
    fun unquoted_provider_ids_above_javascript_safe_integer_are_preserved() = runTest {
        val providerId = 9_007_199_254_740_993L
        val api = XtreamApi {
            """[{"stream_id":$providerId,"name":"Precise"}]"""
        }

        assertEquals(providerId, api.fetchLiveStreams(creds).single().streamId)
    }

    @Test
    fun invalid_or_oversized_provider_ids_are_rejected_without_crashing() = runTest {
        val api = XtreamApi {
            """
            [
              {"stream_id":"42","name":"Valid"},
              {"stream_id":"not-a-number","name":"Invalid"},
              {"stream_id":"9223372036854775808","name":"Oversized"},
              {"stream_id":"0","name":"Zero"},
              {"stream_id":"-1","name":"Negative"}
            ]
            """.trimIndent()
        }

        assertEquals(listOf(42L), api.fetchLiveStreams(creds).map { it.streamId })
    }

    @Test
    fun invalid_or_oversized_series_ids_are_rejected_without_crashing() = runTest {
        val api = XtreamApi {
            """
            [
              {"series_id":"9007199254740993","name":"Valid"},
              {"series_id":"series/opaque","name":"Invalid"},
              {"series_id":"9223372036854775808","name":"Oversized"}
            ]
            """.trimIndent()
        }

        assertEquals(
            listOf(9_007_199_254_740_993L),
            api.fetchSeriesList(creds).map { it.seriesId },
        )
    }

    @Test
    fun mixed_string_and_number_fields_keep_category_assignment_inputs_equal() = runTest {
        var request = 0
        val api = XtreamApi {
            request++
            if (request == 1) {
                """[{"category_id":7,"category_name":"News"}]"""
            } else {
                """[{"stream_id":"42","name":"Channel","category_id":7,"tv_archive":"1","tv_archive_duration":3}]"""
            }
        }

        val categories = api.fetchCategories(creds, "get_live_categories")
        val stream = api.fetchLiveStreams(creds).single()

        assertEquals("News", categories[stream.categoryId])
        assertEquals(3, stream.archiveDays)
    }

    @Test
    fun array_of_season_arrays_keeps_the_outer_season_number() = runTest {
        val api = XtreamApi {
            """
            {"episodes":[
              [{"id":"101","title":"First","episode_num":1}],
              [{"id":"201","title":"Second","episode_num":"1"}]
            ]}
            """.trimIndent()
        }

        assertEquals(listOf(1, 2), api.fetchSeriesEpisodes(creds, 9).map { it.season })
    }

    @Test
    fun flat_episode_array_uses_each_rows_season_fields() = runTest {
        val api = XtreamApi {
            """
            {"episodes":[
              {"id":101,"title":"First","season":"1","episode_num":1},
              {"id":"201","title":"Second","season":2,"episode_num":"1"}
            ]}
            """.trimIndent()
        }

        val episodes = api.fetchSeriesEpisodes(creds, 9)

        assertEquals(listOf("101", "201"), episodes.map { it.episodeId })
        assertEquals(listOf(1, 2), episodes.map { it.season })
    }

    @Test
    fun invalid_epg_intervals_and_overflowing_timestamps_are_skipped() = runTest {
        val api = XtreamApi {
            """
            {"epg_listings":[
              {"start_timestamp":"1700003600","stop_timestamp":"1700000000","title":"Backwards"},
              {"start_timestamp":"1700000000","stop_timestamp":"1700000000","title":"Zero"},
              {"start_timestamp":"9223372036854776","stop_timestamp":"9223372036854777","title":"Overflow"},
              {"start_timestamp":1700000000,"stop_timestamp":"1700003600","title":"Valid"}
            ]}
            """.trimIndent()
        }

        assertEquals(listOf("Valid"), api.fetchChannelEpg(creds, 42).map { it.title })
    }

    @Test
    fun overflowing_account_epoch_fields_become_absent() = runTest {
        val api = XtreamApi {
            """
            {"user_info":{
              "status":"Active",
              "exp_date":"9223372036854776",
              "created_at":"-9223372036854776"
            }}
            """.trimIndent()
        }

        val account = api.fetchAccountInfo(creds)

        assertNull(account.expiresAtMs)
        assertNull(account.createdAtMs)
    }

    @Test
    fun panel_epg_is_sorted_even_when_provider_rows_are_out_of_order() = runTest {
        val api = XtreamApi {
            """
            {"epg_listings":[
              {"start_timestamp":"1700007200","stop_timestamp":"1700010800","title":"Third"},
              {"start_timestamp":"1700000000","stop_timestamp":"1700003600","title":"First"},
              {"start_timestamp":"1700003600","stop_timestamp":"1700007200","title":"Second"}
            ]}
            """.trimIndent()
        }

        assertEquals(
            listOf("First", "Second", "Third"),
            api.fetchChannelEpg(creds, 42).map { it.title },
        )
    }
}
