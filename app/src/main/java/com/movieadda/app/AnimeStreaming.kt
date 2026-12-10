package com.movieadda.app

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class AnimeSeries(val id: String, val title: String)
data class AnimeEpisode(val id: String, val title: String, val number: String)
data class AnimeStream(val url: String, val headers: Map<String, String> = emptyMap())

/**
 * AllAnime-compatible anime catalogue/episode resolver.
 * Uses the provider API structure included in the supplied Zangetsu archive.
 * Only direct media and AllAnime clock links are resolved here; embed hosts
 * requiring their own extractor are skipped rather than treated as playable files.
 */
object AnimeStreaming {
    private const val API = "https://api.allanime.day/api"
    private const val REFERER = "https://youtu-chan.com"
    private const val ORIGIN = "https://youtu-chan.com"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:150.0) Gecko/20100101 Firefox/150.0"
    private const val SOURCE_HASH = "d405d0edd690624b66baba3068e0edc3ac90f1597d898a1ec8db4e5c43c00fec"
    private const val KEY_SEED = "Xot36i3lK3:v1"

    private val hexMap = mapOf(
        "79" to "A","7a" to "B","7b" to "C","7c" to "D","7d" to "E","7e" to "F","7f" to "G",
        "70" to "H","71" to "I","72" to "J","73" to "K","74" to "L","75" to "M","76" to "N","77" to "O",
        "68" to "P","69" to "Q","6a" to "R","6b" to "S","6c" to "T","6d" to "U","6e" to "V","6f" to "W",
        "60" to "X","61" to "Y","62" to "Z","59" to "a","5a" to "b","5b" to "c","5c" to "d","5d" to "e",
        "5e" to "f","5f" to "g","50" to "h","51" to "i","52" to "j","53" to "k","54" to "l","55" to "m",
        "56" to "n","57" to "o","48" to "p","49" to "q","4a" to "r","4b" to "s","4c" to "t","4d" to "u",
        "4e" to "v","4f" to "w","40" to "x","41" to "y","42" to "z","08" to "0","09" to "1","0a" to "2",
        "0b" to "3","0c" to "4","0d" to "5","0e" to "6","0f" to "7","00" to "8","01" to "9","15" to "-",
        "16" to ".","67" to "_","46" to "~","02" to ":","17" to "/","07" to "?","1b" to "#","63" to "[",
        "65" to "]","78" to "@","19" to "!","1c" to "$","1e" to "&","10" to "(","11" to ")","12" to "*",
        "13" to "+","14" to ",","03" to ";","05" to "=","1d" to "%"
    )

    private suspend fun request(url: String, method: String = "GET", body: String? = null, extraHeaders: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 20000
                requestMethod = method
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Referer", REFERER)
                setRequestProperty("Origin", ORIGIN)
                setRequestProperty("User-Agent", UA)
                extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            try {
                val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (c.responseCode !in 200..299) error("Anime source HTTP ${c.responseCode}")
                text
            } finally { c.disconnect() }
        }

    private suspend fun post(query: String, variables: JSONObject): JSONObject {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        return JSONObject(request(API, "POST", body))
    }

        val dollar = '$'
        val searchQuery = """query(${dollar}search: SearchInput ${dollar}limit: Int ${dollar}page: Int ${dollar}translationType: VaildTranslationTypeEnumType ${dollar}countryOrigin: VaildCountryOriginEnumType) { shows(search:${dollar}search limit:${dollar}limit page:${dollar}page translationType:${dollar}translationType countryOrigin:${dollar}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val dollar = ' = """query (${dollar}showId: String!) { show(_id:${dollar}showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
${ "}" }showId: String!) { show(_id:${ "${" }'
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
${ "}" }showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}

        val showQuery = """query (${dollar}showId: String!) { show(_id:${dollar}showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
${ "}" }showId: String!) { show(_id:${ "${" }'
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
${ "}" }showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search: SearchInput ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page: Int ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType: VaildTranslationTypeEnumType ${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin: VaildCountryOriginEnumType) { shows(search:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}search limit:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}limit page:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}page translationType:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}translationType countryOrigin:${"${"}'
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
{"}"}countryOrigin) { edges { _id name } } }"""
        val vars = JSONObject()
            .put("search", JSONObject().put("allowAdult", false).put("allowUnknown", false).put("query", title))
            .put("limit", 20).put("page", 1).put("translationType", "sub").put("countryOrigin", "ALL")
        val response = post(searchQuery, vars)
        val edges = response.optJSONObject("data")?.optJSONObject("shows")?.optJSONArray("edges") ?: JSONArray()
        val target = title.lowercase().replace(Regex("[^a-z0-9]"), "")
        val found = mutableListOf<AnimeSeries>()
        for (i in 0 until edges.length()) {
            val item = edges.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            val name = item.optString("name")
            if (id.isNotBlank() && name.isNotBlank()) found += AnimeSeries(id, name)
        }
        return found.sortedBy { series ->
            val normalized = series.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            if (normalized == target) 0 else if (normalized.startsWith(target) || target.startsWith(normalized)) 1 else 2
        }
    }

    suspend fun episodes(series: AnimeSeries): List<AnimeEpisode> {
        val showQuery = """query ($showId: String!) { show(_id:$showId) { _id name availableEpisodes availableEpisodesDetail } }"""
        val detail = post(showQuery, JSONObject().put("showId", series.id))
            .optJSONObject("data")?.optJSONObject("show") ?: return emptyList()
        val detailEpisodes = detail.optJSONObject("availableEpisodesDetail")?.optJSONArray("sub")
        val out = mutableListOf<AnimeEpisode>()
        if (detailEpisodes != null) {
            for (i in 0 until detailEpisodes.length()) {
                val n = detailEpisodes.optString(i)
                out += AnimeEpisode("allanime://${series.id}/sub/$n", "Episode $n", n)
            }
        }
        if (out.isEmpty()) {
            val count = detail.optJSONObject("availableEpisodes")?.optInt("sub", 0) ?: 0
            for (i in 1..count.coerceAtMost(300)) out += AnimeEpisode("allanime://${series.id}/sub/$i", "Episode $i", i.toString())
        }
        return out.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    suspend fun episodes(title: String): List<AnimeEpisode> {
        val first = series(title).firstOrNull() ?: return emptyList()
        return episodes(first)
    }

    suspend fun stream(episode: AnimeEpisode): AnimeStream {
        val parts = episode.id.removePrefix("allanime://").split("/")
        require(parts.size >= 3) { "Invalid anime episode" }
        val showId = parts[0]
        val mode = if (parts[1] == "dub") "dub" else "sub"
        val episodeNo = parts[2]
        val vars = JSONObject().put("showId", showId).put("translationType", mode).put("episodeString", episodeNo)
        val variables = URLEncoder.encode(vars.toString(), "UTF-8")
        val extensions = URLEncoder.encode(JSONObject().put("persistedQuery",
            JSONObject().put("version", 1).put("sha256Hash", SOURCE_HASH)).toString(), "UTF-8")
        val result = JSONObject(request("$API?variables=$variables&extensions=$extensions"))
        val data = result.optJSONObject("data") ?: JSONObject()
        val sourceArray = when {
            data.has("tobeparsed") -> decryptSources(data.optString("tobeparsed"))
            data.optJSONObject("episode")?.optJSONArray("sourceUrls") != null ->
                data.optJSONObject("episode")!!.optJSONArray("sourceUrls")!!
            else -> JSONArray()
        }
        val candidates = mutableListOf<String>()
        for (i in 0 until sourceArray.length()) {
            val source = sourceArray.optJSONObject(i) ?: continue
            val name = source.optString("sourceName")
            val raw = source.optString("sourceUrl")
            if (name == "Ss-Hls") continue
            if (name in setOf("Ok", "Mp4", "Sl-mp4") && raw.startsWith("http")) {
                val embed = resolveEmbed(name, raw)
                if (embed != null) candidates += embed
                continue
            }
            if (raw.startsWith("--")) {
                val path = decodeSourceUrl(raw)
                if (path.contains("/apivtwo/clock")) {
                    val clock = JSONObject(request("https://allanime.day$path"))
                    val links = clock.optJSONArray("links") ?: JSONArray()
                    for (j in 0 until links.length()) {
                        val link = links.optJSONObject(j) ?: continue
                        val u = link.optString("link").ifBlank { link.optString("url") }
                        if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4") || link.optBoolean("hls"))) {
                            candidates += u
                        }
                    }
                }
            } else if (raw.startsWith("http") && name !in setOf("Ok", "Mp4", "Sl-mp4")) {
                if (raw.contains(".m3u8") || raw.contains(".mp4") || raw.contains(".mpd")) candidates += raw
            }
        }
        val playable = candidates.firstOrNull() ?: error("No direct playable link found for this episode. This episode may require an external embed extractor.")
        return AnimeStream(playable, mapOf("Referer" to REFERER, "User-Agent" to UA))
    }

    private suspend fun resolveEmbed(sourceName: String, embedUrl: String): String? {
        return try {
            when (sourceName) {
                "Ok" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    val attr = Regex("data-options=\\\"([^\\\"]*)\\\"").find(html)?.groupValues?.get(1) ?: return null
                    val decoded = attr.replace("&quot;", "\"").replace("&amp;", "&")
                    val options = JSONObject(decoded)
                    val flashvars = options.optJSONObject("flashvars") ?: return null
                    val metadata = JSONObject(flashvars.optString("metadata", "{}"))
                    val hls = metadata.optString("hlsMasterPlaylistUrl")
                        .ifBlank { metadata.optString("hlsManifestUrl") }
                        .ifBlank { metadata.optString("ondemandHls") }
                    if (hls.startsWith("http")) hls
                    else {
                        val videos = metadata.optJSONArray("videos") ?: return null
                        (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("url") }
                            .firstOrNull { it.startsWith("http") }
                    }
                }
                "Mp4" -> {
                    val html = request(embedUrl, extraHeaders = mapOf("Referer" to REFERER))
                    Regex("""(?:player\.src|src)\s*[:=(]\s*["'](https?://[^"']+)""")
                        .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
                }
                "Sl-mp4" -> {
                    val id = embedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    val body = JSONObject().put("id", id).toString()
                    val json = JSONObject(request(
                        "https://slwatch.co/api/video/stream/get",
                        "POST", body,
                        mapOf("Referer" to "https://slwatch.co/", "Origin" to "https://slwatch.co/")
                    ))
                    val result = json.optJSONObject("result") ?: return null
                    val keys = result.keys()
                    var found: String? = null
                    while (keys.hasNext() && found == null) {
                        val item = result.optJSONObject(keys.next()) ?: continue
                        val file = item.optString("file").replace("\\/", "/").replace("\\\\", "")
                        if (file.startsWith("http")) found = file
                    }
                    found
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSourceUrl(value: String): String {
        if (!value.startsWith("--")) return value
        val body = value.drop(2)
        val out = StringBuilder()
        var i = 0
        while (i + 1 < body.length) {
            out.append(hexMap[body.substring(i, i + 2)].orEmpty())
            i += 2
        }
        return out.toString().replace("/clock", "/clock.json")
    }

    private fun decryptSources(value: String): JSONArray {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        require(bytes.size > 29) { "Invalid encrypted source response" }
        val iv = ByteArray(16)
        System.arraycopy(bytes, 1, iv, 0, 12)
        iv[15] = 2
        val key = MessageDigest.getInstance("SHA-256").digest(KEY_SEED.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherText = bytes.copyOfRange(13, bytes.size - 16)
        val plain = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        return obj.optJSONObject("episode")?.optJSONArray("sourceUrls")
            ?: obj.optJSONArray("sourceUrls") ?: JSONArray()
    }
}
