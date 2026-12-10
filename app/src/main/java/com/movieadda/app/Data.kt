package com.movieadda.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Movie(
    val id: String,               // ফরম্যাট: উৎস-টাইপ-আইডি, যেমন tmdb-movie-603
    val title: String, val poster: String, val year: String,
    val desc: String, val stream: String,
    val rating: Double = 0.0,
    val category: String = "movie",       // movie | series | anime | sports
    val section: String = "Latest Movies"
)

object Config {
    // আপনার নিজের সার্ভার (ঐচ্ছিক): /movies.json থেকে বাড়তি মুভি যোগ হবে
    const val BASE_URL = ""
    // স্ট্রিম লিংকের টেমপ্লেট। {type} = movie/tv/anime, {id} = মুভির আইডি
    // যেমন "https://your-server.com/stream/{type}/{id}.m3u8"। ফাঁকা থাকলে ডেমো ভিডিও চলবে।
    const val STREAM_URL = ""
}

object Repo {
    private const val DEMO = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
    private val samples = listOf(
        Movie("demo-movie-1", "Big Buck Bunny", "", "2008", "ডেমো ভিডিও। ইন্টারনেট বা API না পেলে এটা দেখাবে।", DEMO, 8.4, "movie", "Trending Now")
    )

    fun streamFor(m: Movie): String {
        if (m.stream.isNotBlank()) return m.stream
        if (Config.STREAM_URL.isBlank()) return DEMO
        val p = m.id.split("-")
        return Config.STREAM_URL.replace("{type}", p.getOrElse(1) { "movie" }).replace("{id}", p.drop(2).joinToString("-"))
    }

    private fun http(url: String, body: String? = null, auth: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("accept", "application/json")
        if (auth) c.setRequestProperty("Authorization", "Bearer ${BuildConfig.TMDB_TOKEN}")
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k)

    private fun tmdb(path: String, type: String, category: String, section: String): List<Movie> {
        val r = JSONObject(http("https://api.themoviedb.org/3$path?language=en-US&page=1", auth = true)).getJSONArray("results")
        return List(minOf(r.length(), 20)) { i ->
            val o = r.getJSONObject(i)
            val poster = str(o, "poster_path")
            Movie("tmdb-$type-${o.getInt("id")}",
                str(o, "title").ifBlank { str(o, "name") },
                if (poster.isBlank()) "" else "https://image.tmdb.org/t/p/w342$poster",
                (str(o, "release_date").ifBlank { str(o, "first_air_date") }).take(4),
                str(o, "overview"), "",
                Math.round(o.optDouble("vote_average", 0.0) * 10) / 10.0, category, section)
        }
    }

    private fun anilist(sort: String, section: String, page: Int = 1): List<Movie> {
        val q = "query{Page(page:$page,perPage:20){media(type:ANIME,sort:$sort){id title{romaji english} " +
                "coverImage{large} averageScore seasonYear description(asHtml:false)}}}"
        val res = JSONObject(http("https://graphql.anilist.co", JSONObject().put("query", q).toString()))
        val a = res.getJSONObject("data").getJSONObject("Page").getJSONArray("media")
        return List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val t = o.getJSONObject("title")
            Movie("anilist-anime-${o.getInt("id")}",
                str(t, "english").ifBlank { str(t, "romaji") },
                str(o.getJSONObject("coverImage"), "large"),
                if (o.isNull("seasonYear")) "" else o.optInt("seasonYear").toString(),
                str(o, "description").replace(Regex("<[^>]+>"), ""), "",
                o.optInt("averageScore", 0) / 10.0, "anime", section)
        }
    }

    private fun own(): List<Movie> {
        if (Config.BASE_URL.isBlank()) return emptyList()
        val a = JSONArray(URL(Config.BASE_URL.trimEnd('/') + "/movies.json").readText())
        return List(a.length()) {
            val o = a.getJSONObject(it)
            Movie(o.optString("id", "own-movie-$it"), o.getString("title"), o.optString("poster"),
                o.optString("year"), o.optString("desc"), o.getString("stream"),
                o.optDouble("rating", 0.0), o.optString("category", "movie"), o.optString("section", "Latest Movies"))
        }
    }

    private fun safe(f: () -> List<Movie>): List<Movie> = try { f() } catch (e: Exception) { emptyList() }

    suspend fun loadAnimePage(page: Int): List<Movie> = withContext(Dispatchers.IO) {\n        anilist("POPULARITY_DESC", "Anime", page)\n    }\n\n    suspend fun load(): List<Movie> = withContext(Dispatchers.IO) {
        val all = coroutineScope {
            listOf(
                async { safe { own() } },
                async { safe { tmdb("/trending/movie/week", "movie", "movie", "Trending Now") } },
                async { safe { tmdb("/movie/popular", "movie", "movie", "Popular Movies") } },
                async { safe { tmdb("/movie/now_playing", "movie", "movie", "Latest Movies") } },
                async { safe { tmdb("/tv/popular", "tv", "series", "Popular Series") } },
                async { safe { tmdb("/tv/top_rated", "tv", "series", "Top Rated Series") } },
            ).awaitAll().flatten()
        }
        all.ifEmpty { samples }
    }
}
