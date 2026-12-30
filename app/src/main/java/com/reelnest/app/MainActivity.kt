package com.reelnest.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TMDB_BASE = "https://api.themoviedb.org/3"
private const val IMAGE_BASE = "https://image.tmdb.org/t/p/w500"
private const val BACKDROP_BASE = "https://image.tmdb.org/t/p/w780"
private val RN_RED = Color(0xFFE50935)
private val RN_DARK = Color(0xFF101014)
private val RN_CARD = Color(0xFF24242D)

data class CatalogItem(
    val id: String,
    val type: String,
    val name: String,
    val year: String = "",
    val poster: String = "",
    val backdrop: String = "",
    val overview: String = "",
    val rating: String = "",
    val genres: List<String> = emptyList(),
    val cast: List<Pair<String, String>> = emptyList(),
    val trailer: String = "",
    val imdbId: String = ""
)

data class AddonInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val url: String
)

data class StreamInfo(val addon: String, val title: String, val url: String)

data class SeasonInfo(val number: Int, val name: String, val episodeCount: Int)
data class EpisodeInfo(val number: Int, val name: String, val overview: String, val still: String, val rating: String)

private suspend fun loadSeasons(item: CatalogItem): List<SeasonInfo> {
    if (item.type != "series") return emptyList()
    val json = requestJson(tmdbAddress("/tv/${item.id}"))
    val seasons = json.optJSONArray("seasons") ?: JSONArray()
    return (0 until seasons.length()).mapNotNull { index ->
        val season = seasons.optJSONObject(index) ?: return@mapNotNull null
        val number = season.optInt("season_number", -1)
        if (number < 0) null else SeasonInfo(
            number,
            season.optString("name", "Season $number"),
            season.optInt("episode_count", 0)
        )
    }.filter { it.number > 0 }
}

private suspend fun loadEpisodes(item: CatalogItem, seasonNumber: Int): List<EpisodeInfo> {
    val json = requestJson(tmdbAddress("/tv/${item.id}/season/$seasonNumber"))
    val episodes = json.optJSONArray("episodes") ?: JSONArray()
    return (0 until episodes.length()).mapNotNull { index ->
        val episode = episodes.optJSONObject(index) ?: return@mapNotNull null
        val stillPath = episode.optString("still_path")
        val rating = episode.optDouble("vote_average", 0.0)
        EpisodeInfo(
            episode.optInt("episode_number"),
            episode.optString("name", "Episode ${index + 1}"),
            episode.optString("overview"),
            if (stillPath.isBlank() || stillPath == "null") "" else IMAGE_BASE + stillPath,
            if (rating > 0) String.format("%.1f", rating) else ""
        )
    }
}

private fun encodeText(value: String): String =
    URLEncoder.encode(value, "UTF-8")

private fun preferences(context: Context) =
    context.getSharedPreferences("reelnest_data", Context.MODE_PRIVATE)

private suspend fun requestJson(address: String): JSONObject =
    withContext(Dispatchers.IO) {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "ReelNest Android")
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                throw Exception("Server returned HTTP $status")
            }
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

private fun tmdbAddress(path: String, extra: String = ""): String {
    val key = BuildConfig.TMDB_API_KEY.trim()
    if (key.isBlank()) {
        throw Exception("TMDB API key is missing. Check the GitHub Actions secret TMDB_API_KEY.")
    }
    return "$TMDB_BASE$path?api_key=$key&language=en-US$extra"
}

private fun parseItem(json: JSONObject, type: String): CatalogItem {
    val id = json.optInt("id").toString()
    val title = json.optString(if (type == "movie") "title" else "name", "Untitled")
    val date = json.optString(if (type == "movie") "release_date" else "first_air_date")
    val posterPath = json.optString("poster_path")
    val backdropPath = json.optString("backdrop_path")
    val genreNames = mutableListOf<String>()
    val genreArray = json.optJSONArray("genres") ?: JSONArray()
    for (i in 0 until genreArray.length()) {
        val genre = genreArray.optJSONObject(i)?.optString("name").orEmpty()
        if (genre.isNotBlank()) genreNames.add(genre)
    }
    val score = json.optDouble("vote_average", 0.0)
    return CatalogItem(
        id = id,
        type = type,
        name = title,
        year = date.take(4),
        poster = if (posterPath.isBlank() || posterPath == "null") "" else IMAGE_BASE + posterPath,
        backdrop = if (backdropPath.isBlank() || backdropPath == "null") "" else BACKDROP_BASE + backdropPath,
        overview = json.optString("overview"),
        rating = if (score > 0) String.format("%.1f", score) else "",
        genres = genreNames,
        imdbId = json.optString("imdb_id")
    )
}

private suspend fun loadCatalog(path: String, type: String): List<CatalogItem> {
    val results = requestJson(tmdbAddress(path)).optJSONArray("results") ?: JSONArray()
    return (0 until results.length()).mapNotNull { index ->
        results.optJSONObject(index)?.let { parseItem(it, type) }
    }
}

private suspend fun loadTrending(): List<CatalogItem> {
    val results = requestJson(tmdbAddress("/trending/all/week")).optJSONArray("results") ?: JSONArray()
    return (0 until results.length()).mapNotNull { index ->
        val item = results.optJSONObject(index) ?: return@mapNotNull null
        when (item.optString("media_type")) {
            "movie" -> parseItem(item, "movie")
            "tv" -> parseItem(item, "series")
            else -> null
        }
    }
}

private suspend fun searchCatalog(query: String, year: String): List<CatalogItem> {
    if (query.isBlank()) return emptyList()
    val results = requestJson(
        tmdbAddress("/search/multi", "&query=${encodeText(query)}")
    ).optJSONArray("results") ?: JSONArray()
    return (0 until results.length()).mapNotNull { index ->
        val item = results.optJSONObject(index) ?: return@mapNotNull null
        when (item.optString("media_type")) {
            "movie" -> parseItem(item, "movie")
            "tv" -> parseItem(item, "series")
            else -> null
        }
    }.filter { year.isBlank() || it.year == year }
}

private suspend fun loadDetails(item: CatalogItem): CatalogItem {
    val category = if (item.type == "series") "tv" else "movie"
    val json = requestJson(
        tmdbAddress("/$category/${item.id}", "&append_to_response=credits,videos")
    )
    val parsed = parseItem(json, item.type)
    val castList = mutableListOf<Pair<String, String>>()
    val castArray = json.optJSONObject("credits")?.optJSONArray("cast") ?: JSONArray()
    for (i in 0 until minOf(castArray.length(), 12)) {
        val person = castArray.optJSONObject(i) ?: continue
        castList.add(person.optString("name") to person.optString("character"))
    }
    val videos = json.optJSONObject("videos")?.optJSONArray("results") ?: JSONArray()
    var trailerUrl = ""
    for (i in 0 until videos.length()) {
        val video = videos.optJSONObject(i) ?: continue
        if (video.optString("site") == "YouTube" && video.optString("type") == "Trailer") {
            trailerUrl = "https://www.youtube.com/watch?v=${video.optString("key")}"
            break
        }
    }
    val imdb = if (category == "movie") {
        json.optString("imdb_id")
    } else {
        try {
            requestJson(tmdbAddress("/tv/${item.id}/external_ids")).optString("imdb_id")
        } catch (_: Exception) { "" }
    }
    return parsed.copy(cast = castList, trailer = trailerUrl, imdbId = imdb)
}

private fun saveCatalogList(context: Context, key: String, list: List<CatalogItem>) {
    val array = JSONArray()
    list.forEach { item ->
        array.put(JSONObject().apply {
            put("id", item.id)
            put("type", item.type)
            put("name", item.name)
            put("year", item.year)
            put("poster", item.poster)
            put("backdrop", item.backdrop)
            put("overview", item.overview)
            put("rating", item.rating)
            put("imdbId", item.imdbId)
        })
    }
    preferences(context).edit().putString(key, array.toString()).apply()
}

private fun readCatalogList(context: Context, key: String): List<CatalogItem> {
    val array = JSONArray(preferences(context).getString(key, "[]") ?: "[]")
    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null
        CatalogItem(
            id = obj.optString("id"),
            type = obj.optString("type", "movie"),
            name = obj.optString("name"),
            year = obj.optString("year"),
            poster = obj.optString("poster"),
            backdrop = obj.optString("backdrop"),
            overview = obj.optString("overview"),
            rating = obj.optString("rating"),
            imdbId = obj.optString("imdbId")
        )
    }
}

private fun saveAddons(context: Context, addons: List<AddonInfo>) {
    val array = JSONArray()
    addons.forEach { addon ->
        array.put(JSONObject().apply {
            put("id", addon.id)
            put("name", addon.name)
            put("version", addon.version)
            put("description", addon.description)
            put("url", addon.url)
        })
    }
    preferences(context).edit().putString("installed_addons", array.toString()).apply()
}

private fun loadAddons(context: Context): List<AddonInfo> {
    val array = JSONArray(preferences(context).getString("installed_addons", "[]") ?: "[]")
    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null
        AddonInfo(
            id = obj.optString("id"),
            name = obj.optString("name"),
            version = obj.optString("version"),
            description = obj.optString("description"),
            url = obj.optString("url")
        )
    }
}

private suspend fun installAddon(input: String): AddonInfo {
    val base = input.trim().trimEnd('/')
    if (!base.startsWith("https://") && !base.startsWith("http://")) {
        throw Exception("Enter a valid add-on URL.")
    }
    val manifest = requestJson("$base/manifest.json")
    return AddonInfo(
        id = manifest.optString("id", base),
        name = manifest.optString("name", "Unnamed add-on"),
        version = manifest.optString("version", "Unknown"),
        description = manifest.optString("description", ""),
        url = base
    )
}

private suspend fun findStreams(addons: List<AddonInfo>, item: CatalogItem): List<StreamInfo> =
    withContext(Dispatchers.IO) {
        val externalId = item.imdbId.ifBlank { item.id }
        val kind = if (item.type == "series") "series" else "movie"
        val found = mutableListOf<StreamInfo>()
        for (addon in addons) {
            try {
                val streamId = if (kind == "movie") externalId else "$externalId:1:1"
                val response = requestJson(
                    "${addon.url}/stream/$kind/${encodeText(streamId)}.json"
                )
                val streams = response.optJSONArray("streams") ?: JSONArray()
                for (i in 0 until streams.length()) {
                    val stream = streams.optJSONObject(i) ?: continue
                    val link = stream.optString("url")
                    if (link.startsWith("https://") || link.startsWith("http://")) {
                        found.add(
                            StreamInfo(
                                addon.name,
                                stream.optString("title", stream.optString("name", "Stream")),
                                link
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                // Continue checking the other installed add-ons.
            }
        }
        found.distinctBy { it.url }
    }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelNestApp() }
    }
}

@Composable
fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("Home") }
    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var selectedStream by remember { mutableStateOf<StreamInfo?>(null) }
    var myList by remember { mutableStateOf(readCatalogList(context, "my_list")) }
    var history by remember { mutableStateOf(readCatalogList(context, "watch_history")) }
    var addons by remember { mutableStateOf(loadAddons(context)) }
    var plugins by remember { mutableStateOf(preferences(context).getString("plugins", "") ?: "") }
    var repositories by remember { mutableStateOf(preferences(context).getString("repositories", "") ?: "") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    fun toggleSaved(item: CatalogItem) {
        myList = if (myList.any { it.id == item.id && it.type == item.type }) {
            myList.filterNot { it.id == item.id && it.type == item.type }
        } else listOf(item) + myList
        saveCatalogList(context, "my_list", myList)
    }

    fun recordHistory(item: CatalogItem) {
        history = listOf(item) + history.filterNot { it.id == item.id && it.type == item.type }
        saveCatalogList(context, "watch_history", history)
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = RN_RED, background = RN_DARK, surface = RN_CARD)) {
        Surface(Modifier.fillMaxSize(), color = RN_DARK) {
            when {
                selectedStream != null -> PlayerPage(
                    stream = selectedStream!!,
                    onBack = { selectedStream = null }
                )
                selected != null -> DetailPage(
                    item = selected!!,
                    saved = myList.any { it.id == selected!!.id && it.type == selected!!.type },
                    busy = busy,
                    status = status,
                    onBack = { selected = null },
                    onSave = { toggleSaved(selected!!) },
                    onTrailer = { url ->
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    onPlay = {
                        val item = selected!!
                        recordHistory(item)
                        scope.launch {
                            busy = true
                            status = "Searching installed add-ons..."
                            try {
                                val streams = findStreams(addons, item)
                                if (streams.isNotEmpty()) selectedStream = streams.first()
                                else status = "No streams found. Check that your add-ons support this title."
                            } catch (error: Exception) {
                                status = error.message ?: "Could not find streams."
                            }
                            busy = false
                        }
                    }
                )
                else -> Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("R", color = RN_RED, fontSize = 34.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.width(8.dp))
                        Text("ReelNest", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { tab = "Settings" }) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color.LightGray)
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            "Home", "Discover" -> HomePage(onSelect = { selected = it })
                            "Search" -> SearchPage(onSelect = { selected = it })
                            "My List" -> LibraryPage(
                                saved = myList,
                                history = history,
                                onSelect = { selected = it },
                                onRemove = { toggleSaved(it) }
                            )
                            "Add-ons" -> AddonsPage(
                                addons = addons,
                                busy = busy,
                                status = status,
                                onInstall = { url ->
                                    scope.launch {
                                        busy = true
                                        status = "Checking add-on manifest..."
                                        try {
                                            val addon = installAddon(url)
                                            addons = addons.filterNot { it.id == addon.id } + addon
                                            saveAddons(context, addons)
                                            status = "${addon.name} installed."
                                        } catch (error: Exception) {
                                            status = error.message ?: "Add-on installation failed."
                                        }
                                        busy = false
                                    }
                                },
                                onRemove = { addon ->
                                    addons = addons.filterNot { it.id == addon.id }
                                    saveAddons(context, addons)
                                    status = "Add-on removed."
                                }
                            )
                            "Plugins" -> SimpleLinksPage(
                                title = "Plugins & repositories",
                                firstLabel = "Plugin URLs (one per line)",
                                firstValue = plugins,
                                secondLabel = "Repository URLs (one per line)",
                                secondValue = repositories,
                                onSave = { first, second ->
                                    plugins = first
                                    repositories = second
                                    preferences(context).edit()
                                        .putString("plugins", first)
                                        .putString("repositories", second)
                                        .apply()
                                }
                            )
                            "Settings" -> SettingsPage()
                        }
                    }
                    NavigationBar(containerColor = Color(0xFF17171D)) {
                        val tabs = listOf(
                            "Home" to Icons.Default.Home,
                            "Search" to Icons.Default.Search,
                            "My List" to Icons.Default.Bookmarks,
                            "Add-ons" to Icons.Default.Extension,
                            "Plugins" to Icons.Default.Tune
                        )
                        tabs.forEach { pair ->
                            NavigationBarItem(
                                selected = tab == pair.first,
                                onClick = { tab = pair.first },
                                icon = { Icon(pair.second, contentDescription = pair.first) },
                                label = { Text(pair.first, fontSize = 10.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = RN_RED,
                                    selectedTextColor = RN_RED,
                                    indicatorColor = Color(0xFF34212A),
                                    unselectedIconColor = Color.LightGray,
                                    unselectedTextColor = Color.LightGray
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomePage(onSelect: (CatalogItem) -> Unit) {
    var trending by remember { mutableStateOf(emptyList<CatalogItem>()) }
    var movies by remember { mutableStateOf(emptyList<CatalogItem>()) }
    var series by remember { mutableStateOf(emptyList<CatalogItem>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        loading = true
        try {
            coroutineScope {
                val trendJob = async { loadTrending() }
                val movieJob = async { loadCatalog("/movie/popular", "movie") }
                val seriesJob = async { loadCatalog("/tv/popular", "series") }
                trending = trendJob.await()
                movies = movieJob.await()
                series = seriesJob.await()
            }
        } catch (e: Exception) {
            error = e.message ?: "Could not load titles."
        }
        loading = false
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
        val featured = trending.firstOrNull()
        if (featured != null) {
            item {
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    AsyncImage(
                        model = featured.backdrop.ifBlank { featured.poster },
                        contentDescription = featured.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(listOf(Color.Transparent, RN_DARK.copy(alpha = .65f), RN_DARK))
                        )
                    )
                    Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
                        Text("FEATURED THIS WEEK", color = RN_RED, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text(featured.name, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp)
                        Text(featured.year, color = Color.LightGray, fontSize = 12.sp)
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { onSelect(featured) }, colors = ButtonDefaults.buttonColors(containerColor = RN_RED)) {
                            Icon(Icons.Default.Info, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Explore title")
                        }
                    }
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = RN_RED) }
        if (error.isNotBlank()) item { Text(error, color = Color(0xFFFF7777), modifier = Modifier.padding(16.dp)) }
        item { PosterRow("Trending now", trending, onSelect) }
        item { PosterRow("Popular movies", movies, onSelect) }
        item { PosterRow("Popular series", series, onSelect) }
        item { PosterRow("More to discover", (trending + movies + series).distinctBy { it.type + it.id }, onSelect) }
    }
}

@Composable
private fun PosterRow(title: String, items: List<CatalogItem>, onSelect: (CatalogItem) -> Unit) {
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 18.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp,
            modifier = Modifier.padding(start = 16.dp, bottom = 10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.type + it.id }) { item ->
                Column(Modifier.width(124.dp).clickable { onSelect(item) }) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(11.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Text(item.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    Text("${if (item.type == "series") "Series" else "Movie"} • ${item.year}",
                        color = Color.LightGray, fontSize = 10.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SearchPage(onSelect: (CatalogItem) -> Unit) {
    var query by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("All") }
    var minimumRating by remember { mutableStateOf("0") }
    var results by remember { mutableStateOf(emptyList<CatalogItem>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Discover", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search movies and series") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED, unfocusedBorderColor = Color.Gray
            )
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "Movies", "Series").forEach { choice ->
                FilterChip(
                    selected = type == choice,
                    onClick = { type = choice },
                    label = { Text(choice) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = RN_RED, selectedLabelColor = Color.White)
                )
            }
        }
        OutlinedTextField(
            value = year,
            onValueChange = { year = it.filter(Char::isDigit).take(4) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Release year (optional)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = RN_RED)
        )
        Text("Minimum rating", color = Color.LightGray, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("0", "5", "6", "7", "8").forEach { score ->
                FilterChip(
                    selected = minimumRating == score,
                    onClick = { minimumRating = score },
                    label = { Text(if (score == "0") "Any" else "$score+") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RN_RED,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }
        Button(
            onClick = {
                scope.launch {
                    loading = true
                    error = ""
                    try {
                        val found = searchCatalog(query, year)
                        val typed = when (type) {
                            "Movies" -> found.filter { it.type == "movie" }
                            "Series" -> found.filter { it.type == "series" }
                            else -> found
                        }
                        val floor = minimumRating.toDoubleOrNull() ?: 0.0
                        results = typed.filter { (it.rating.toDoubleOrNull() ?: 0.0) >= floor }
                    } catch (e: Exception) {
                        error = e.message ?: "Search failed."
                        results = emptyList()
                    }
                    loading = false
                }
            },
            enabled = query.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RN_RED)
        ) { Text(if (loading) "Searching..." else "Search") }
        if (error.isNotBlank()) Text(error, color = Color(0xFFFF7777), fontSize = 12.sp)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(results, key = { it.type + it.id }) { item ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(RN_CARD)
                        .clickable { onSelect(item) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(model = item.poster, contentDescription = item.name,
                        modifier = Modifier.width(70.dp).height(100.dp).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(item.name, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("${item.type} • ${item.year} • ★ ${item.rating}", color = Color.LightGray, fontSize = 11.sp)
                        Text(item.overview, color = Color.LightGray, fontSize = 11.sp, maxLines = 3)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryPage(
    saved: List<CatalogItem>,
    history: List<CatalogItem>,
    onSelect: (CatalogItem) -> Unit,
    onRemove: (CatalogItem) -> Unit
) {
    var showHistory by remember { mutableStateOf(false) }
    val displayed = if (showHistory) history else saved
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("My Library", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showHistory, onClick = { showHistory = false }, label = { Text("My List") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = RN_RED, selectedLabelColor = Color.White))
            FilterChip(selected = showHistory, onClick = { showHistory = true }, label = { Text("Watch history") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = RN_RED, selectedLabelColor = Color.White))
        }
        if (displayed.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (showHistory) "Your watch history will appear here." else "Your saved titles will appear here.", color = Color.LightGray)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(displayed, key = { it.type + it.id }) { item ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(RN_CARD)
                        .clickable { onSelect(item) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = item.poster, contentDescription = item.name,
                            modifier = Modifier.width(68.dp).height(96.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(item.name, color = Color.White, fontWeight = FontWeight.Bold)
                            Text("${item.type} • ${item.year}", color = Color.LightGray, fontSize = 11.sp)
                        }
                        if (!showHistory) IconButton(onClick = { onRemove(item) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", tint = Color(0xFFFF7777))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailPage(
    item: CatalogItem,
    saved: Boolean,
    busy: Boolean,
    status: String,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onPlay: () -> Unit,
    onTrailer: (String) -> Unit
) {
    var details by remember(item.id, item.type) { mutableStateOf(item) }
    var loadingDetails by remember(item.id, item.type) { mutableStateOf(true) }
    var seasons by remember(item.id, item.type) { mutableStateOf(emptyList<SeasonInfo>()) }
    var selectedSeason by remember(item.id, item.type) { mutableIntStateOf(1) }
    var episodes by remember(item.id, item.type) { mutableStateOf(emptyList<EpisodeInfo>()) }
    var loadingEpisodes by remember(item.id, item.type) { mutableStateOf(false) }

    LaunchedEffect(item.id, item.type) {
        loadingDetails = true
        try {
            details = loadDetails(item)
            if (item.type == "series") {
                seasons = loadSeasons(item)
                selectedSeason = seasons.firstOrNull()?.number ?: 1
            }
        } catch (_: Exception) {
            details = item
        }
        loadingDetails = false
    }

    LaunchedEffect(item.id, selectedSeason, seasons) {
        if (item.type == "series" && seasons.isNotEmpty()) {
            loadingEpisodes = true
            try { episodes = loadEpisodes(item, selectedSeason) } catch (_: Exception) { episodes = emptyList() }
            loadingEpisodes = false
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(250.dp)) {
                AsyncImage(model = details.backdrop.ifBlank { details.poster }, contentDescription = details.name,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, RN_DARK))))
                IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(Color.Black.copy(alpha = .5f), RoundedCornerShape(50))) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Text(details.name, color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
                Text("${details.type} • ${details.year} • ★ ${details.rating}", color = Color.LightGray, fontSize = 12.sp)
                if (details.genres.isNotEmpty()) Text(details.genres.joinToString(" • "), color = RN_RED, fontSize = 12.sp)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPlay, enabled = !busy, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RN_RED)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Text(" Find streams")
                    }
                    OutlinedButton(onClick = onSave) {
                        Icon(if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, contentDescription = "Save")
                    }
                }
                if (details.trailer.isNotBlank()) {
                    OutlinedButton(onClick = { onTrailer(details.trailer) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.PlayCircleOutline, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Watch trailer")
                    }
                }
                if (busy || loadingDetails) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = RN_RED)
                if (status.isNotBlank()) Text(status, color = Color(0xFFFFC857), fontSize = 12.sp)
                Spacer(Modifier.height(14.dp))
                Text("Overview", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(details.overview.ifBlank { "No description available." }, color = Color.LightGray, fontSize = 13.sp)
            }
        }
        if (item.type == "series" && seasons.isNotEmpty()) {
            item {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Text("Seasons & Episodes", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        seasons.forEach { season ->
                            FilterChip(
                                selected = selectedSeason == season.number,
                                onClick = { selectedSeason = season.number },
                                label = { Text(season.name) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = RN_RED,
                                    selectedLabelColor = Color.White
                                )
                            )
                        }
                    }
                    if (loadingEpisodes) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = RN_RED)
                    } else if (episodes.isEmpty()) {
                        Text("No episode information available.", color = Color.LightGray, fontSize = 12.sp)
                    } else {
                        episodes.forEach { episode ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (episode.still.isNotBlank()) {
                                    AsyncImage(
                                        model = episode.still,
                                        contentDescription = episode.name,
                                        modifier = Modifier.width(112.dp).height(68.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Box(
                                        Modifier.width(112.dp).height(68.dp).clip(RoundedCornerShape(8.dp)).background(RN_CARD),
                                        contentAlignment = Alignment.Center
                                    ) { Icon(Icons.Default.Movie, contentDescription = null, tint = Color.LightGray) }
                                }
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text("E${episode.number} • ${episode.name}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    if (episode.rating.isNotBlank()) Text("★ ${episode.rating}", color = RN_RED, fontSize = 11.sp)
                                    Text(episode.overview.ifBlank { "No episode description." }, color = Color.LightGray, fontSize = 10.sp, maxLines = 2)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (details.cast.isNotEmpty()) {
            item {
                Text("Cast", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 18.dp, top = 20.dp, bottom = 10.dp))
                Column(Modifier.padding(horizontal = 18.dp)) {
                    details.cast.forEach { person ->
                        Text("${person.first}  —  ${person.second}", color = Color.LightGray, fontSize = 12.sp,
                            modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AddonsPage(
    addons: List<AddonInfo>,
    busy: Boolean,
    status: String,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit
) {
    var url by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Add-ons", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text("Install compatible Stremio-style add-ons using their manifest URL.", color = Color.LightGray, fontSize = 12.sp)
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Add-on manifest base URL") }, placeholder = { Text("https://example.com") }, singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = RN_RED))
        Button(onClick = { onInstall(url); url = "" }, enabled = url.startsWith("http") && !busy,
            modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = RN_RED)) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
            else Text("Install add-on")
        }
        if (status.isNotBlank()) Text(status, color = Color(0xFFFFC857), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
        Text("Installed add-ons (${addons.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp,
            modifier = Modifier.padding(vertical = 12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(addons, key = { it.id }) { addon ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(RN_CARD).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(addon.name, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Version ${addon.version}", color = Color.LightGray, fontSize = 11.sp)
                        Text(addon.description, color = Color.Gray, fontSize = 11.sp, maxLines = 2)
                        Text(addon.url, color = Color.Gray, fontSize = 10.sp, maxLines = 1)
                    }
                    IconButton(onClick = { onRemove(addon) }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Remove add-on", tint = Color(0xFFFF7777))
                    }
                }
            }
        }
    }
}

@Composable
private fun SimpleLinksPage(
    title: String,
    firstLabel: String,
    firstValue: String,
    secondLabel: String,
    secondValue: String,
    onSave: (String, String) -> Unit
) {
    var first by remember { mutableStateOf(firstValue) }
    var second by remember { mutableStateOf(secondValue) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("These entries are stored on this device. They are not yet loaded as executable plugins.", color = Color.LightGray, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(value = first, onValueChange = { first = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text(firstLabel) }, minLines = 3,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = RN_RED))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = second, onValueChange = { second = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text(secondLabel) }, minLines = 3,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = RN_RED))
        Button(onClick = { onSave(first, second) }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RN_RED)) { Text("Save changes") }
    }
}

@Composable
private fun SettingsPage() {
    val context = LocalContext.current
    var clientId by remember { mutableStateOf(preferences(context).getString("trakt_client_id", "") ?: "") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        Text("Settings", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))
        Text("Trakt integration", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text("Save your Trakt Client ID here. Full OAuth token exchange and account syncing are not implemented yet.", color = Color.LightGray, fontSize = 12.sp)
        OutlinedTextField(value = clientId, onValueChange = { clientId = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Trakt Client ID") }, singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = RN_RED))
        Button(onClick = {
            preferences(context).edit().putString("trakt_client_id", clientId.trim()).apply()
        }, enabled = clientId.isNotBlank(), modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RN_RED)) { Text("Save Client ID") }
        Spacer(Modifier.height(24.dp))
        Text("About ReelNest", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text("ReelNest • Version 1.8.0", color = Color.LightGray, fontSize = 12.sp)
        Text("Discover movies and series, manage your library, install compatible add-ons and play available streams.", color = Color.LightGray, fontSize = 12.sp)
    }
}

@Composable
private fun PlayerPage(stream: StreamInfo, onBack: () -> Unit) {
    val context = LocalContext.current
    val player = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(stream.url))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().background(Color(0xFF17171D)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(stream.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("Source: ${stream.addon}", color = Color.LightGray, fontSize = 11.sp)
            }
        }
        AndroidView(
            factory = { viewContext -> PlayerView(viewContext).apply { this.player = player; useController = true } },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
        var playbackSpeed by remember { mutableFloatStateOf(1f) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Speed", color = Color.LightGray, fontSize = 12.sp)
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { speed ->
                FilterChip(
                    selected = playbackSpeed == speed,
                    onClick = {
                        playbackSpeed = speed
                        player.setPlaybackSpeed(speed)
                    },
                    label = { Text("${speed}x") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RN_RED,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }
        Text("Audio and subtitle choices depend on the stream source.", color = Color.LightGray, fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}
