package com.movieadda.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage

val Bg = Color(0xFF07040F)
val Card = Color(0xFF1A1030)
val Purple = Color(0xFF9B30FF)
val Pink = Color(0xFFE040FB)
val Gold = Color(0xFFFFC107)
val Sel = Color(0xFF2E1161)
val Edge = Color(0x33FFFFFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Purple, background = Bg, surface = Card)) { App() }
        }
    }
}

@Composable
fun SplashScreen() {
    Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(104.dp).clip(RoundedCornerShape(28.dp)).background(Sel)
                .border(1.dp, Purple, RoundedCornerShape(28.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayArrow, null, tint = Pink, modifier = Modifier.size(64.dp))
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Movie", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
                Text("Adda", color = Pink, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
            }
            Text("Movies • Series • Anime", color = Color.LightGray, fontSize = 13.sp)
            Spacer(Modifier.height(28.dp))
            CircularProgressIndicator(color = Pink, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
}

data class Tab(val key: String, val label: String, val icon: ImageVector)
val chips = listOf(Tab("all", "All", Icons.Default.Home), Tab("movie", "Movies", Icons.Default.Movie),
    Tab("series", "Series", Icons.Default.Tv), Tab("anime", "Anime", Icons.Default.Face),
    Tab("sports", "Sports", Icons.Default.EmojiEvents))
val navTabs = listOf(Tab("all", "Home", Icons.Default.Home), Tab("movie", "Movies", Icons.Default.Movie),
    Tab("series", "Series", Icons.Default.Tv), Tab("anime", "Anime", Icons.Default.Face),
    Tab("mylist", "My List", Icons.Default.Bookmark))

@Composable
fun App() {
    var movies by remember { mutableStateOf<List<Movie>?>(null) }
    var sel by remember { mutableStateOf<Movie?>(null) }
    var playing by remember { mutableStateOf(false) }
    var streamUrl by remember { mutableStateOf("") }
    var streamHeaders by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var cat by remember { mutableStateOf("all") }
    var showSplash by remember { mutableStateOf(true) }
    var page by remember { mutableIntStateOf(1) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { movies = Repo.load(1); delay(900); showSplash = false }
    val loadMore: () -> Unit = {
        if (!loadingMore && hasMore) scope.launch {
            loadingMore = true
            try {
                val next = Repo.load(page + 1)
                if (next.isEmpty()) hasMore = false
                else {
                    movies = (movies.orEmpty() + next).distinctBy { it.id }
                    page += 1
                    if (next.isEmpty()) hasMore = false
                }
            } catch (_: Exception) { hasMore = false }
            finally { loadingMore = false }
        }
    }
    val m = sel
    BackHandler(m != null) { if (playing) playing = false else sel = null }
    when {
        showSplash -> SplashScreen()
        m != null && playing -> {
            if (streamUrl.isBlank()) {
                Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().padding(20.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("স্ট্রিম লিংক এখনো যোগ করা হয়নি", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("আপনি Movie, Series ও Anime-এর আলাদা লিংক দিলে এখানে বসানো হবে।", color = Color.LightGray,
                        modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
                    Button(onClick = { playing = false }, colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
                        Text("ফিরে যান")
                    }
                }
            } else Player(streamUrl, streamHeaders)
        }
        m != null -> Detail(m, onPlay = { streamUrl = Repo.streamFor(m); streamHeaders = emptyMap(); playing = true }, onBack = { sel = null })
        else -> Column(Modifier.fillMaxSize().background(Bg)) {
            Box(Modifier.weight(1f)) { Home(movies, cat, { cat = it }, loadMore) { sel = it } }
            BottomBar(cat) { cat = it }
        }
    }
}

@Composable
fun Home(movies: List<Movie>?, cat: String, onCat: (String) -> Unit, onLoadMore: () -> Unit, onOpen: (Movie) -> Unit) {
    var searching by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Menu, null, tint = Color.White)
            Spacer(Modifier.width(14.dp))
            Icon(Icons.Default.PlayArrow, null, tint = Purple, modifier = Modifier.size(30.dp))
            Text("Movie", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Adda", color = Pink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Default.Search, null, tint = Color.White, modifier = Modifier.size(28.dp).clickable { searching = !searching; q = "" })
            Spacer(Modifier.width(16.dp))
            Box {
                Icon(Icons.Default.Notifications, null, tint = Color.White, modifier = Modifier.size(28.dp))
                Box(Modifier.size(9.dp).clip(CircleShape).background(Color.Red).align(Alignment.TopEnd))
            }
            Spacer(Modifier.width(14.dp))
            Box(Modifier.size(38.dp).clip(CircleShape).background(Card).border(2.dp, Purple, CircleShape), Alignment.Center) {
                Icon(Icons.Default.Person, null, tint = Color.White)
            }
        }
        if (searching) OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("মুভি খুঁজুন") },
            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(chips) { t ->
                val on = cat == t.key
                Column(Modifier.width(72.dp).height(78.dp).clip(RoundedCornerShape(18.dp))
                    .background(if (on) Sel else Card)
                    .border(if (on) 2.dp else 1.dp, if (on) Purple else Edge, RoundedCornerShape(18.dp))
                    .clickable { onCat(t.key) },
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(t.icon, null, tint = if (on) Color.White else Color.LightGray, modifier = Modifier.size(28.dp))
                    Text(t.label, color = Color.White, fontSize = 13.sp)
                }
            }
        }
        if (movies == null) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Pink) }
        else if (cat == "mylist") Box(Modifier.fillMaxSize(), Alignment.Center) { Text("আপনার লিস্ট এখনো ফাঁকা", color = Color.Gray) }
        else if (cat == "anime") AnimeCatalog(q, onOpen)
        else {
            val list = movies.filter { (cat == "all" || it.category == cat) && it.title.contains(q, true) }
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                list.groupBy { it.section }.forEach { (name, items) ->
                    item {
                        Row(Modifier.fillMaxWidth().padding(14.dp, 14.dp, 14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(5.dp).height(26.dp).clip(RoundedCornerShape(3.dp)).background(Purple))
                            Spacer(Modifier.width(10.dp))
                            Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text("See All →", color = Purple, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(items, key = { it.id }) { PosterCard(it, onOpen) }
                        }
                    }
                }
                item {
                    LaunchedEffect(movies?.size, cat, q) { onLoadMore() }
                    Box(Modifier.fillMaxWidth().padding(14.dp), Alignment.Center) {
                        Text("আরও কনটেন্ট লোড হচ্ছে…", color = Color.Gray, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}


@Composable
fun AnimeCatalog(query: String, onOpen: (Movie) -> Unit) {
    var anime by remember { mutableStateOf<List<Movie>>(emptyList()) }
    var page by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(query) {
        anime = emptyList()
        page = 0
        ended = false
        error = ""
        loading = true
        try {
            val first = Repo.loadAnimePage(1)
            anime = first
            page = 1
            ended = first.size < 20
        } catch (e: Exception) {
            error = e.message ?: "Anime লোড করা যায়নি"
        } finally {
            loading = false
        }
    }

    val filtered = remember(anime, query) { anime.filter { it.title.contains(query, true) } }
    LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(filtered.chunked(2), key = { row -> row.firstOrNull()?.id ?: "empty" }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { item ->
                    Box(Modifier.weight(1f)) { PosterCard(item, onOpen) }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item {
            if (loading || (!ended && anime.isNotEmpty())) {
                LaunchedEffect(anime.size, loading, query) {
                    if (!loading && !ended && page > 0) {
                        loading = true
                        try {
                            val next = Repo.loadAnimePage(page + 1)
                            if (next.isEmpty()) ended = true
                            else {
                                anime = anime + next.filterNot { n -> anime.any { it.id == n.id } }
                                page += 1
                                if (next.size < 20) ended = true
                            }
                        } catch (e: Exception) {
                            error = e.message ?: "আরও Anime লোড করা যায়নি"
                        } finally {
                            loading = false
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().padding(18.dp), Alignment.Center) {
                    CircularProgressIndicator(color = Pink, modifier = Modifier.size(26.dp), strokeWidth = 2.dp)
                }
            } else if (error.isNotBlank()) {
                Text(error, color = Color(0xFFFF8A80), modifier = Modifier.padding(16.dp))
            } else if (ended) {
                Text("সব Anime লোড হয়েছে", color = Color.Gray, modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
        }
    }
}

@Composable
fun AnimeWatch(m: Movie, onBack: () -> Unit) {
    var series by remember(m.id) { mutableStateOf<List<AnimeSeries>>(emptyList()) }
    var selectedSeries by remember(m.id) { mutableStateOf<AnimeSeries?>(null) }
    var episodes by remember(m.id) { mutableStateOf<List<AnimeEpisode>>(emptyList()) }
    var streamUrl by remember(m.id) { mutableStateOf("") }
    var headers by remember(m.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loadingSeries by remember(m.id) { mutableStateOf(true) }
    var loadingEpisodes by remember(m.id) { mutableStateOf(false) }
    var loadingStream by remember(m.id) { mutableStateOf(false) }
    var activeEpisode by remember(m.id) { mutableStateOf("") }
    var error by remember(m.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    suspend fun chooseSeries(item: AnimeSeries) {
        selectedSeries = item
        episodes = emptyList()
        streamUrl = ""
        activeEpisode = ""
        loadingEpisodes = true
        error = ""
        try {
            val list = AnimeStreaming.episodes(item)
            episodes = list
            val first = list.firstOrNull()
            if (first != null) {
                activeEpisode = first.id
                loadingStream = true
                val stream = AnimeStreaming.stream(first)
                streamUrl = stream.url
                headers = stream.headers
            } else error = "এই Series-এর কোনো Episode পাওয়া যায়নি।"
        } catch (e: Exception) {
            error = e.message ?: "Series বা Episode লোড করা যায়নি"
        } finally {
            loadingEpisodes = false
            loadingStream = false
        }
    }

    LaunchedEffect(m.id) {
        try {
            series = AnimeStreaming.series(m.title)
            val first = series.firstOrNull()
            if (first != null) chooseSeries(first)
            else error = "এই Anime-এর কোনো Series পাওয়া যায়নি।"
        } catch (e: Exception) {
            error = e.message ?: "Anime চালু করা যায়নি"
        } finally {
            loadingSeries = false
        }
    }

    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text("← ফিরে যান", color = Pink) }
            Text(m.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
        }
        Box(Modifier.fillMaxWidth().height(230.dp).background(Color.Black), Alignment.Center) {
            if (streamUrl.isNotBlank()) Player(streamUrl, headers, Modifier.fillMaxSize())
            else if (loadingSeries || loadingEpisodes || loadingStream) CircularProgressIndicator(color = Pink)
            else Text(error.ifBlank { "এই মুহূর্তে ভিডিও চালানো যাচ্ছে না" }, color = Color.LightGray)
        }
        Text("Series", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 14.dp, top = 14.dp, bottom = 8.dp))
        when {
            loadingSeries -> Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) { CircularProgressIndicator(color = Pink) }
            series.isEmpty() -> Text("কোনো Series পাওয়া যায়নি", color = Color.Gray, modifier = Modifier.padding(horizontal = 14.dp))
            else -> LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(series, key = { it.id }) { item ->
                    val selected = selectedSeries?.id == item.id
                    TextButton(onClick = { scope.launch { chooseSeries(item) } },
                        colors = ButtonDefaults.textButtonColors(containerColor = if (selected) Sel else Card),
                        shape = RoundedCornerShape(12.dp)) {
                        Text(item.title, color = if (selected) Pink else Color.White, maxLines = 1)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Episodes", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("${episodes.size}টি", color = Color.Gray, fontSize = 12.sp)
        }
        if (loadingEpisodes && episodes.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(20.dp), Alignment.Center) { CircularProgressIndicator(color = Pink) }
        } else if (episodes.isEmpty()) {
            Text(error.ifBlank { "Episode list পাওয়া যায়নি" }, color = Color.Gray, modifier = Modifier.padding(horizontal = 14.dp))
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                items(episodes, key = { it.id }) { ep ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(if (activeEpisode == ep.id) Sel else Card)
                        .clickable {
                            activeEpisode = ep.id
                            streamUrl = ""
                            scope.launch {
                                loadingStream = true
                                error = ""
                                try {
                                    val stream = AnimeStreaming.stream(ep)
                                    streamUrl = stream.url
                                    headers = stream.headers
                                } catch (e: Exception) {
                                    error = e.message ?: "এই Episode চালানো যাচ্ছে না"
                                } finally { loadingStream = false }
                            }
                        }.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayCircle, null, tint = Pink)
                        Spacer(Modifier.width(10.dp))
                        Text(ep.title, color = Color.White, modifier = Modifier.weight(1f))
                        if (activeEpisode == ep.id && loadingStream) CircularProgressIndicator(color = Pink, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else if (activeEpisode == ep.id && streamUrl.isNotBlank()) Icon(Icons.Default.Equalizer, null, tint = Pink)
                    }
                }
            }
        }
        if (error.isNotBlank() && !loadingSeries && !loadingEpisodes) {
            Text(error, color = Color(0xFFFF8A80), modifier = Modifier.padding(10.dp))
        }
    }
}

@Composable
fun PosterCard(m: Movie, onOpen: (Movie) -> Unit) {
    Box(Modifier.width(118.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(Card)
        .border(BorderStroke(1.dp, Edge), RoundedCornerShape(14.dp)).clickable { onOpen(m) }) {
        Text(m.title, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.align(Alignment.Center).padding(8.dp))
        AsyncImage(m.poster.ifBlank { null }, m.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (m.rating > 0) Row(Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Star, null, tint = Gold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(3.dp))
            Text(m.rating.toString(), color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun BottomBar(cat: String, onCat: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Color(0xFF110A20)).navigationBarsPadding().padding(8.dp)) {
        navTabs.forEach { t ->
            val on = cat == t.key
            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if (on) Sel else Color.Transparent)
                .clickable { onCat(t.key) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(t.icon, null, tint = if (on) Pink else Color.LightGray)
                Text(t.label, color = Color.White, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun Detail(m: Movie, onPlay: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().padding(16.dp)) {
        TextButton(onBack) { Text("← ফিরে যান", color = Pink) }
        Box(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(16.dp)).background(Card), Alignment.Center) {
            AsyncImage(m.poster.ifBlank { null }, m.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Text(m.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
        Text("${m.year}  •  ★ ${m.rating}", color = Color.Gray)
        Text(m.desc, color = Color.LightGray, modifier = Modifier.padding(vertical = 12.dp))
        Button(onPlay, Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
            Text("▶  প্লে করুন", fontSize = 18.sp)
        }
    }
}

@Composable
fun AnimeDetail(m: Movie, onPlayEpisode: (AnimeStream) -> Unit, onBack: () -> Unit) {
    var episodes by remember(m.id) { mutableStateOf<List<AnimeEpisode>>(emptyList()) }
    var loading by remember(m.id) { mutableStateOf(true) }
    var error by remember(m.id) { mutableStateOf("") }
    var activeEpisode by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(m.id) {
        try { episodes = AnimeStreaming.episodes(m.title) }
        catch (e: Exception) { error = e.message ?: "Episode list could not be loaded" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().padding(16.dp)) {
        TextButton(onBack) { Text("← ফিরে যান", color = Pink) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(m.poster.ifBlank { null }, m.title, Modifier.width(112.dp).height(160.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("${m.year}  •  ★ ${m.rating}", color = Color.Gray)
                Text("Anime • Sub", color = Pink, modifier = Modifier.padding(top = 6.dp))
            }
        }
        Text(m.desc, color = Color.LightGray, modifier = Modifier.padding(vertical = 12.dp))
        Text("Episodes", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        when {
            loading -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator(color = Pink) }
            episodes.isEmpty() -> Text(error.ifBlank { "এই অ্যানিমের এপিসোড পাওয়া যায়নি।" }, color = Color.Gray, modifier = Modifier.padding(12.dp))
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(episodes) { ep ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).clickable {
                        activeEpisode = ep.id
                        scope.launch {
                            try { onPlayEpisode(AnimeStreaming.stream(ep)) }
                            catch (e: Exception) { error = e.message ?: "Stream unavailable"; activeEpisode = "" }
                        }
                    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayCircle, null, tint = Pink)
                        Spacer(Modifier.width(12.dp))
                        Text(ep.title, color = Color.White, modifier = Modifier.weight(1f))
                        if (activeEpisode == ep.id) CircularProgressIndicator(color = Pink, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.PlayArrow, null, tint = Color.LightGray)
                    }
                }
            }
        }
        if (error.isNotBlank() && !loading) Text(error, color = Color(0xFFFF8A80), modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
fun Player(url: String, headers: Map<String, String> = emptyMap(), modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val player = remember(url, headers) {
        val httpFactory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)
        ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build().apply { setMediaItem(MediaItem.fromUri(url)); prepare(); playWhenReady = true }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView({ PlayerView(it).apply { this.player = player } }, modifier.background(Color.Black))
}
