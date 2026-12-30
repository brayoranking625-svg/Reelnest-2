
package com.reelnest.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

private const val TMDB_BASE = "https://api.themoviedb.org/3"
private const val IMAGE_BASE = "https://image.tmdb.org/t/p/w500"
private const val BACKDROP_BASE = "https://image.tmdb.org/t/p/w780"

private val RN_RED = Color(0xFFE50935)
private val RN_DARK = Color(0xFF101014)
private val RN_CARD = Color(0xFF24242D)

private const val CACHE_DURATION = 5 * 60 * 1000L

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

data class StreamInfo(
    val addon: String,
    val title: String,
    val url: String
)

data class SeasonInfo(
    val number: Int,
    val name: String,
    val episodeCount: Int
)

data class EpisodeInfo(
    val number: Int,
    val name: String,
    val overview: String,
    val still: String,
    val rating: String
)

private data class CachedResponse(
    val content: String,
    val timestamp: Long
)

private object ReelNestCache {
    private val entries = ConcurrentHashMap<String, CachedResponse>()

    fun get(address: String): JSONObject? {
        val entry = entries[address] ?: return null

        if (System.currentTimeMillis() - entry.timestamp > CACHE_DURATION) {
            entries.remove(address)
            return null
        }

        return runCatching { JSONObject(entry.content) }.getOrNull()
    }

    fun put(address: String, json: JSONObject) {
        entries[address] = CachedResponse(
            json.toString(),
            System.currentTimeMillis()
        )
    }
}

private fun encodeText(value: String): String =
    URLEncoder.encode(value, "UTF-8")

private fun preferences(context: Context) =
    context.getSharedPreferences("reelnest_data", Context.MODE_PRIVATE)

private suspend fun requestJson(
    address: String,
    useCache: Boolean = true
): JSONObject = withContext(Dispatchers.IO) {

    if (useCache) {
        ReelNestCache.get(address)?.let { return@withContext it }
    }

    val connection = URL(address).openConnection() as HttpURLConnection

    try {
        connection.connectTimeout = 10000
        connection.readTimeout = 15000
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "ReelNest Android")
        connection.setRequestProperty("Accept", "application/json")

        val status = connection.responseCode

        if (status !in 200..299) {
            throw Exception("Server returned HTTP $status")
        }

        val content = connection.inputStream.bufferedReader().use {
            it.readText()
        }

        val result = JSONObject(content)

        if (useCache) {
            ReelNestCache.put(address, result)
        }

        result
    } finally {
        connection.disconnect()
    }
}

private fun tmdbAddress(
    path: String,
    extra: String = ""
): String {
    val key = BuildConfig.TMDB_API_KEY.trim()

    if (key.isBlank()) {
        throw Exception(
            "TMDB API key is missing. Check the GitHub Actions secret TMDB_API_KEY."
        )
    }

    return "$TMDB_BASE$path?api_key=$key&language=en-US$extra"
}

private fun parseItem(
    json: JSONObject,
    type: String
): CatalogItem {
    val id = json.optInt("id").toString()

    val title = json.optString(
        if (type == "movie") "title" else "name",
        "Untitled"
    )

    val date = json.optString(
        if (type == "movie") "release_date" else "first_air_date"
    )

    val posterPath = json.optString("poster_path")
    val backdropPath = json.optString("backdrop_path")

    val genreNames = mutableListOf<String>()
    val genreArray = json.optJSONArray("genres") ?: JSONArray()

    for (i in 0 until genreArray.length()) {
        val genre = genreArray.optJSONObject(i)
            ?.optString("name")
            .orEmpty()

        if (genre.isNotBlank()) {
            genreNames.add(genre)
        }
    }

    val score = json.optDouble("vote_average", 0.0)

    return CatalogItem(
        id = id,
        type = type,
        name = title,
        year = date.take(4),
        poster = if (
            posterPath.isBlank() || posterPath == "null"
        ) "" else IMAGE_BASE + posterPath,
        backdrop = if (
            backdropPath.isBlank() || backdropPath == "null"
        ) "" else BACKDROP_BASE + backdropPath,
        overview = json.optString("overview"),
        rating = if (score > 0) {
            String.format("%.1f", score)
        } else "",
        genres = genreNames,
        imdbId = json.optString("imdb_id")
    )
}

private suspend fun loadCatalog(
    path: String,
    type: String
): List<CatalogItem> {
    val results = requestJson(
        tmdbAddress(path)
    ).optJSONArray("results") ?: JSONArray()

    return (0 until results.length()).mapNotNull { index ->
        results.optJSONObject(index)?.let {
            parseItem(it, type)
        }
    }
}

private suspend fun loadTrending(): List<CatalogItem> {
    val results = requestJson(
        tmdbAddress("/trending/all/week")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until results.length()).mapNotNull { index ->
        val item = results.optJSONObject(index)
            ?: return@mapNotNull null

        when (item.optString("media_type")) {
            "movie" -> parseItem(item, "movie")
            "tv" -> parseItem(item, "series")
            else -> null
        }
    }
}

private suspend fun searchCatalog(
    query: String,
    year: String
): List<CatalogItem> {
    if (query.isBlank()) return emptyList()

    val results = requestJson(
        tmdbAddress(
            "/search/multi",
            "&query=${encodeText(query)}"
        )
    ).optJSONArray("results") ?: JSONArray()

    return (0 until results.length()).mapNotNull { index ->
        val item = results.optJSONObject(index)
            ?: return@mapNotNull null

        when (item.optString("media_type")) {
            "movie" -> parseItem(item, "movie")
            "tv" -> parseItem(item, "series")
            else -> null
        }
    }.filter {
        year.isBlank() || it.year == year
    }
}

private suspend fun loadDetails(
    item: CatalogItem
): CatalogItem {
    val category = if (item.type == "series") "tv" else "movie"

    val json = requestJson(
        tmdbAddress(
            "/$category/${item.id}",
            "&append_to_response=credits,videos"
        )
    )

    val parsed = parseItem(json, item.type)

    val castList = mutableListOf<Pair<String, String>>()

    val castArray = json.optJSONObject("credits")
        ?.optJSONArray("cast") ?: JSONArray()

    for (i in 0 until minOf(castArray.length(), 12)) {
        val person = castArray.optJSONObject(i) ?: continue

        castList.add(
            person.optString("name") to
                person.optString("character")
        )
    }

    val videos = json.optJSONObject("videos")
        ?.optJSONArray("results") ?: JSONArray()

    var trailerUrl = ""

    for (i in 0 until videos.length()) {
        val video = videos.optJSONObject(i) ?: continue

        if (
            video.optString("site") == "YouTube" &&
            video.optString("type") == "Trailer"
        ) {
            trailerUrl =
                "https://www.youtube.com/watch?v=${video.optString("key")}"
            break
        }
    }

    val imdb = if (category == "movie") {
        json.optString("imdb_id")
    } else {
        try {
            requestJson(
                tmdbAddress("/tv/${item.id}/external_ids")
            ).optString("imdb_id")
        } catch (_: Exception) {
            ""
        }
    }

    return parsed.copy(
        cast = castList,
        trailer = trailerUrl,
        imdbId = imdb
    )
}

private suspend fun loadSeasons(
    item: CatalogItem
): List<SeasonInfo> {
    if (item.type != "series") return emptyList()

    val json = requestJson(
        tmdbAddress("/tv/${item.id}")
    )

    val seasons = json.optJSONArray("seasons") ?: JSONArray()

    return (0 until seasons.length()).mapNotNull { index ->
        val season = seasons.optJSONObject(index)
            ?: return@mapNotNull null

        val number = season.optInt("season_number", -1)

        if (number < 0) {
            null
        } else {
            SeasonInfo(
                number,
                season.optString("name", "Season $number"),
                season.optInt("episode_count", 0)
            )
        }
    }.filter { it.number > 0 }
}

private suspend fun loadEpisodes(
    item: CatalogItem,
    seasonNumber: Int
): List<EpisodeInfo> {
    val json = requestJson(
        tmdbAddress("/tv/${item.id}/season/$seasonNumber")
    )

    val episodes = json.optJSONArray("episodes") ?: JSONArray()

    return (0 until episodes.length()).mapNotNull { index ->
        val episode = episodes.optJSONObject(index)
            ?: return@mapNotNull null

        val stillPath = episode.optString("still_path")
        val rating = episode.optDouble("vote_average", 0.0)

        EpisodeInfo(
            episode.optInt("episode_number"),
            episode.optString("name", "Episode ${index + 1}"),
            episode.optString("overview"),
            if (
                stillPath.isBlank() || stillPath == "null"
            ) "" else IMAGE_BASE + stillPath,
            if (rating > 0) String.format("%.1f", rating) else ""
        )
    }
}

private suspend fun loadRecommendations(
    item: CatalogItem
): List<CatalogItem> {
    val category = if (item.type == "series") "tv" else "movie"

    val results = requestJson(
        tmdbAddress("/$category/${item.id}/recommendations")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until results.length()).mapNotNull { index ->
        results.optJSONObject(index)?.let {
            parseItem(it, item.type)
        }
    }
}

private fun saveCatalogList(
    context: Context,
    key: String,
    list: List<CatalogItem>
) {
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

    preferences(context).edit()
        .putString(key, array.toString())
        .apply()
}

private fun readCatalogList(
    context: Context,
    key: String
): List<CatalogItem> {
    val array = JSONArray(
        preferences(context).getString(key, "[]") ?: "[]"
    )

    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index)
            ?: return@mapNotNull null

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

private fun saveAddons(
    context: Context,
    addons: List<AddonInfo>
) {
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

    preferences(context).edit()
        .putString("installed_addons", array.toString())
        .apply()
}

private fun loadAddons(
    context: Context
): List<AddonInfo> {
    val array = JSONArray(
        preferences(context).getString(
            "installed_addons",
            "[]"
        ) ?: "[]"
    )

    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index)
            ?: return@mapNotNull null

        AddonInfo(
            id = obj.optString("id"),
            name = obj.optString("name"),
            version = obj.optString("version"),
            description = obj.optString("description"),
            url = obj.optString("url")
        )
    }
}

private suspend fun installAddon(
    input: String
): AddonInfo {
    val base = input.trim().trimEnd('/')

    if (
        !base.startsWith("https://") &&
        !base.startsWith("http://")
    ) {
        throw Exception("Enter a valid add-on URL.")
    }

    val manifest = requestJson(
        "$base/manifest.json",
        useCache = false
    )

    return AddonInfo(
        id = manifest.optString("id", base),
        name = manifest.optString("name", "Unnamed add-on"),
        version = manifest.optString("version", "Unknown"),
        description = manifest.optString("description", ""),
        url = base
    )
}

private suspend fun findStreams(
    addons: List<AddonInfo>,
    item: CatalogItem,
    seasonNumber: Int = 1,
    episodeNumber: Int = 1
): List<StreamInfo> = withContext(Dispatchers.IO) {

    val externalId = item.imdbId.ifBlank { item.id }
    val kind = if (item.type == "series") "series" else "movie"

    val found = mutableListOf<StreamInfo>()

    for (addon in addons) {
        try {
            val streamId = if (kind == "movie") {
                externalId
            } else {
                "$externalId:$seasonNumber:$episodeNumber"
            }

            val response = requestJson(
                "${addon.url}/stream/$kind/${encodeText(streamId)}.json",
                useCache = false
            )

            val streams = response.optJSONArray("streams")
                ?: JSONArray()

            for (i in 0 until streams.length()) {
                val stream = streams.optJSONObject(i) ?: continue
                val link = stream.optString("url")

                if (
                    link.startsWith("https://") ||
                    link.startsWith("http://")
                ) {
                    found.add(
                        StreamInfo(
                            addon.name,
                            stream.optString(
                                "title",
                                stream.optString("name", "Stream")
                            ),
                            link
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Continue checking other installed add-ons.
        }
    }

    found.distinctBy { it.url }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16, 16, 20)
        window.navigationBarColor = android.graphics.Color.rgb(16, 16, 20)
        setContent {
            ReelNestApp()
        }
    }
}

@Composable
private fun CinematicIntro(onFinished: () -> Unit) {
    var visible by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.45f,
        animationSpec = spring(
            dampingRatio = 0.55f,
            stiffness = 90f
        ),
        label = "logoScale"
    )

    val glow by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(1400),
        label = "logoGlow"
    )

    LaunchedEffect(Unit) {
        visible = true

        val tone = runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, 65)
        }.getOrNull()

        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 350)

        delay(2200)

        tone?.release()
        onFinished()
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(190.dp)
                .scale(scale)
                .shadow(
                    elevation = (35 * glow).dp,
                    shape = RoundedCornerShape(35.dp),
                    ambientColor = RN_RED,
                    spotColor = RN_RED
                )
                .background(
                    Color(0xFF16060B),
                    RoundedCornerShape(35.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "R",
                color = RN_RED,
                fontSize = 130.sp,
                fontWeight = FontWeight.Black
            )
        }

        Column(
            Modifier.align(Alignment.BottomCenter)
                .padding(bottom = 75.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "REELNEST",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 5.sp
            )

            Spacer(Modifier.height(12.dp))

            Text(
                "YOUR WORLD OF ENTERTAINMENT",
                color = Color.LightGray,
                fontSize = 9.sp,
                letterSpacing = 2.sp
            )
        }
    }
}

@Composable
fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var introFinished by remember {
        mutableStateOf(false)
    }

    var tab by remember {
        mutableStateOf("Home")
    }

    var selected by remember {
        mutableStateOf<CatalogItem?>(null)
    }

    var selectedStream by remember {
        mutableStateOf<StreamInfo?>(null)
    }

    var myList by remember {
        mutableStateOf(readCatalogList(context, "my_list"))
    }

    var history by remember {
        mutableStateOf(readCatalogList(context, "watch_history"))
    }

    var addons by remember {
        mutableStateOf(loadAddons(context))
    }

    var plugins by remember {
        mutableStateOf(
            preferences(context).getString("plugins", "") ?: ""
        )
    }

    var repositories by remember {
        mutableStateOf(
            preferences(context).getString("repositories", "") ?: ""
        )
    }

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    var autoplayEnabled by remember {
        mutableStateOf(
            preferences(context).getBoolean("autoplay_enabled", true)
        )
    }

    fun toggleSaved(item: CatalogItem) {
        myList = if (
            myList.any {
                it.id == item.id && it.type == item.type
            }
        ) {
            myList.filterNot {
                it.id == item.id && it.type == item.type
            }
        } else {
            listOf(item) + myList
        }

        saveCatalogList(context, "my_list", myList)
    }

    fun recordHistory(item: CatalogItem) {
        history = listOf(item) + history.filterNot {
            it.id == item.id && it.type == item.type
        }

        saveCatalogList(context, "watch_history", history)
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = RN_RED,
            background = RN_DARK,
            surface = RN_CARD
        )
    ) {
        Surface(
            Modifier.fillMaxSize(),
            color = RN_DARK
        ) {
            if (!introFinished) {
                CinematicIntro {
                    introFinished = true
                }
            } else {
                when {
                    selectedStream != null -> PlayerPage(
                        stream = selectedStream!!,
                        onBack = {
                            selectedStream = null
                        }
                    )

                    selected != null -> DetailPage(
                        item = selected!!,
                        saved = myList.any {
                            it.id == selected!!.id &&
                                it.type == selected!!.type
                        },
                        busy = busy,
                        status = status,
                        onBack = {
                            selected = null
                            status = ""
                        },
                        onSave = {
                            toggleSaved(selected!!)
                        },
                        onTrailer = { url ->
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(url)
                                    )
                                )
                            }
                        },
                        onPlay = {
                            val item = selected!!

                            recordHistory(item)

                            scope.launch {
                                busy = true
                                status = "Searching installed add-ons..."

                                try {
                                    val streams = findStreams(
                                        addons,
                                        item
                                    )

                                    if (streams.isNotEmpty()) {
                                        selectedStream = streams.first()
                                    } else {
                                        status = "No streams found. Check your installed add-ons."
                                    }
                                } catch (error: Exception) {
                                    status = error.message
                                        ?: "Could not find streams."
                                }

                                busy = false
                            }
                        }
                    )

                    else -> Column(
                        Modifier.fillMaxSize()
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(
                                    horizontal = 18.dp,
                                    vertical = 14.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "R",
                                color = RN_RED,
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Black
                            )

                            Spacer(Modifier.width(8.dp))

                            Text(
                                "ReelNest",
                                color = Color.White,
                                fontSize = 23.sp,
                                fontWeight = FontWeight.Bold
                            )

                            Spacer(Modifier.weight(1f))

                            IconButton(
                                onClick = {
                                    tab = "Settings"
                                }
                            ) {
                                Icon(
                                    Icons.Default.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.LightGray
                                )
                            }
                        }

                        Box(Modifier.weight(1f)) {
                            when (tab) {
                                "Home", "Discover" -> HomePage(
                                    onSelect = {
                                        selected = it
                                    }
                                )

                                "Search" -> SearchPage(
                                    onSelect = {
                                        selected = it
                                    }
                                )

                                "My List" -> LibraryPage(
                                    saved = myList,
                                    history = history,
                                    onSelect = {
                                        selected = it
                                    },
                                    onRemove = {
                                        toggleSaved(it)
                                    }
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

                                                addons = addons.filterNot {
                                                    it.id == addon.id
                                                } + addon

                                                saveAddons(context, addons)

                                                status = "${addon.name} installed."
                                            } catch (error: Exception) {
                                                status = error.message
                                                    ?: "Add-on installation failed."
                                            }

                                            busy = false
                                        }
                                    },
                                    onRemove = { addon ->
                                        addons = addons.filterNot {
                                            it.id == addon.id
                                        }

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

                                "Settings" -> SettingsPage(
                                    autoplayEnabled = autoplayEnabled,
                                    onAutoplayChange = {
                                        autoplayEnabled = it

                                        preferences(context).edit()
                                            .putBoolean("autoplay_enabled", it)
                                            .apply()
                                    }
                                )
                            }
                        }

                        NavigationBar(
                            containerColor = Color(0xFF17171D)
                        ) {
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
                                    onClick = {
                                        tab = pair.first
                                    },
                                    icon = {
                                        Icon(
                                            pair.second,
                                            contentDescription = pair.first
                                        )
                                    },
                                    label = {
                                        Text(
                                            pair.first,
                                            fontSize = 10.sp
                                        )
                                    },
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
}

@Composable
private fun HomePage(
    onSelect: (CatalogItem) -> Unit
) {
    var trending by remember {
        mutableStateOf(emptyList<CatalogItem>())
    }

    var movies by remember {
        mutableStateOf(emptyList<CatalogItem>())
    }

    var series by remember {
        mutableStateOf(emptyList<CatalogItem>())
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        loading = true
        error = ""

        coroutineScope {
            launch {
                try {
                    trending = loadTrending()
                } catch (e: Exception) {
                    error = e.message ?: "Trending titles unavailable."
                }
            }

            launch {
                try {
                    movies = loadCatalog(
                        "/movie/popular",
                        "movie"
                    )
                } catch (_: Exception) {
                }
            }

            launch {
                try {
                    series = loadCatalog(
                        "/tv/popular",
                        "series"
                    )
                } catch (_: Exception) {
                }
            }
        }

        loading = false
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        val featured = trending.firstOrNull()

        if (featured != null) {
            item {
                Box(
                    Modifier.fillMaxWidth()
                        .height(360.dp)
                ) {
                    AsyncImage(
                        model = featured.backdrop.ifBlank {
                            featured.poster
                        },
                        contentDescription = featured.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )

                    Box(
                        Modifier.fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Transparent,
                                        RN_DARK.copy(alpha = .65f),
                                        RN_DARK
                                    )
                                )
                            )
                    )

                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .padding(20.dp)
                    ) {
                        Text(
                            "FEATURED THIS WEEK",
                            color = RN_RED,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )

                        Text(
                            featured.name,
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 28.sp
                        )

                        Text(
                            featured.year,
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        Spacer(Modifier.height(10.dp))

                        Button(
                            onClick = {
                                onSelect(featured)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RN_RED
                            )
                        ) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = null
                            )

                            Spacer(Modifier.width(6.dp))
                            Text("Explore title")
                        }
                    }
                }
            }
        }

        if (loading) {
            item {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    color = RN_RED
                )
            }
        }

        if (error.isNotBlank()) {
            item {
                Text(
                    error,
                    color = Color(0xFFFF7777),
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        item {
            PosterRow("Trending now", trending, onSelect)
        }

        item {
            PosterRow("Popular movies", movies, onSelect)
        }

        item {
            PosterRow("Popular series", series, onSelect)
        }

        item {
            PosterRow(
                "More to discover",
                (trending + movies + series)
                    .distinctBy { it.type + it.id },
                onSelect
            )
        }
    }
}

@Composable
private fun PosterRow(
    title: String,
    items: List<CatalogItem>,
    onSelect: (CatalogItem) -> Unit
) {
    if (items.isEmpty()) return

    Column(Modifier.padding(top = 18.dp)) {
        Text(
            title,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            modifier = Modifier.padding(
                start = 16.dp,
                bottom = 10.dp
            )
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                items,
                key = { it.type + it.id }
            ) { item ->
                Column(
                    Modifier.width(124.dp)
                        .clickable {
                            onSelect(item)
                        }
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(11.dp)),
                        contentScale = ContentScale.Crop
                    )

                    Text(
                        item.name,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2
                    )

                    Text(
                        "${if (item.type == "series") "Series" else "Movie"} • ${item.year}",
                        color = Color.LightGray,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchPage(
    onSelect: (CatalogItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("All") }
    var minimumRating by remember { mutableStateOf("0") }

    var results by remember {
        mutableStateOf(emptyList<CatalogItem>())
    }

    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().padding(16.dp)
    ) {
        Text(
            "Discover",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search movies and series") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED,
                unfocusedBorderColor = Color.Gray
            )
        )

        Spacer(Modifier.height(8.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("All", "Movies", "Series").forEach { choice ->
                FilterChip(
                    selected = type == choice,
                    onClick = { type = choice },
                    label = { Text(choice) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RN_RED,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        OutlinedTextField(
            value = year,
            onValueChange = {
                year = it.filter(Char::isDigit).take(4)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Release year (optional)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED
            )
        )

        Text(
            "Minimum rating",
            color = Color.LightGray,
            fontSize = 12.sp
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("0", "5", "6", "7", "8").forEach { score ->
                FilterChip(
                    selected = minimumRating == score,
                    onClick = { minimumRating = score },
                    label = {
                        Text(if (score == "0") "Any" else "$score+")
                    },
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
                            "Movies" -> found.filter {
                                it.type == "movie"
                            }

                            "Series" -> found.filter {
                                it.type == "series"
                            }

                            else -> found
                        }

                        val floor = minimumRating.toDoubleOrNull() ?: 0.0

                        results = typed.filter {
                            (it.rating.toDoubleOrNull() ?: 0.0) >= floor
                        }
                    } catch (e: Exception) {
                        error = e.message ?: "Search failed."
                        results = emptyList()
                    }

                    loading = false
                }
            },
            enabled = query.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            )
        ) {
            Text(if (loading) "Searching..." else "Search")
        }

        if (error.isNotBlank()) {
            Text(
                error,
                color = Color(0xFFFF7777),
                fontSize = 12.sp
            )
        }

        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                results,
                key = { it.type + it.id }
            ) { item ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(RN_CARD)
                        .clickable {
                            onSelect(item)
                        }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        modifier = Modifier.width(70.dp)
                            .height(100.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )

                    Column(
                        Modifier.weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(
                            item.name,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "${item.type} • ${item.year} • ★ ${item.rating}",
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )

                        Text(
                            item.overview,
                            color = Color.LightGray,
                            fontSize = 11.sp,
                            maxLines = 3
                        )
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
    onTrailer: (String) -> Unit,
    onPlay: () -> Unit
) {
    var seasons by remember {
        mutableStateOf(emptyList<SeasonInfo>())
    }

    var episodes by remember {
        mutableStateOf(emptyList<EpisodeInfo>())
    }

    var selectedSeason by remember {
        mutableIntStateOf(1)
    }

    var loadingDetails by remember {
        mutableStateOf(false)
    }

    val scope = rememberCoroutineScope()

    LaunchedEffect(item.id, item.type) {
        if (item.type == "series") {
            loadingDetails = true

            try {
                seasons = loadSeasons(item)
                val firstSeason = seasons.firstOrNull {
                    it.seasonNumber > 0
                }

                if (firstSeason != null) {
                    selectedSeason = firstSeason.seasonNumber
                    episodes = loadEpisodes(
                        item,
                        selectedSeason
                    )
                }
            } catch (_: Exception) {
                episodes = emptyList()
            }

            loadingDetails = false
        }
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Box(
            Modifier.fillMaxWidth()
                .height(270.dp)
        ) {
            AsyncImage(
                model = item.backdrop.ifBlank { item.poster },
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            Box(
                Modifier.fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = .15f),
                                RN_DARK.copy(alpha = .7f),
                                RN_DARK
                            )
                        )
                    )
            )

            IconButton(
                onClick = onBack,
                modifier = Modifier.align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(
                        Color.Black.copy(alpha = .5f),
                        CircleShape
                    )
            ) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }

            Column(
                Modifier.align(Alignment.BottomStart)
                    .padding(18.dp)
            ) {
                Text(
                    item.name,
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    "${item.year}  •  ${item.type.uppercase()}  •  ★ ${item.rating}",
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }
        }

        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onPlay,
                enabled = !busy,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RN_RED
                )
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null
                )

                Spacer(Modifier.width(5.dp))
                Text(if (busy) "Finding..." else "Find streams")
            }

            OutlinedButton(
                onClick = onSave,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    if (saved) Icons.Default.Bookmark
                    else Icons.Default.BookmarkBorder,
                    contentDescription = null
                )

                Spacer(Modifier.width(5.dp))
                Text(if (saved) "Saved" else "My List")
            }
        }

        if (status.isNotBlank()) {
            Text(
                status,
                color = if (status.contains("No streams", true))
                    Color(0xFFFF8585) else Color.LightGray,
                modifier = Modifier.padding(horizontal = 18.dp),
                fontSize = 12.sp
            )
        }

        Text(
            "Overview",
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                start = 18.dp,
                top = 15.dp,
                bottom = 8.dp
            )
        )

        Text(
            item.overview.ifBlank {
                "No description is available for this title."
            },
            color = Color.LightGray,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            modifier = Modifier.padding(horizontal = 18.dp)
        )

        if (item.type == "series") {
            Spacer(Modifier.height(22.dp))

            Text(
                "Episodes",
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 18.dp)
            )

            if (loadingDetails) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth()
                        .padding(18.dp),
                    color = RN_RED
                )
            }

            if (seasons.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(seasons) { season ->
                        FilterChip(
                            selected = selectedSeason == season.seasonNumber,
                            onClick = {
                                selectedSeason = season.seasonNumber

                                scope.launch {
                                    loadingDetails = true

                                    try {
                                        episodes = loadEpisodes(
                                            item,
                                            selectedSeason
                                        )
                                    } catch (_: Exception) {
                                        episodes = emptyList()
                                    }

                                    loadingDetails = false
                                }
                            },
                            label = {
                                Text(
                                    "Season ${season.seasonNumber}"
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RN_RED,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }

            if (episodes.isEmpty() && !loadingDetails) {
                Text(
                    "No episode information available.",
                    color = Color.LightGray,
                    modifier = Modifier.padding(18.dp)
                )
            }

            episodes.forEach { episode ->
                Row(
                    Modifier.fillMaxWidth()
                        .padding(
                            horizontal = 16.dp,
                            vertical = 6.dp
                        )
                        .clip(RoundedCornerShape(10.dp))
                        .background(RN_CARD)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Episode ${episode.episodeNumber}: ${episode.name}",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )

                        if (episode.overview.isNotBlank()) {
                            Text(
                                episode.overview,
                                color = Color.LightGray,
                                fontSize = 11.sp,
                                maxLines = 2
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun LibraryPage(
    saved: List<CatalogItem>,
    history: List<CatalogItem>,
    onSelect: (CatalogItem) -> Unit,
    onRemove: (CatalogItem) -> Unit
) {
    var selectedTab by remember {
        mutableStateOf("My List")
    }

    val items = if (selectedTab == "My List") saved else history

    Column(Modifier.fillMaxSize()) {
        Text(
            "Your Library",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(18.dp)
        )

        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("My List", "History").forEach { choice ->
                FilterChip(
                    selected = selectedTab == choice,
                    onClick = { selectedTab = choice },
                    label = { Text(choice) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RN_RED,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        if (items.isEmpty()) {
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (selectedTab == "My List")
                        "Your saved titles will appear here."
                    else
                        "Your watch history will appear here.",
                    color = Color.LightGray
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items,
                    key = { it.type + it.id }
                ) { item ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(RN_CARD)
                            .clickable {
                                onSelect(item)
                            }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = item.poster,
                            contentDescription = item.name,
                            modifier = Modifier.width(72.dp)
                                .height(105.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )

                        Column(
                            Modifier.weight(1f)
                                .padding(horizontal = 12.dp)
                        ) {
                            Text(
                                item.name,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "${item.type} • ${item.year}",
                                color = Color.LightGray,
                                fontSize = 11.sp
                            )
                        }

                        if (selectedTab == "My List") {
                            IconButton(
                                onClick = {
                                    onRemove(item)
                                }
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Remove",
                                    tint = Color.LightGray
                                )
                            }
                        }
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

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            "Add-ons",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Install compatible add-ons using their manifest URL.",
            color = Color.LightGray,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp, bottom = 16.dp)
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Add-on manifest URL") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED
            )
        )

        Button(
            onClick = {
                onInstall(url.trim())
                url = ""
            },
            enabled = url.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            )
        ) {
            Text(if (busy) "Installing..." else "Install add-on")
        }

        if (status.isNotBlank()) {
            Text(
                status,
                color = Color.LightGray,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 10.dp)
            )
        }

        Spacer(Modifier.height(18.dp))

        Text(
            "Installed add-ons (${addons.size})",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp
        )

        if (addons.isEmpty()) {
            Text(
                "No add-ons installed yet.",
                color = Color.LightGray,
                modifier = Modifier.padding(top = 12.dp)
            )
        }

        addons.forEach { addon ->
            Row(
                Modifier.fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(RN_CARD)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Extension,
                    contentDescription = null,
                    tint = RN_RED
                )

                Text(
                    addon.name,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                        .padding(horizontal = 10.dp)
                )

                IconButton(
                    onClick = {
                        onRemove(addon)
                    }
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "Remove add-on",
                        tint = Color.LightGray
                    )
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
    var first by remember(firstValue) {
        mutableStateOf(firstValue)
    }

    var second by remember(secondValue) {
        mutableStateOf(secondValue)
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Text(
            title,
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = first,
            onValueChange = { first = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(firstLabel) },
            minLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED
            )
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = second,
            onValueChange = { second = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(secondLabel) },
            minLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED
            )
        )

        Spacer(Modifier.height(18.dp))

        Button(
            onClick = {
                onSave(first, second)
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            )
        ) {
            Text("Save changes")
        }
    }
}

@Composable
private fun SettingsPage(
    autoplayEnabled: Boolean,
    onAutoplayChange: (Boolean) -> Unit
) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Text(
            "Settings",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(20.dp))

        Text(
            "Playback",
            color = RN_RED,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp
        )

        Row(
            Modifier.fillMaxWidth()
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Autoplay",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    "Automatically prepare the next playable title.",
                    color = Color.LightGray,
                    fontSize = 11.sp
                )
            }

            Switch(
                checked = autoplayEnabled,
                onCheckedChange = onAutoplayChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = RN_RED
                )
            )
        }

        HorizontalDivider(color = Color.DarkGray)

        Spacer(Modifier.height(20.dp))

        Text(
            "About ReelNest",
            color = RN_RED,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp
        )

        Spacer(Modifier.height(10.dp))

        Text(
            "ReelNest 1.8.1",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp
        )

        Text(
            "Performance & Cinematic Startup",
            color = Color.LightGray,
            fontSize = 12.sp
        )

        Spacer(Modifier.height(20.dp))

        Text(
            "TMDB provides movie and television metadata. ReelNest is an independent application and is not affiliated with Netflix or TMDB.",
            color = Color.Gray,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )

        Spacer(Modifier.height(18.dp))

        Text(
            "Trakt integration is paused for this release.",
            color = Color.LightGray,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun PlayerPage(
    stream: StreamInfo,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    var playerError by remember {
        mutableStateOf("")
    }

    val exoPlayer = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(
                MediaItem.fromUri(stream.url)
            )
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playerError = error.message
                    ?: "Playback error. Try another stream."
            }
        }

        exoPlayer.addListener(listener)

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(Color.Black)
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(Color(0xFF17171D))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }

            Column(Modifier.weight(1f)) {
                Text(
                    "ReelNest Player",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    stream.name,
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }

        Box(
            Modifier.fillMaxWidth()
                .weight(1f)
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        player = exoPlayer
                        useController = true
                        setShowBuffering(
                            PlayerView.SHOW_BUFFERING_ALWAYS
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
                    .aspectRatio(16f / 9f)
            )
        }

        if (playerError.isNotBlank()) {
            Text(
                playerError,
                color = Color(0xFFFF7777),
                modifier = Modifier.padding(14.dp),
                fontSize = 12.sp
            )
        }

        Text(
            "If playback fails, return and try another available stream.",
            color = Color.Gray,
            fontSize = 11.sp,
            modifier = Modifier.padding(14.dp)
        )
    }
}

