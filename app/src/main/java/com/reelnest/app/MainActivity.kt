
package com.reelnest.app

import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TMDB = "https://api.themoviedb.org/3"
private const val IMAGE = "https://image.tmdb.org/t/p/w500"
private const val CINEMETA = "https://v3-cinemeta.strem.io"
private const val REGION = "KE"

private val RED = Color(0xFFE50935)
private val DARK = Color(0xFF101014)
private val CARD = Color(0xFF24242D)

data class Episode(
    val id: String,
    val title: String,
    val season: Int,
    val number: Int
)

data class CatalogItem(
    val id: String,
    val type: String,
    val name: String,
    val year: String = "",
    val poster: String = "",
    val description: String = "",
    val rating: String = "",
    val genres: List<String> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val tmdbId: String = "",
    val imdbId: String = ""
)

data class AddonInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val url: String
)

data class StreamSource(
    val name: String,
    val title: String,
    val url: String
)

data class PluginInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val downloadUrl: String,
    val repository: String
)

data class RepositoryInfo(val name: String, val url: String)

private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

private suspend fun getJson(url: String): JSONObject =
    withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "ReelNest Android")
        try {
            if (connection.responseCode !in 200..299) {
                throw Exception("Server returned HTTP ${connection.responseCode}")
            }
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

private fun tmdbUrl(path: String, extra: String = ""): String {
    val key = BuildConfig.TMDB_API_KEY
    return "$TMDB$path?api_key=$key&language=en-US$extra"
}

private fun tmdbItem(obj: JSONObject, type: String): CatalogItem {
    val id = obj.optInt("id").toString()
    val title = obj.optString(
        if (type == "movie") "title" else "name",
        "Unknown title"
    )
    val date = obj.optString(
        if (type == "movie") "release_date" else "first_air_date"
    )
    val genres = mutableListOf<String>()
    val genreArray = obj.optJSONArray("genres") ?: JSONArray()
    for (i in 0 until genreArray.length()) {
        val g = genreArray.optJSONObject(i)
        if (g != null) genres.add(g.optString("name"))
    }
    return CatalogItem(
        id = id,
        type = type,
        name = title,
        year = date.take(4),
        poster = obj.optString("poster_path").let {
            if (it.isBlank() || it == "null") "" else IMAGE + it
        },
        description = obj.optString("overview"),
        rating = obj.optDouble("vote_average", 0.0)
            .takeIf { it > 0 }?.let { String.format("%.1f", it) } ?: "",
        genres = genres,
        tmdbId = id,
        imdbId = obj.optString("imdb_id")
    )
}

private suspend fun tmdbList(path: String, type: String): List<CatalogItem> {
    return try {
        val json = getJson(tmdbUrl(path))
        val array = json.optJSONArray("results") ?: JSONArray()
        (0 until array.length()).mapNotNull {
            array.optJSONObject(it)?.let { obj ->
                tmdbItem(obj, type).takeIf { item ->
                    item.tmdbId.isNotBlank() && item.poster.isNotBlank()
                }
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun fetchTrending(): List<CatalogItem> {
    return try {
        val json = getJson(tmdbUrl("/trending/all/week"))
        val array = json.optJSONArray("results") ?: JSONArray()
        (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            val type = obj.optString("media_type")
            if (type != "movie" && type != "tv") return@mapNotNull null
            tmdbItem(obj, if (type == "tv") "series" else "movie")
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun fetchProviderRows(): Map<String, List<CatalogItem>> {
    val rows = linkedMapOf<String, List<CatalogItem>>()
    val wanted = listOf(
        "Netflix" to listOf("netflix"),
        "Max" to listOf("max", "hbo max", "hbo"),
        "The CW" to listOf("the cw", "cw"),
        "Disney+" to listOf("disney plus", "disney+"),
        "Prime Video" to listOf("amazon prime video", "prime video"),
        "Apple TV+" to listOf("apple tv plus", "apple tv+"),
        "Paramount+" to listOf("paramount plus", "paramount+"),
        "Hulu" to listOf("hulu"),
        "Peacock" to listOf("peacock")
    )

    try {
        val providerJson = getJson(
            tmdbUrl("/watch/providers/movie", "&watch_region=$REGION")
        )

        // TMDB returns results as an array.
        val providers = providerJson.optJSONArray("results") ?: JSONArray()

        for ((displayName, aliases) in wanted) {
            val match = (0 until providers.length()).mapNotNull {
                providers.optJSONObject(it)
            }.firstOrNull { provider ->
                val name = provider.optString("provider_name").lowercase()
                aliases.any { name.contains(it) || it.contains(name) }
            } ?: continue

            val providerId = match.optInt("provider_id")
            if (providerId <= 0) continue

            val result = getJson(
                tmdbUrl(
                    "/discover/movie",
                    "&watch_region=$REGION&with_watch_providers=$providerId" +
                        "&with_watch_monetization_types=flatrate&sort_by=popularity.desc"
                )
            )
            val array = result.optJSONArray("results") ?: JSONArray()
            rows[displayName] = (0 until array.length()).mapNotNull {
                array.optJSONObject(it)?.let { obj ->
                    tmdbItem(obj, "movie")
                }
            }
        }
    } catch (_: Exception) {
        // Provider rows remain empty if TMDB has no provider data for this region.
    }
    return rows
}

private suspend fun searchTmdb(query: String): List<CatalogItem> {
    if (query.isBlank()) return emptyList()
    return try {
        val json = getJson(tmdbUrl("/search/multi", "&query=${encode(query)}"))
        val array = json.optJSONArray("results") ?: JSONArray()
        (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            when (obj.optString("media_type")) {
                "movie" -> tmdbItem(obj, "movie")
                "tv" -> tmdbItem(obj, "series")
                else -> null
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun fetchDetails(item: CatalogItem): CatalogItem? {
    return try {
        if (item.tmdbId.isBlank()) return item
        val type = if (item.type == "series") "tv" else "movie"
        val json = getJson(tmdbUrl("/$type/${item.tmdbId}"))
        val details = tmdbItem(json, item.type)
        val imdb = if (type == "movie") json.optString("imdb_id") else {
            val external = getJson(tmdbUrl("/tv/${item.tmdbId}/external_ids"))
            external.optString("imdb_id")
        }
        val episodes = if (type == "tv") {
            val seasons = json.optJSONArray("seasons") ?: JSONArray()
            val list = mutableListOf<Episode>()
            for (i in 0 until seasons.length()) {
                val season = seasons.optJSONObject(i) ?: continue
                val seasonNo = season.optInt("season_number")
                if (seasonNo <= 0) continue
                try {
                    val seasonJson = getJson(
                        tmdbUrl("/tv/${item.tmdbId}/season/$seasonNo")
                    )
                    val eps = seasonJson.optJSONArray("episodes") ?: JSONArray()
                    for (j in 0 until eps.length()) {
                        val ep = eps.optJSONObject(j) ?: continue
                        list.add(
                            Episode(
                                id = "tmdb:${item.tmdbId}:${ep.optInt("season_number")}:${ep.optInt("episode_number")}",
                                title = ep.optString("name", "Episode ${j + 1}"),
                                season = ep.optInt("season_number"),
                                number = ep.optInt("episode_number")
                            )
                        )
                    }
                } catch (_: Exception) { }
            }
            list
        } else emptyList()

        details.copy(
            imdbId = imdb,
            episodes = episodes
        )
    } catch (_: Exception) {
        item
    }
}

/* ADD-ONS */

private fun loadAddons(context: Context): List<AddonInfo> {
    return try {
        val array = JSONArray(
            context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
                .getString("addons", "[]") ?: "[]"
        )
        (0 until array.length()).mapNotNull {
            val o = array.optJSONObject(it) ?: return@mapNotNull null
            AddonInfo(
                o.optString("id"),
                o.optString("name"),
                o.optString("version"),
                o.optString("description"),
                o.optString("url")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveAddons(context: Context, list: List<AddonInfo>) {
    val array = JSONArray()
    list.forEach {
        array.put(JSONObject().apply {
            put("id", it.id)
            put("name", it.name)
            put("version", it.version)
            put("description", it.description)
            put("url", it.url)
        })
    }
    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit().putString("addons", array.toString()).apply()
}

private suspend fun installAddon(url: String): AddonInfo {
    require(url.startsWith("https://") || url.startsWith("http://")) {
        "Enter a valid HTTP or HTTPS manifest URL."
    }
    val json = getJson(url.trim())
    require(json.optString("id").isNotBlank() && json.optString("name").isNotBlank()) {
        "This is not a valid add-on manifest."
    }
    require(json.has("resources") || json.has("catalogs")) {
        "The manifest has no resources or catalogues."
    }
    return AddonInfo(
        json.optString("id"),
        json.optString("name"),
        json.optString("version", "Unknown"),
        json.optString("description"),
        url.trim()
    )
}

private suspend fun resolveImdbId(item: CatalogItem): String {
    if (item.imdbId.startsWith("tt")) return item.imdbId
    if (item.id.startsWith("tt")) return item.id
    if (item.tmdbId.isBlank()) return item.id

    return try {
        val type = if (item.type == "series") "tv" else "movie"
        val json = getJson(tmdbUrl("/$type/${item.tmdbId}/external_ids"))
        json.optString("imdb_id").takeIf { it.startsWith("tt") } ?: ""
    } catch (_: Exception) {
        ""
    }
}

private fun addonBaseUrl(url: String) =
    url.trim().substringBefore("?").removeSuffix("/")
        .removeSuffix("manifest.json").removeSuffix("/")

private suspend fun fetchAddonStreams(
    addons: List<AddonInfo>,
    item: CatalogItem
): Pair<List<StreamSource>, List<String>> {
    val streams = mutableListOf<StreamSource>()
    val errors = mutableListOf<String>()
    val imdb = resolveImdbId(item)

    if (imdb.isBlank()) {
        return Pair(
            emptyList(),
            listOf("Could not find an IMDb ID for this title.")
        )
    }

    val type = if (item.type == "series") "series" else "movie"

    for (addon in addons) {
        try {
            val url = "${addonBaseUrl(addon.url)}/stream/$type/$imdb.json"
            val json = getJson(url)
            val array = json.optJSONArray("streams") ?: JSONArray()
            for (i in 0 until array.length()) {
                val stream = array.optJSONObject(i) ?: continue
                val playable = stream.optString("url")
                if (playable.startsWith("http://") || playable.startsWith("https://")) {
                    streams.add(
                        StreamSource(
                            addon.name,
                            stream.optString(
                                "title",
                                stream.optString("name", "Available source")
                            ),
                            playable
                        )
                    )
                }
            }
        } catch (e: Exception) {
            errors.add("${addon.name}: ${e.message ?: "Could not load"}")
        }
    }
    return Pair(streams.distinctBy { it.url }, errors)
}

/* SAVED LIST */

private fun loadSaved(context: Context): List<CatalogItem> {
    return try {
        val array = JSONArray(
            context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
                .getString("saved", "[]") ?: "[]"
        )
        (0 until array.length()).mapNotNull {
            val o = array.optJSONObject(it) ?: return@mapNotNull null
            CatalogItem(
                id = o.optString("id"),
                type = o.optString("type", "movie"),
                name = o.optString("name"),
                year = o.optString("year"),
                poster = o.optString("poster"),
                description = o.optString("description"),
                rating = o.optString("rating"),
                tmdbId = o.optString("tmdbId"),
                imdbId = o.optString("imdbId")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveSaved(context: Context, list: List<CatalogItem>) {
    val array = JSONArray()
    list.forEach { item ->
        array.put(JSONObject().apply {
            put("id", item.id)
            put("type", item.type)
            put("name", item.name)
            put("year", item.year)
            put("poster", item.poster)
            put("description", item.description)
            put("rating", item.rating)
            put("tmdbId", item.tmdbId)
            put("imdbId", item.imdbId)
        })
    }
    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit().putString("saved", array.toString()).apply()
}

/* REPOSITORIES AND PLUGINS */

private fun loadRepositories(context: Context): List<RepositoryInfo> = try {
    val a = JSONArray(
        context.getSharedPreferences("reelnest", 0)
            .getString("repositories", "[]") ?: "[]"
    )
    (0 until a.length()).mapNotNull {
        val o = a.optJSONObject(it) ?: return@mapNotNull null
        RepositoryInfo(o.optString("name"), o.optString("url"))
    }
} catch (_: Exception) {
    emptyList()
}

private fun saveRepositories(context: Context, list: List<RepositoryInfo>) {
    val a = JSONArray()
    list.forEach {
        a.put(JSONObject().put("name", it.name).put("url", it.url))
    }
    context.getSharedPreferences("reelnest", 0).edit()
        .putString("repositories", a.toString()).apply()
}

private fun loadPlugins(context: Context): List<PluginInfo> = try {
    val a = JSONArray(
        context.getSharedPreferences("reelnest", 0)
            .getString("plugins", "[]") ?: "[]"
    )
    (0 until a.length()).mapNotNull {
        val o = a.optJSONObject(it) ?: return@mapNotNull null
        PluginInfo(
            o.optString("id"),
            o.optString("name"),
            o.optString("version"),
            o.optString("description"),
            o.optString("downloadUrl"),
            o.optString("repository")
        )
    }
} catch (_: Exception) {
    emptyList()
}

private fun savePlugins(context: Context, list: List<PluginInfo>) {
    val a = JSONArray()
    list.forEach {
        a.put(JSONObject().apply {
            put("id", it.id)
            put("name", it.name)
            put("version", it.version)
            put("description", it.description)
            put("downloadUrl", it.downloadUrl)
            put("repository", it.repository)
        })
    }
    context.getSharedPreferences("reelnest", 0).edit()
        .putString("plugins", a.toString()).apply()
}

private suspend fun fetchRepository(url: String): Pair<String, List<PluginInfo>> {
    val json = getJson(url)
    val name = json.optString("name", "Plugin Repository")
    val array = json.optJSONArray("plugins")
        ?: throw Exception("Repository has no plugins list.")
    val list = (0 until array.length()).mapNotNull {
        val o = array.optJSONObject(it) ?: return@mapNotNull null
        val id = o.optString("id")
        val pluginName = o.optString("name")
        if (id.isBlank() || pluginName.isBlank()) null else PluginInfo(
            id,
            pluginName,
            o.optString("version", "1.0"),
            o.optString("description"),
            o.optString("downloadUrl"),
            url
        )
    }
    return Pair(name, list)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelNestApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf("Home") }
    var trending by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var providerRows by remember {
        mutableStateOf<Map<String, List<CatalogItem>>>(emptyMap())
    }
    var searchResults by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var query by remember { mutableStateOf("") }

    var saved by remember { mutableStateOf(loadSaved(context)) }
    var addons by remember { mutableStateOf(loadAddons(context)) }
    var repositories by remember { mutableStateOf(loadRepositories(context)) }
    var plugins by remember { mutableStateOf(loadPlugins(context)) }
    var foundPlugins by remember { mutableStateOf<List<PluginInfo>>(emptyList()) }

    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var streamItem by remember { mutableStateOf<CatalogItem?>(null) }
    var streams by remember { mutableStateOf<List<StreamSource>>(emptyList()) }
    var streamErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var playing by remember { mutableStateOf<StreamSource?>(null) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        loading = true
        trending = fetchTrending()
        movies = tmdbList("/movie/popular", "movie")
        series = tmdbList("/tv/popular", "series")
        providerRows = fetchProviderRows()
        loading = false
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = RED,
            background = DARK,
            surface = Color(0xFF1D1D25),
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(
            containerColor = DARK,
            bottomBar = {
                if (selected == null && streamItem == null && playing == null) {
                    NavigationBar(containerColor = Color(0xFF181820)) {
                        val tabs = listOf(
                            "Home", "Discover", "Search",
                            "My List", "Add-ons", "Plugins"
                        )
                        val icons = listOf(
                            Icons.Default.Home,
                            Icons.Default.Explore,
                            Icons.Default.Search,
                            Icons.Default.Favorite,
                            Icons.Default.Extension,
                            Icons.Default.Settings
                        )
                        tabs.forEachIndexed { index, name ->
                            NavigationBarItem(
                                selected = tab == name,
                                onClick = {
                                    tab = name
                                    message = ""
                                },
                                icon = {
                                    Icon(icons[index], contentDescription = name)
                                },
                                label = { Text(name, fontSize = 9.sp) }
                            )
                        }
                    }
                }
            }
        ) { padding ->
            when {
                playing != null -> PlayerScreen(
                    stream = playing!!,
                    title = streamItem?.name ?: "ReelNest",
                    onBack = { playing = null }
                )

                streamItem != null -> StreamSelectionScreen(
                    item = streamItem!!,
                    streams = streams,
                    errors = streamErrors,
                    loading = loading,
                    onBack = {
                        streamItem = null
                        streams = emptyList()
                        streamErrors = emptyList()
                    },
                    onPlay = { playing = it }
                )

                selected != null -> DetailScreen(
                    item = selected!!,
                    saved = saved.any {
                        it.id == selected!!.id && it.type == selected!!.type
                    },
                    onBack = { selected = null },
                    onSave = {
                        val item = selected!!
                        saved = if (
                            saved.any {
                                it.id == item.id && it.type == item.type
                            }
                        ) {
                            saved.filterNot {
                                it.id == item.id && it.type == item.type
                            }
                        } else saved + item
                        saveSaved(context, saved)
                    },
                    onPlay = { item ->
                        streamItem = item
                        selected = null
                        loading = true
                        scope.launch {
                            val result = fetchAddonStreams(addons, item)
                            streams = result.first
                            streamErrors = result.second
                            loading = false
                        }
                    },
                    onEpisode = { episode, parent ->
                        val episodeItem = parent.copy(
                            id = parent.imdbId,
                            name = "${parent.name} - ${episode.title}"
                        )
                        streamItem = episodeItem
                        selected = null
                        loading = true
                        scope.launch {
                            val result = fetchAddonStreams(addons, episodeItem)
                            streams = result.first
                            streamErrors = result.second
                            loading = false
                        }
                    },
                    modifier = Modifier.padding(padding)
                )

                else -> Column(
                    Modifier.fillMaxSize().padding(padding)
                ) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "R",
                            color = RED,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Black
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            "ReelNest",
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.weight(1f))
                        Icon(
                            Icons.Default.Cast,
                            contentDescription = "Cast",
                            tint = Color.LightGray
                        )
                    }

                    when (tab) {
                        "Home" -> {
                            val featured = trending.firstOrNull()
                                ?: movies.firstOrNull()
                                ?: series.firstOrNull()

                            LazyColumn(
                                contentPadding = PaddingValues(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                item {
                                    if (featured != null) {
                                        HeroBanner(featured) {
                                            openItem(featured, scope) {
                                                selected = it
                                            }
                                        }
                                    } else {
                                        WelcomeHero()
                                    }
                                }

                                item {
                                    NetworkStrip()
                                }

                                if (saved.isNotEmpty()) {
                                    item {
                                        PosterRow("Your Watchlist", saved) {
                                            openItem(it, scope) {
                                                selected = it
                                            }
                                        }
                                    }
                                }

                                item {
                                    PosterRow("Trending Now", trending) {
                                        openItem(it, scope) {
                                            selected = it
                                        }
                                    }
                                }

                                item {
                                    PosterRow("Popular Movies", movies) {
                                        openItem(it, scope) {
                                            selected = it
                                        }
                                    }
                                }

                                item {
                                    PosterRow("Popular Series", series) {
                                        openItem(it, scope) {
                                            selected = it
                                        }
                                    }
                                }

                                providerRows.forEach { (name, list) ->
                                    item {
                                        PosterRow("$name in Kenya", list) {
                                            openItem(it, scope) {
                                                selected = it
                                            }
                                        }
                                    }
                                }

                                item {
                                    Text(
                                        "Discover titles with ReelNest. Playback sources are provided by your installed add-ons.",
                                        color = Color.Gray,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        }

                        "Discover" -> {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                item {
                                    PosterRow("Trending", trending) {
                                        openItem(it, scope) { selected = it }
                                    }
                                }
                                item {
                                    PosterRow("Movies", movies) {
                                        openItem(it, scope) { selected = it }
                                    }
                                }
                                item {
                                    PosterRow("Series", series) {
                                        openItem(it, scope) { selected = it }
                                    }
                                }
                            }
                        }

                        "Search" -> Column(Modifier.padding(16.dp)) {
                            Text(
                                "Find your next watch",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = {
                                    Text("Search movies and series")
                                },
                                trailingIcon = {
                                    IconButton(onClick = {
                                        scope.launch {
                                            loading = true
                                            searchResults = searchTmdb(query)
                                            loading = false
                                        }
                                    }) {
                                        Icon(
                                            Icons.Default.Search,
                                            contentDescription = "Search"
                                        )
                                    }
                                }
                            )
                            if (loading) CircularProgressIndicator()
                            LazyColumn {
                                items(searchResults) {
                                    CatalogCard(it) {
                                        openItem(it, scope) {
                                            selected = it
                                        }
                                    }
                                }
                            }
                        }

                        "My List" -> {
                            if (saved.isEmpty()) {
                                EmptyMessage(
                                    "Your list is empty. Save titles to find them here."
                                )
                            } else {
                                LazyColumn(
                                    contentPadding = PaddingValues(12.dp)
                                ) {
                                    items(saved) { item ->
                                        CatalogCard(item) {
                                            openItem(item, scope) {
                                                selected = it
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        "Add-ons" -> AddonsScreen(
                            addons,
                            message,
                            loading,
                            onInstall = { url ->
                                scope.launch {
                                    loading = true
                                    try {
                                        val addon = installAddon(url)
                                        if (addons.none { it.id == addon.id }) {
                                            addons = addons + addon
                                            saveAddons(context, addons)
                                            message = "${addon.name} installed!"
                                        } else {
                                            message = "Already installed."
                                        }
                                    } catch (e: Exception) {
                                        message = e.message ?: "Installation failed."
                                    }
                                    loading = false
                                }
                            },
                            onRemove = {
                                addons = addons.filterNot { a -> a.id == it.id }
                                saveAddons(context, addons)
                                message = "${it.name} removed."
                            }
                        )

                        "Plugins" -> PluginsScreen(
                            repositories,
                            plugins,
                            foundPlugins,
                            message,
                            loading,
                            onAddRepository = { url ->
                                scope.launch {
                                    loading = true
                                    try {
                                        val result = fetchRepository(url)
                                        foundPlugins = result.second
                                        repositories =
                                            repositories.filterNot { it.url == url } +
                                                RepositoryInfo(result.first, url)
                                        saveRepositories(context, repositories)
                                        message = "${result.first} added."
                                    } catch (e: Exception) {
                                        message = e.message ?: "Repository failed."
                                    }
                                    loading = false
                                }
                            },
                            onInstallPlugin = {
                                if (plugins.none { p -> p.id == it.id }) {
                                    plugins = plugins + it
                                    savePlugins(context, plugins)
                                    message = "${it.name} installed."
                                }
                            },
                            onRemovePlugin = {
                                plugins = plugins.filterNot { p -> p.id == it.id }
                                savePlugins(context, plugins)
                            },
                            onRemoveRepository = {
                                repositories = repositories.filterNot {
                                    r -> r.url == it.url
                                }
                                saveRepositories(context, repositories)
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun openItem(
    item: CatalogItem,
    scope: kotlinx.coroutines.CoroutineScope,
    onSelected: (CatalogItem) -> Unit
) {
    onSelected(item)
    scope.launch {
        fetchDetails(item)?.let(onSelected)
    }
}

/* CINEMATIC HOME SCREEN */

@Composable
fun HeroBanner(
    item: CatalogItem,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .height(310.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF29202F))
            .clickable { onClick() }
    ) {
        AsyncImage(
            model = item.poster,
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0x5508080D),
                            Color(0xF508080D)
                        )
                    )
                )
        )

        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(18.dp)
        ) {
            Text(
                "REELNEST ORIGINALS",
                color = Color(0xFFFF4668),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(Modifier.height(5.dp))

            Text(
                item.name,
                color = Color.White,
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2
            )

            Spacer(Modifier.height(5.dp))

            Text(
                "${item.year}  •  ${if (item.type == "series") "SERIES" else "MOVIE"}",
                color = Color.LightGray,
                fontSize = 12.sp
            )

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = RED
                )
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null
                )
                Spacer(Modifier.width(5.dp))
                Text("Explore")
            }
        }
    }
}

@Composable
fun WelcomeHero() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .height(250.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF45152C),
                        Color(0xFF171727),
                        Color(0xFF301A45)
                    )
                )
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(Modifier.padding(22.dp)) {
            Text(
                "WELCOME TO",
                color = Color.LightGray,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                "REELNEST",
                color = Color.White,
                fontSize = 36.sp,
                fontWeight = FontWeight.Black
            )

            Text(
                "Your next favourite story starts here.",
                color = Color.LightGray,
                fontSize = 13.sp
            )
        }
    }
}

@Composable
fun NetworkStrip() {
    val networks = listOf(
        "HBO MAX",
        "THE CW",
        "NETFLIX",
        "DISNEY+",
        "PRIME VIDEO",
        "APPLE TV+",
        "PARAMOUNT+",
        "HULU"
    )

    Column {
        Text(
            "EXPLORE NETWORKS",
            modifier = Modifier.padding(
                start = 16.dp,
                top = 12.dp,
                bottom = 10.dp
            ),
            color = Color.LightGray,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            networks.forEach { network ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(CARD)
                        .clickable { }
                        .padding(
                            horizontal = 14.dp,
                            vertical = 13.dp
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        network,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }
    }
}

/* POSTER ROWS */

@Composable
fun PosterRow(
    title: String,
    items: List<CatalogItem>,
    onClick: (CatalogItem) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.weight(1f))
            Text("See all", color = RED, fontSize = 12.sp)
        }

        Spacer(Modifier.height(9.dp))

        if (items.isEmpty()) {
            Text(
                "No titles available right now.",
                color = Color.Gray,
                modifier = Modifier.padding(horizontal = 14.dp)
            )
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items.take(20).forEach { item ->
                    Column(
                        Modifier
                            .width(112.dp)
                            .clickable { onClick(item) }
                    ) {
                        AsyncImage(
                            model = item.poster,
                            contentDescription = item.name,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(158.dp)
                                .background(
                                    CARD,
                                    RoundedCornerShape(9.dp)
                                ),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(
                            item.name,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            minLines = 2
                        )
                        Text(
                            item.year,
                            fontSize = 10.sp,
                            color = Color.Gray
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CatalogCard(item: CatalogItem, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .background(CARD, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            item.poster,
            item.name,
            Modifier.width(78.dp).height(112.dp),
            contentScale = ContentScale.Crop
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, fontWeight = FontWeight.Bold)
            Text(item.year, color = Color.LightGray, fontSize = 12.sp)
            Text(
                if (item.type == "series") "Series" else "Movie",
                color = RED,
                fontSize = 12.sp
            )
            if (item.rating.isNotBlank()) {
                Text("★ ${item.rating}", color = Color(0xFFFFC857))
            }
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null)
    }
}

@Composable
fun DetailScreen(
    item: CatalogItem,
    saved: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onEpisode: (Episode, CatalogItem) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }
            Text("Details", fontWeight = FontWeight.Bold)
        }

        LazyColumn(contentPadding = PaddingValues(16.dp)) {
            item {
                AsyncImage(
                    item.poster,
                    item.name,
                    Modifier.fillMaxWidth().height(300.dp),
                    contentScale = ContentScale.Fit
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    item.name,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Text("${item.year} • ${item.type}", color = Color.LightGray)
                if (item.rating.isNotBlank()) {
                    Text("★ ${item.rating}", color = Color(0xFFFFC857))
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { onPlay(item) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text("Find streams")
                }
                OutlinedButton(
                    onClick = onSave,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (saved) "Remove from My List"
                        else "Add to My List"
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Overview",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    item.description.ifBlank { "No overview available." },
                    color = Color.LightGray
                )

                if (item.genres.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Genres", fontWeight = FontWeight.Bold)
                    Text(item.genres.joinToString(" • "))
                }

                if (item.type == "series") {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "Episodes (${item.episodes.size})",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            items(item.episodes) { ep ->
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = CARD)
                ) {
                    Row(
                        Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Season ${ep.season} • Episode ${ep.number}",
                                color = RED,
                                fontSize = 12.sp
                            )
                            Text(ep.title, fontWeight = FontWeight.Bold)
                        }
                        IconButton(onClick = { onEpisode(ep, item) }) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Play episode"
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddonsScreen(
    addons: List<AddonInfo>,
    message: String,
    loading: Boolean,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit
) {
    var url by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Add-ons Manager",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            "Install compatible Stremio add-ons using their manifest URL.",
            color = Color.LightGray
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            url,
            { url = it },
            Modifier.fillMaxWidth(),
            label = { Text("Manifest URL") },
            singleLine = true
        )

        Button(
            onClick = { onInstall(url) },
            modifier = Modifier.fillMaxWidth(),
            enabled = url.isNotBlank() && !loading
        ) {
            Text("Install add-on")
        }

        if (loading) CircularProgressIndicator()
        Text(message, color = RED)
        Text(
            "Installed Add-ons (${addons.size})",
            fontWeight = FontWeight.Bold
        )

        LazyColumn {
            items(addons) { addon ->
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    colors = CardDefaults.cardColors(containerColor = CARD)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(addon.name, fontWeight = FontWeight.Bold)
                        Text("Version ${addon.version}")
                        Text(addon.description, color = Color.LightGray)
                        TextButton(onClick = { onRemove(addon) }) {
                            Text("Uninstall")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StreamSelectionScreen(
    item: CatalogItem,
    streams: List<StreamSource>,
    errors: List<String>,
    loading: Boolean,
    onBack: () -> Unit,
    onPlay: (StreamSource) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }
            Text(
                "Choose a source",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(item.name, color = Color.LightGray)

        if (loading) {
            CircularProgressIndicator()
            Text("Checking installed add-ons...")
        } else if (streams.isEmpty()) {
            Text(
                "No directly playable sources were returned.",
                fontWeight = FontWeight.Bold
            )
            Text(
                "Some add-ons provide external links or formats this player cannot play.",
                color = Color.LightGray
            )
        } else {
            Text("${streams.size} playable source(s)", color = RED)
            LazyColumn {
                items(streams) { stream ->
                    Card(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        colors = CardDefaults.cardColors(containerColor = CARD)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stream.name, fontWeight = FontWeight.Bold)
                            Text(stream.title, color = Color.LightGray)
                            Button(
                                onClick = { onPlay(stream) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Play source")
                            }
                        }
                    }
                }
            }
        }

        errors.take(5).forEach {
            Text(it, color = Color.LightGray, fontSize = 11.sp)
        }
    }
}

@Composable
fun PlayerScreen(
    stream: StreamSource,
    title: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(stream.url))
            prepare()
            playWhenReady = true
        }
    }

    var showTracks by remember { mutableStateOf(false) }
    var trackType by remember {
        mutableIntStateOf(C.TRACK_TYPE_AUDIO)
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF181820)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }
            Text(title, color = Color.White, fontWeight = FontWeight.Bold)
        }

        AndroidView(
            factory = {
                PlayerView(it).apply {
                    this.player = player
                    useController = true
                    setShowSubtitleButton(true)
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )

        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Button(
                onClick = {
                    trackType = C.TRACK_TYPE_AUDIO
                    showTracks = true
                }
            ) {
                Text("Audio")
            }

            Button(
                onClick = {
                    trackType = C.TRACK_TYPE_TEXT
                    showTracks = true
                }
            ) {
                Text("Subtitles")
            }
        }

        if (showTracks) {
            AlertDialog(
                onDismissRequest = { showTracks = false },
                title = {
                    Text(
                        if (trackType == C.TRACK_TYPE_AUDIO)
                            "Audio tracks"
                        else "Subtitle tracks"
                    )
                },
                text = {
                    Column {
                        TextButton(onClick = {
                            player.trackSelectionParameters =
                                player.trackSelectionParameters
                                    .buildUpon()
                                    .setTrackTypeDisabled(trackType, true)
                                    .build()
                            showTracks = false
                        }) {
                            Text("Turn off")
                        }

                        player.currentTracks.groups.forEach { group ->
                            if (group.type == trackType) {
                                for (i in 0 until group.length) {
                                    val format = group.getTrackFormat(i)
                                    val label =
                                        format.label ?: format.language
                                        ?: "Track ${i + 1}"

                                    TextButton(onClick = {
                                        player.trackSelectionParameters =
                                            player.trackSelectionParameters
                                                .buildUpon()
                                                .setTrackTypeDisabled(trackType, false)
                                                .clearOverridesOfType(trackType)
                                                .addOverride(
                                                    TrackSelectionOverride(
                                                        group.mediaTrackGroup,
                                                        i
                                                    )
                                                )
                                                .build()
                                        showTracks = false
                                    }) {
                                        Text(label)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showTracks = false }) {
                        Text("Close")
                    }
                }
            )
        }
    }
}

@Composable
fun PluginsScreen(
    repositories: List<RepositoryInfo>,
    plugins: List<PluginInfo>,
    foundPlugins: List<PluginInfo>,
    message: String,
    loading: Boolean,
    onAddRepository: (String) -> Unit,
    onInstallPlugin: (PluginInfo) -> Unit,
    onRemovePlugin: (PluginInfo) -> Unit,
    onRemoveRepository: (RepositoryInfo) -> Unit
) {
    var url by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Plugins & Repositories",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            "Manage plugin repositories separately from add-ons.",
            color = Color.LightGray
        )

        OutlinedTextField(
            url,
            { url = it },
            Modifier.fillMaxWidth(),
            label = { Text("Repository JSON URL") },
            singleLine = true
        )

        Button(
            onClick = { onAddRepository(url.trim()) },
            modifier = Modifier.fillMaxWidth(),
            enabled = url.isNotBlank() && !loading
        ) {
            Text("Add repository")
        }

        if (loading) CircularProgressIndicator()
        Text(message, color = RED)

        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(
                    "Repositories (${repositories.size})",
                    fontWeight = FontWeight.Bold
                )
            }

            items(repositories) { repo ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(repo.name, Modifier.weight(1f))
                    TextButton(onClick = {
                        onRemoveRepository(repo)
                    }) {
                        Text("Remove")
                    }
                }
            }

            item {
                Text(
                    "Installed Plugins (${plugins.size})",
                    fontWeight = FontWeight.Bold
                )
            }

            items(plugins) { plugin ->
                PluginCard(plugin, "Uninstall") {
                    onRemovePlugin(plugin)
                }
            }

            item {
                Text("Available Plugins", fontWeight = FontWeight.Bold)
            }

            items(foundPlugins) { plugin ->
                PluginCard(plugin, "Install") {
                    onInstallPlugin(plugin)
                }
            }
        }
    }
}

@Composable
fun PluginCard(
    plugin: PluginInfo,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        colors = CardDefaults.cardColors(containerColor = CARD)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(plugin.name, fontWeight = FontWeight.Bold)
            Text("Version ${plugin.version}")
            Text(plugin.description, color = Color.LightGray)
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun EmptyMessage(message: String) {
    Box(
        Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            message,
            color = Color.LightGray,
            fontSize = 16.sp
        )
    }
}
