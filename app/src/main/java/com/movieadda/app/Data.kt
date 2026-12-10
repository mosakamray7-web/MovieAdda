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
    // পরে আপনার দেওয়া আলাদা স্ট্রিম লিংক এখানে বসানো হবে।
    const val MOVIE_STREAM_URL = "https://vixsrc.to/movie/{id}"
    const val SERIES_STREAM_URL = ""
    const val ANIME_STREAM_URL = ""
}

object Repo {
    private const val TMDB_READ_TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiJjNDkxNjM2OTU5OWI4YWM1NjBmMzBkNmQwYmJkZDUwNyIsIm5iZiI6MTc5NTg0OTM0NC42MDE5OTk4LCJzdWIiOiI2YjBhN2M4MDJjOTE0MDFkMjA0ZWUyNWMiLCJzY29wZXMiOlsiYXBpX3JlYWQiXSwidmVyc2lvbiI6MX0.x1obu8X4nDC_WvIN07JaYHl7yLZCBteSGaTf67ZiET4"
    private fun http(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 18000
        c.setRequestProperty("accept", "application/json")
        c.setRequestProperty("Authorization", "Bearer $TMDB_READ_TOKEN")
        return try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("TMDB HTTP $code")
            body
        } finally { c.disconnect() }
    }

    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k)

    private suspend fun safeLoad(block: suspend () -> List<Movie>): List<Movie> =
        try { block() } catch (_: Exception) { emptyList() }

    private fun tmdb(path: String, page: Int, category: String, section: String): List<Movie> {
        val separator = if (path.contains("?")) "&" else "?"
        val json = JSONObject(http("https://api.themoviedb.org/3$path${separator}language=en-US&page=$page"))
        val r = json.optJSONArray("results") ?: JSONArray()
        return List(r.length()) { i ->
            val o = r.getJSONObject(i)
            val poster = str(o, "poster_path")
            val id = o.optInt("id")
            val type = if (path.startsWith("/tv") || path.startsWith("/discover/tv")) "tv" else "movie"
            val idType = if (category == "anime") "anime-$type" else type
            Movie("tmdb-$idType-$id",
                str(o, "title").ifBlank { str(o, "name") },
                if (poster.isBlank()) "" else "https://image.tmdb.org/t/p/w500$poster",
                (str(o, "release_date").ifBlank { str(o, "first_air_date") }).take(4),
                str(o, "overview"), "",
                Math.round(o.optDouble("vote_average", 0.0) * 10) / 10.0,
                category, section)
        }.filter { it.title.isNotBlank() && (it.id.substringAfterLast("-").toIntOrNull() ?: 0) > 0 }
    }

    fun streamFor(m: Movie): String {
        val template = when (m.category) {
            "anime" -> Config.ANIME_STREAM_URL
            "series" -> Config.SERIES_STREAM_URL
            else -> Config.MOVIE_STREAM_URL
        }
        if (template.isBlank()) return ""
        return template.replace("{id}", m.id.substringAfterLast("-"))
            .replace("{type}", if (m.category == "series") "tv" else "movie")
    }

    suspend fun loadMovieRecommendations(movie: Movie): List<Movie> = withContext(Dispatchers.IO) {
        val tmdbId = movie.id.substringAfterLast("-")
        tmdb("/movie/$tmdbId/recommendations", 1, "movie", "You can also watch")
    }

    suspend fun loadAnimePage(page: Int): List<Movie> = withContext(Dispatchers.IO) {
        coroutineScope {
            listOf(
                async { safeLoad { tmdb("/discover/tv?with_genres=16&with_original_language=ja&sort_by=popularity.desc", page, "anime", "Anime Series") } },
                async { safeLoad { tmdb("/discover/movie?with_genres=16&with_original_language=ja&sort_by=popularity.desc", page, "anime", "Anime Movies") } }
            ).awaitAll().flatten().distinctBy { it.id }
        }
    }

    suspend fun load(page: Int = 1): List<Movie> = withContext(Dispatchers.IO) {
        coroutineScope {
            listOf(
                async { safeLoad { tmdb("/trending/movie/week", page, "movie", "Trending Movies") } },
                async { safeLoad { tmdb("/movie/popular", page, "movie", "Popular Movies") } },
                async { safeLoad { tmdb("/movie/now_playing", page, "movie", "Now Playing") } },
                async { safeLoad { tmdb("/tv/popular", page, "series", "Popular Series") } },
                async { safeLoad { tmdb("/tv/top_rated", page, "series", "Top Rated Series") } },
                async { safeLoad { tmdb("/tv/on_the_air", page, "series", "On The Air") } }
            ).awaitAll().flatten().distinctBy { it.id }
        }
    }
}
