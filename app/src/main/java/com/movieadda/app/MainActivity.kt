package com.movieadda.app

import android.os.Bundle
import android.app.Activity
import android.content.pm.ActivityInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.async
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
    var animeInitial by remember { mutableStateOf<List<Movie>?>(null) }
    var initialError by remember { mutableStateOf("") }
    var sel by remember { mutableStateOf<Movie?>(null) }
    var playing by remember { mutableStateOf(false) }
    var streamUrl by remember { mutableStateOf("") }
    var streamHeaders by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var cat by remember { mutableStateOf("all") }
    var showSplash by remember { mutableStateOf(true) }
    var page by remember { mutableIntStateOf(1) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var mainError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    // Splash screen চলার সময় Movies, Series ও Anime-এর প্রথম পেজ একসাথে প্রস্তুত হয়।
    LaunchedEffect(Unit) {
        try {
            kotlinx.coroutines.coroutineScope {
                val movieTask = async { Repo.load(1) }
                val animeTask = async { Repo.loadAnimePage(1) }
                movies = movieTask.await()
                animeInitial = animeTask.await()
                if (movies.isNullOrEmpty() && animeInitial.isNullOrEmpty()) {
                    initialError = "TMDB থেকে কোনো কনটেন্ট পাওয়া যায়নি। API Token পরীক্ষা করুন।"
                }
            }
        } catch (e: Exception) {
            initialError = e.message ?: "কনটেন্ট লোড করা যায়নি"
            movies = emptyList()
            animeInitial = emptyList()
        } finally {
            delay(700)
            showSplash = false
        }
    }

    val loadMore: () -> Unit = {
        if (!loadingMore && hasMore) scope.launch {
            loadingMore = true
            mainError = ""
            try {
                val next = Repo.load(page + 1)
                if (next.isEmpty()) hasMore = false
                else {
                    movies = (movies.orEmpty() + next).distinctBy { it.id }
                    page += 1
                }
            } catch (e: Exception) {
                mainError = e.message ?: "আরও কনটেন্ট লোড করা যায়নি"
            } finally { loadingMore = false }
        }
    }
    val m = sel
    BackHandler(m != null) { if (playing) playing = false else sel = null }
    when {
        showSplash -> SplashScreen()
        m != null && playing && m.category == "movie" -> MoviePlayerScreen(m, streamUrl, onBack = { playing = false }, onOpen = { item -> sel = item; streamUrl = Repo.streamFor(item); playing = true })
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
            Box(Modifier.weight(1f)) {
                Home(movies, animeInitial, cat, { cat = it }, loadMore, loadingMore, hasMore, mainError, initialError) { item -> sel = item; if (item.category == "movie") { streamUrl = Repo.streamFor(item); streamHeaders = emptyMap(); playing = true } }
            }
            BottomBar(cat) { cat = it }
        }
    }
}

@Composable
fun Home(
    movies: List<Movie>?, animeInitial: List<Movie>?, cat: String, onCat: (String) -> Unit,
    onLoadMore: () -> Unit, loadingMore: Boolean, hasMore: Boolean,
    mainError: String, initialError: String, onOpen: (Movie) -> Unit
) {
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
        when {
            cat == "mylist" -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text("আপনার লিস্ট এখনো ফাঁকা", color = Color.Gray) }
            cat == "anime" -> {
                if (animeInitial == null) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Pink) }
                else AnimeCatalog(animeInitial, q, initialError, onOpen)
            }
            movies == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Pink) }
            initialError.isNotBlank() && movies.isNullOrEmpty() -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(initialError, color = Color(0xFFFF8A80))
                Text("অ্যাপ বন্ধ করে আবার খুলুন", color = Color.Gray, modifier = Modifier.padding(top = 8.dp))
            }
            else -> {
                val list = movies.orEmpty().filter { (cat == "all" || it.category == cat) && it.title.contains(q, true) }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(list, key = { it.id }) { item ->
                        PosterCard(item, onOpen, Modifier.fillMaxWidth())
                    }
                    item(span = { GridItemSpan(maxLineSpan) }, key = "pagination") {
                        LaunchedEffect(movies.size, cat, q, hasMore) {
                            if (hasMore && !loadingMore && mainError.isBlank()) onLoadMore()
                        }
                        when {
                            loadingMore -> Box(Modifier.fillMaxWidth().padding(14.dp), Alignment.Center) {
                                CircularProgressIndicator(color = Pink, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                            mainError.isNotBlank() -> TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                                Text("আবার চেষ্টা করুন", color = Pink)
                            }
                            !hasMore -> Text("আর কোনো কনটেন্ট নেই", color = Color.Gray,
                                modifier = Modifier.fillMaxWidth().padding(12.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AnimeCatalog(initialAnime: List<Movie>, query: String, initialError: String, onOpen: (Movie) -> Unit) {
    var anime by remember { mutableStateOf(initialAnime) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(initialError) }

    LaunchedEffect(initialAnime) {
        anime = initialAnime
        page = 1
        ended = initialAnime.isEmpty()
        error = initialError
    }
    val filtered = remember(anime, query) { anime.filter { it.title.contains(query, true) } }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        items(filtered, key = { it.id }) { item ->
            PosterCard(item, onOpen, Modifier.fillMaxWidth())
        }
        item(span = { GridItemSpan(maxLineSpan) }, key = "anime-pagination") {
            LaunchedEffect(anime.size, loading, ended, query, error) {
                if (!loading && !ended && error.isBlank() && page < 500) {
                    loading = true
                    try {
                        val next = Repo.loadAnimePage(page + 1)
                        if (next.isEmpty()) ended = true
                        else {
                            anime = (anime + next).distinctBy { it.id }
                            page += 1
                        }
                    } catch (e: Exception) {
                        error = e.message ?: "আরও Anime লোড করা যায়নি"
                    } finally { loading = false }
                }
            }
            when {
                loading -> Box(Modifier.fillMaxWidth().padding(18.dp), Alignment.Center) {
                    CircularProgressIndicator(color = Pink, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                error.isNotBlank() -> TextButton(onClick = { error = ""; ended = false }, modifier = Modifier.fillMaxWidth()) {
                    Text("Anime আবার লোড করুন", color = Pink)
                }
                ended -> Text("আর কোনো Anime নেই", color = Color.Gray,
                    modifier = Modifier.fillMaxWidth().padding(12.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
fun PosterCard(m: Movie, onOpen: (Movie) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp))
            .background(Color(0xFFF1F1F4))
            .clickable { onOpen(m) }
            .padding(7.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.70f)
                .clip(RoundedCornerShape(15.dp)).background(Card)
        ) {
            AsyncImage(
                model = m.poster.ifBlank { null },
                contentDescription = m.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            val kind = when (m.category) {
                "anime" -> "Anime"
                "series" -> "Series"
                else -> "Movie"
            }
            Text(
                kind,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .clip(RoundedCornerShape(50)).background(Color(0xE6101720))
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            )
            if (m.rating > 0) {
                Row(
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xE6101720))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Star, null, tint = Gold, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(String.format(java.util.Locale.US, "%.1f", m.rating),
                        color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
        Text(
            m.title,
            color = Color(0xFF17151D),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            modifier = Modifier.fillMaxWidth().padding(start = 5.dp, end = 5.dp, top = 9.dp, bottom = 3.dp)
        )
        Text(
            kindLabel(m.category),
            color = Color(0xFF77737D),
            fontSize = 11.sp,
            modifier = Modifier.padding(start = 5.dp, bottom = 5.dp)
        )
    }
}

fun kindLabel(category: String): String = when (category) {
    "anime" -> "Anime"
    "series" -> "Series"
    else -> "Movie"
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
fun MoviePlayerScreen(movie: Movie, url: String, onBack: () -> Unit, onOpen: (Movie) -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    var landscape by remember { mutableStateOf(false) }
    var recommendations by remember(movie.id) { mutableStateOf<List<Movie>>(emptyList()) }
    var loadingRecommendations by remember(movie.id) { mutableStateOf(true) }
    LaunchedEffect(movie.id) {
        loadingRecommendations = true
        recommendations = try { Repo.loadMovieRecommendations(movie) } catch (_: Exception) { emptyList() }
        loadingRecommendations = false
    }
    BackHandler(landscape) {
        landscape = false
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    DisposableEffect(Unit) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        if (!landscape) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(26.dp).clickable { onBack() })
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(movie.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("Now Playing", color = Color.LightGray, fontSize = 12.sp)
                }
                IconButton(onClick = {
                    landscape = true
                    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }) { Icon(Icons.Default.ScreenRotation, "Landscape", tint = Color.White) }
            }
        }
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.loadsImagesAutomatically = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(true)
                    settings.allowContentAccess = true
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    // Keep HTML5 video on the hardware-accelerated rendering path.
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    isFocusable = true
                    isFocusableInTouchMode = true
                    val hostActivity = ctx as? Activity
                    var activeCustomView: View? = null
                    var activeCustomViewCallback: WebChromeClient.CustomViewCallback? = null
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                            if (view == null || hostActivity == null) return
                            val decor = hostActivity.window.decorView as? FrameLayout ?: return
                            activeCustomView = view
                            activeCustomViewCallback = callback
                            view.setBackgroundColor(android.graphics.Color.BLACK)
                            decor.addView(view, FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            ))
                            view.bringToFront()
                        }

                        override fun onHideCustomView() {
                            val view = activeCustomView
                            (view?.parent as? ViewGroup)?.removeView(view)
                            activeCustomView = null
                            activeCustomViewCallback?.onCustomViewHidden()
                            activeCustomViewCallback = null
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
                    }
                    loadUrl(url)
                }
            },
            update = { view -> if (view.url != url) view.loadUrl(url) },
            modifier = if (landscape) Modifier.fillMaxSize().background(Color.Black)
                else Modifier.fillMaxWidth().height(235.dp).background(Color.Black)
        )
        if (!landscape) {
            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                        Text(movie.title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 7.dp)) {
                            Icon(Icons.Default.Star, null, tint = Gold, modifier = Modifier.size(17.dp))
                            Text(String.format(java.util.Locale.US, "%.1f", movie.rating), color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
                            Text("  •  ${movie.year}  •  Movie", color = Color.LightGray, fontSize = 12.sp)
                        }
                        if (movie.desc.isNotBlank()) Text(movie.desc, color = Color(0xFFBDB8C8), fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(4.dp).height(23.dp).clip(RoundedCornerShape(4.dp)).background(Purple))
                            Text("You can also watch", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
                if (loadingRecommendations) item { Box(Modifier.fillMaxWidth().padding(20.dp), Alignment.Center) { CircularProgressIndicator(color = Pink, modifier = Modifier.size(22.dp)) } }
                else if (recommendations.isEmpty()) item { Text("Similar movies are not available right now.", color = Color.Gray, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
                else item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(recommendations, key = { it.id }) { recommended ->
                            Column(Modifier.width(132.dp).clickable { onOpen(recommended) }) {
                                AsyncImage(model = recommended.poster.ifBlank { null }, contentDescription = recommended.title,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(0.70f).clip(RoundedCornerShape(14.dp)).background(Card), contentScale = ContentScale.Crop)
                                Text(recommended.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.padding(top = 7.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Star, null, tint = Gold, modifier = Modifier.size(12.dp))
                                    Text(String.format(java.util.Locale.US, "%.1f", recommended.rating), color = Color.LightGray, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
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
