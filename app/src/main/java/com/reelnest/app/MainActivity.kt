package com.reelnest.app

import android.os.Bundle
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

private const val CINEMETA = "https://v3-cinemeta.strem.io"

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
    val episodes: List<Episode> = emptyList()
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

data class RepositoryInfo(
    val name: String,
    val url: String
)

private suspend fun getJson(url: String): JSONObject =
    withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "ReelNest Android")

        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw Exception("Server returned HTTP $code")
            }

            val response = connection.inputStream.bufferedReader().use {
                it.readText()
            }

            JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

private fun parseCatalogItem(
    obj: JSONObject,
    type: String
): CatalogItem {
    val genresArray = obj.optJSONArray("genres") ?: JSONArray()

    val genres = (0 until genresArray.length()).map {
        genresArray.optString(it)
    }

    return CatalogItem(
        id = obj.optString("id"),
        type = obj.optString("type", type),
        name = obj.optString("name", "Unknown title"),
        year = obj.optString("year"),
        poster = obj.optString("poster"),
        description = obj.optString("description"),
        rating = obj.optString("imdbRating"),
        genres = genres
    )
}

private suspend fun fetchCatalog(type: String): List<CatalogItem> {
    return try {
        val json = getJson("$CINEMETA/catalog/$type/top.json")
        val metas = json.optJSONArray("metas") ?: JSONArray()

        (0 until metas.length()).mapNotNull { index ->
            val obj = metas.optJSONObject(index)
                ?: return@mapNotNull null

            parseCatalogItem(obj, type).takeIf { it.id.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun searchCatalog(
    type: String,
    query: String
): List<CatalogItem> {
    return try {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val json = getJson(
            "$CINEMETA/catalog/$type/top/search=$encoded.json"
        )
        val metas = json.optJSONArray("metas") ?: JSONArray()

        (0 until metas.length()).mapNotNull { index ->
            val obj = metas.optJSONObject(index)
                ?: return@mapNotNull null

            parseCatalogItem(obj, type).takeIf { it.id.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun fetchDetails(item: CatalogItem): CatalogItem? {
    return try {
        val json = getJson(
            "$CINEMETA/meta/${item.type}/${item.id}.json"
        )

        val meta = json.optJSONObject("meta") ?: return null
        val parsed = parseCatalogItem(meta, item.type)

        val videos = meta.optJSONArray("videos") ?: JSONArray()

        val episodes = (0 until videos.length()).mapNotNull { index ->
            val video = videos.optJSONObject(index)
                ?: return@mapNotNull null

            val id = video.optString("id")
            if (id.isBlank()) return@mapNotNull null

            Episode(
                id = id,
                title = video.optString("title", "Episode ${index + 1}"),
                season = video.optInt("season", 1),
                number = video.optInt("episode", index + 1)
            )
        }

        parsed.copy(episodes = episodes)
    } catch (_: Exception) {
        null
    }
}

/* ---------------- ADD-ON STORAGE ---------------- */

private fun loadAddons(context: Context): List<AddonInfo> {
    return try {
        val data = context.getSharedPreferences(
            "reelnest", Context.MODE_PRIVATE
        ).getString("addons", "[]") ?: "[]"

        val array = JSONArray(data)

        (0 until array.length()).mapNotNull { index ->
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
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveAddons(context: Context, list: List<AddonInfo>) {
    val array = JSONArray()

    list.forEach { addon ->
        array.put(JSONObject().apply {
            put("id", addon.id)
            put("name", addon.name)
            put("version", addon.version)
            put("description", addon.description)
            put("url", addon.url)
        })
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("addons", array.toString())
        .apply()
}

private suspend fun installAddon(url: String): AddonInfo =
    withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()

        require(
            cleanUrl.startsWith("https://") ||
                cleanUrl.startsWith("http://")
        ) {
            "Enter a valid HTTP or HTTPS manifest URL."
        }

        val manifest = getJson(cleanUrl)

        val id = manifest.optString("id")
        val name = manifest.optString("name")

        require(id.isNotBlank() && name.isNotBlank()) {
            "This is not a valid add-on manifest."
        }

        require(
            manifest.has("resources") || manifest.has("catalogs")
        ) {
            "The manifest has no resources or catalogues."
        }

        AddonInfo(
            id = id,
            name = name,
            version = manifest.optString("version", "Unknown"),
            description = manifest.optString("description"),
            url = cleanUrl
        )
    }

/* ---------------- STREAM DISCOVERY ---------------- */

private fun addonBaseUrl(manifestUrl: String): String {
    return manifestUrl.trim()
        .substringBefore("?")
        .removeSuffix("/")
        .removeSuffix("manifest.json")
        .removeSuffix("/")
}

private suspend fun fetchAddonStreams(
    addons: List<AddonInfo>,
    item: CatalogItem
): Pair<List<StreamSource>, List<String>> =
    withContext(Dispatchers.IO) {
        val allStreams = mutableListOf<StreamSource>()
        val errors = mutableListOf<String>()

        addons.forEach { addon ->
            try {
                val base = addonBaseUrl(addon.url)

                val streamUrl =
                    "$base/stream/${item.type}/${item.id}.json"

                val json = getJson(streamUrl)
                val streams = json.optJSONArray("streams")
                    ?: JSONArray()

                for (index in 0 until streams.length()) {
                    val stream = streams.optJSONObject(index)
                        ?: continue

                    val playableUrl = stream.optString("url")

                    // Direct URLs can be sent to the built-in player.
                    // Torrent hashes and external links need other handling.
                    if (
                        playableUrl.startsWith("https://") ||
                        playableUrl.startsWith("http://")
                    ) {
                        allStreams.add(
                            StreamSource(
                                name = addon.name,
                                title = stream.optString(
                                    "title",
                                    stream.optString("name", "Available source")
                                ),
                                url = playableUrl
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                errors.add("${addon.name}: ${e.message ?: "Could not load streams"}")
            }
        }

        Pair(allStreams.distinctBy { it.url }, errors)
    }

/* ---------------- SAVED MOVIES ---------------- */

private fun loadSaved(context: Context): List<CatalogItem> {
    return try {
        val data = context.getSharedPreferences(
            "reelnest", Context.MODE_PRIVATE
        ).getString("saved", "[]") ?: "[]"

        val array = JSONArray(data)

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            parseCatalogItem(
                obj,
                obj.optString("type", "movie")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveSaved(context: Context, list: List<CatalogItem>) {
    val array = JSONArray()

    list.forEach { item ->
        val obj = JSONObject().apply {
            put("id", item.id)
            put("type", item.type)
            put("name", item.name)
            put("year", item.year)
            put("poster", item.poster)
            put("description", item.description)
            put("imdbRating", item.rating)

            val genres = JSONArray()
            item.genres.forEach { genres.put(it) }
            put("genres", genres)
        }

        array.put(obj)
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("saved", array.toString())
        .apply()
}

/* ---------------- PLUGINS AND REPOSITORIES ---------------- */

private fun loadRepositories(context: Context): List<RepositoryInfo> {
    return try {
        val array = JSONArray(
            context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
                .getString("repositories", "[]") ?: "[]"
        )

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            RepositoryInfo(
                obj.optString("name"),
                obj.optString("url")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveRepositories(
    context: Context,
    list: List<RepositoryInfo>
) {
    val array = JSONArray()

    list.forEach {
        array.put(JSONObject().apply {
            put("name", it.name)
            put("url", it.url)
        })
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("repositories", array.toString())
        .apply()
}

private fun loadPlugins(context: Context): List<PluginInfo> {
    return try {
        val array = JSONArray(
            context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
                .getString("plugins", "[]") ?: "[]"
        )

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            PluginInfo(
                obj.optString("id"),
                obj.optString("name"),
                obj.optString("version"),
                obj.optString("description"),
                obj.optString("downloadUrl"),
                obj.optString("repository")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun savePlugins(context: Context, list: List<PluginInfo>) {
    val array = JSONArray()

    list.forEach {
        array.put(JSONObject().apply {
            put("id", it.id)
            put("name", it.name)
            put("version", it.version)
            put("description", it.description)
            put("downloadUrl", it.downloadUrl)
            put("repository", it.repository)
        })
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("plugins", array.toString())
        .apply()
}

private suspend fun fetchRepository(
    url: String
): Pair<String, List<PluginInfo>> {
    val json = getJson(url)
    val name = json.optString("name", "Plugin Repository")
    val array = json.optJSONArray("plugins")
        ?: throw Exception("Repository has no plugins list.")

    val plugins = (0 until array.length()).mapNotNull { index ->
        val plugin = array.optJSONObject(index)
            ?: return@mapNotNull null

        val id = plugin.optString("id")
        val pluginName = plugin.optString("name")

        if (id.isBlank() || pluginName.isBlank()) {
            null
        } else {
            PluginInfo(
                id,
                pluginName,
                plugin.optString("version", "1.0"),
                plugin.optString("description"),
                plugin.optString("downloadUrl"),
                url
            )
        }
    }

    return Pair(name, plugins)
}

/* ---------------- MAIN ACTIVITY ---------------- */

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
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var results by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }

    var saved by remember { mutableStateOf(loadSaved(context)) }
    var addons by remember { mutableStateOf(loadAddons(context)) }
    var repositories by remember { mutableStateOf(loadRepositories(context)) }
    var plugins by remember { mutableStateOf(loadPlugins(context)) }
    var foundPlugins by remember { mutableStateOf<List<PluginInfo>>(emptyList()) }

    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    var streamItem by remember { mutableStateOf<CatalogItem?>(null) }
    var streams by remember { mutableStateOf<List<StreamSource>>(emptyList()) }
    var streamErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var streamLoading by remember { mutableStateOf(false) }
    var playingStream by remember { mutableStateOf<StreamSource?>(null) }

    LaunchedEffect(Unit) {
        movies = fetchCatalog("movie")
        series = fetchCatalog("series")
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
                if (selected == null && streamItem == null && playingStream == null) {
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
                playingStream != null -> {
                    PlayerScreen(
                        stream = playingStream!!,
                        title = streamItem?.name ?: "ReelNest Player",
                        onBack = { playingStream = null }
                    )
                }

                streamItem != null -> {
                    StreamSelectionScreen(
                        item = streamItem!!,
                        streams = streams,
                        errors = streamErrors,
                        loading = streamLoading,
                        onBack = {
                            streamItem = null
                            streams = emptyList()
                            streamErrors = emptyList()
                        },
                        onPlay = { playingStream = it }
                    )
                }

                selected != null -> {
                    DetailScreen(
                        item = selected!!,
                        saved = saved.any {
                            it.id == selected!!.id &&
                                it.type == selected!!.type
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
                            } else {
                                saved + item
                            }
                            saveSaved(context, saved)
                        },
                        onPlay = { item ->
                            selected = null
                            streamItem = item
                            streams = emptyList()
                            streamErrors = emptyList()
                            streamLoading = true

                            scope.launch {
                                val result = fetchAddonStreams(addons, item)
                                streams = result.first
                                streamErrors = result.second
                                streamLoading = false
                            }
                        },
                        onEpisode = { episode, parent ->
                            val episodeItem = CatalogItem(
                                id = episode.id,
                                type = "series",
                                name = "${parent.name} - ${episode.title}",
                                poster = parent.poster
                            )

                            selected = null
                            streamItem = episodeItem
                            streams = emptyList()
                            streamErrors = emptyList()
                            streamLoading = true

                            scope.launch {
                                val result = fetchAddonStreams(addons, episodeItem)
                                streams = result.first
                                streamErrors = result.second
                                streamLoading = false
                            }
                        },
                        modifier = Modifier.padding(padding)
                    )
                }

                else -> {
                    Column(
                        Modifier.fillMaxSize().padding(padding)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "R",
                                color = RED,
                                fontSize = 38.sp,
                                fontWeight = FontWeight.Black
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "ReelNest",
                                fontSize = 25.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        when (tab) {
                            "Home" -> {
                                LazyColumn(
                                    contentPadding = PaddingValues(14.dp)
                                ) {
                                    item {
                                        Text(
                                            "Discover something amazing.",
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(Modifier.height(18.dp))
                                        Text(
                                            "Popular Movies",
                                            fontSize = 19.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    items(movies.take(15)) { item ->
                                        CatalogCard(item) {
                                            openDetails(item, scope) {
                                                selected = it
                                            }
                                        }
                                    }

                                    item {
                                        Spacer(Modifier.height(16.dp))
                                        Text(
                                            "Popular Series",
                                            fontSize = 19.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    items(series.take(15)) { item ->
                                        CatalogCard(item) {
                                            openDetails(item, scope) {
                                                selected = it
                                            }
                                        }
                                    }
                                }
                            }

                            "Discover" -> {
                                var filter by remember { mutableStateOf("All") }

                                Column {
                                    Row(
                                        Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf("All", "Movies", "Series").forEach {
                                            FilterChip(
                                                selected = filter == it,
                                                onClick = { filter = it },
                                                label = { Text(it) }
                                            )
                                        }
                                    }

                                    val list = when (filter) {
                                        "Movies" -> movies
                                        "Series" -> series
                                        else -> movies + series
                                    }

                                    LazyColumn(
                                        contentPadding = PaddingValues(12.dp)
                                    ) {
                                        items(list) { item ->
                                            CatalogCard(item) {
                                                openDetails(item, scope) {
                                                    selected = it
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "Search" -> {
                                Column(Modifier.padding(16.dp)) {
                                    Text(
                                        "Find your next watch",
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold
                                    )

                                    OutlinedTextField(
                                        value = query,
                                        onValueChange = { query = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = {
                                            Text("Search movies or series")
                                        },
                                        singleLine = true,
                                        trailingIcon = {
                                            IconButton(
                                                onClick = {
                                                    scope.launch {
                                                        loading = true
                                                        results =
                                                            searchCatalog("movie", query) +
                                                            searchCatalog("series", query)
                                                        loading = false
                                                        message =
                                                            if (results.isEmpty()) "No results found."
                                                            else ""
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    Icons.Default.Search,
                                                    contentDescription = "Search"
                                                )
                                            }
                                        }
                                    )

                                    if (loading) {
                                        CircularProgressIndicator()
                                    }

                                    Text(message, color = RED)

                                    LazyColumn {
                                        items(results) { item ->
                                            CatalogCard(item) {
                                                openDetails(item, scope) {
                                                    selected = it
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "My List" -> {
                                if (saved.isEmpty()) {
                                    EmptyMessage(
                                        "Your list is empty. Save movies and series to find them here."
                                    )
                                } else {
                                    LazyColumn(
                                        contentPadding = PaddingValues(12.dp)
                                    ) {
                                        items(saved) { item ->
                                            CatalogCard(item) {
                                                openDetails(item, scope) {
                                                    selected = it
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "Add-ons" -> {
                                AddonsScreen(
                                    addons = addons,
                                    message = message,
                                    loading = loading,
                                    onInstall = { url ->
                                        scope.launch {
                                            loading = true
                                            message = "Checking manifest..."

                                            try {
                                                val addon = installAddon(url)

                                                if (addons.any { it.id == addon.id }) {
                                                    message = "This add-on is already installed."
                                                } else {
                                                    addons = addons + addon
                                                    saveAddons(context, addons)
                                                    message = "${addon.name} installed successfully!"
                                                }
                                            } catch (e: Exception) {
                                                message = e.message ?: "Installation failed."
                                            }

                                            loading = false
                                        }
                                    },
                                    onRemove = { addon ->
                                        addons = addons.filterNot { it.id == addon.id }
                                        saveAddons(context, addons)
                                        message = "${addon.name} removed."
                                    }
                                )
                            }

                            "Plugins" -> {
                                PluginsScreen(
                                    repositories = repositories,
                                    plugins = plugins,
                                    foundPlugins = foundPlugins,
                                    message = message,
                                    loading = loading,
                                    onAddRepository = { url ->
                                        scope.launch {
                                            loading = true
                                            message = "Checking repository..."

                                            try {
                                                val (name, found) = fetchRepository(url)
                                                foundPlugins = found
                                                repositories =
                                                    repositories.filterNot { it.url == url } +
                                                        RepositoryInfo(name, url)
                                                saveRepositories(context, repositories)
                                                message = "$name added. Found ${found.size} plugins."
                                            } catch (e: Exception) {
                                                message = e.message ?: "Repository failed."
                                            }

                                            loading = false
                                        }
                                    },
                                    onInstallPlugin = { plugin ->
                                        if (plugins.any { it.id == plugin.id }) {
                                            message = "Plugin already installed."
                                        } else {
                                            plugins = plugins + plugin
                                            savePlugins(context, plugins)
                                            message = "${plugin.name} added."
                                        }
                                    },
                                    onRemovePlugin = { plugin ->
                                        plugins = plugins.filterNot { it.id == plugin.id }
                                        savePlugins(context, plugins)
                                        message = "${plugin.name} removed."
                                    },
                                    onRemoveRepository = { repo ->
                                        repositories = repositories.filterNot {
                                            it.url == repo.url
                                        }
                                        saveRepositories(context, repositories)
                                        message = "Repository removed."
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun openDetails(
    item: CatalogItem,
    scope: kotlinx.coroutines.CoroutineScope,
    onSelected: (CatalogItem) -> Unit
) {
    onSelected(item)
    scope.launch {
        fetchDetails(item)?.let { onSelected(it) }
    }
}

/* ---------------- ADD-ON SCREEN ---------------- */

@Composable
fun AddonsScreen(
    addons: List<AddonInfo>,
    message: String,
    loading: Boolean,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit
) {
    var url by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().padding(16.dp)
    ) {
        Text(
            "Add-ons Manager",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Install compatible Stremio add-ons using their manifest URL.",
            color = Color.LightGray
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Manifest URL") },
            placeholder = { Text("https://example.com/manifest.json") },
            singleLine = true
        )

        Button(
            onClick = { onInstall(url) },
            enabled = url.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (loading) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
            }
            Text("Install add-on")
        }

        Text(message, color = RED)

        Spacer(Modifier.height(16.dp))

        Text(
            "Installed Add-ons (${addons.size})",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        if (addons.isEmpty()) {
            EmptyMessage("No add-ons installed yet.")
        } else {
            LazyColumn {
                items(addons) { addon ->
                    Card(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = CARD)
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(addon.name, fontWeight = FontWeight.Bold)
                            Text("Version: ${addon.version}")

                            if (addon.description.isNotBlank()) {
                                Text(addon.description, color = Color.LightGray)
                            }

                            Text(
                                addon.url,
                                color = Color.Gray,
                                fontSize = 11.sp
                            )

                            TextButton(onClick = { onRemove(addon) }) {
                                Text("Uninstall")
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ---------------- STREAM SELECTION ---------------- */

@Composable
fun StreamSelectionScreen(
    item: CatalogItem,
    streams: List<StreamSource>,
    errors: List<String>,
    loading: Boolean,
    onBack: () -> Unit,
    onPlay: (StreamSource) -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(16.dp)
    ) {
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

        Spacer(Modifier.height(16.dp))

        if (loading) {
            CircularProgressIndicator()
            Text("Checking installed add-ons...")
        } else if (streams.isEmpty()) {
            Text(
                "No directly playable sources were returned.",
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Some add-ons return torrent hashes, external links or sources requiring special services. Those are not playable in this first player build.",
                color = Color.LightGray
            )
        } else {
            Text(
                "${streams.size} playable source(s) found",
                color = RED
            )

            LazyColumn {
                items(streams) { stream ->
                    Card(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = CARD)
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                stream.name,
                                fontWeight = FontWeight.Bold
                            )
                            Text(stream.title, color = Color.LightGray)

                            Button(
                                onClick = { onPlay(stream) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = null
                                )
                                Text("Play source")
                            }
                        }
                    }
                }
            }
        }

        if (errors.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("Some add-ons could not respond:", color = RED)

            errors.take(5).forEach {
                Text(it, color = Color.LightGray, fontSize = 12.sp)
            }
        }
    }
}

/* ---------------- VIDEO PLAYER ---------------- */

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
    var trackType by remember { mutableIntStateOf(C.TRACK_TYPE_AUDIO) }

    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }

    Column(
        Modifier.fillMaxSize().background(Color.Black)
    ) {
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

            Text(
                title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
        }

        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = true
                    setShowSubtitleButton(true)
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )

        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Button(onClick = {
                trackType = C.TRACK_TYPE_AUDIO
                showTracks = true
            }) {
                Text("Audio")
            }

            Button(onClick = {
                trackType = C.TRACK_TYPE_TEXT
                showTracks = true
            }) {
                Text("Subtitles")
            }
        }

        if (showTracks) {
            AlertDialog(
                onDismissRequest = { showTracks = false },
                title = {
                    Text(
                        if (trackType == C.TRACK_TYPE_AUDIO) {
                            "Audio tracks"
                        } else {
                            "Subtitle tracks"
                        }
                    )
                },
                text = {
                    Column {
                        TextButton(
                            onClick = {
                                player.trackSelectionParameters =
                                    player.trackSelectionParameters
                                        .buildUpon()
                                        .setTrackTypeDisabled(trackType, true)
                                        .build()
                                showTracks = false
                            }
                        ) {
                            Text(
                                if (trackType == C.TRACK_TYPE_TEXT) {
                                    "Turn subtitles off"
                                } else {
                                    "Disable this track type"
                                }
                            )
                        }

                        player.currentTracks.groups.forEach { group ->
                            if (group.type == trackType) {
                                for (index in 0 until group.length) {
                                    val format =
                                        group.getTrackFormat(index)

                                    val label = format.label
                                        ?: format.language
                                        ?: "Track ${index + 1}"

                                    TextButton(
                                        onClick = {
                                            player.trackSelectionParameters =
                                                player.trackSelectionParameters
                                                    .buildUpon()
                                                    .setTrackTypeDisabled(trackType, false)
                                                    .clearOverridesOfType(trackType)
                                                    .addOverride(
                                                        TrackSelectionOverride(
                                                            group.mediaTrackGroup,
                                                            index
                                                        )
                                                    )
                                                    .build()

                                            showTracks = false
                                        }
                                    ) {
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

/* ---------------- PLUGINS SCREEN ---------------- */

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

    Column(
        Modifier.fillMaxSize().padding(16.dp)
    ) {
        Text(
            "Plugins & Repositories",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Manage plugin repositories separately from Stremio add-ons.",
            color = Color.LightGray
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Repository JSON URL") },
            placeholder = { Text("https://example.com/repository.json") },
            singleLine = true
        )

        Button(
            onClick = { onAddRepository(url.trim()) },
            enabled = url.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Add repository")
        }

        Text(message, color = RED)

        Spacer(Modifier.height(14.dp))

        Text(
            "Repositories (${repositories.size})",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        LazyColumn(
            modifier = Modifier.weight(1f, fill = false)
        ) {
            items(repositories) { repo ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(repo.name, fontWeight = FontWeight.Bold)
                        Text(
                            repo.url,
                            fontSize = 10.sp,
                            color = Color.LightGray
                        )
                    }

                    TextButton(onClick = { onRemoveRepository(repo) }) {
                        Text("Remove")
                    }
                }
            }

            item {
                Text(
                    "Installed Plugins (${plugins.size})",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            items(plugins) { plugin ->
                PluginCard(plugin, "Uninstall") {
                    onRemovePlugin(plugin)
                }
            }

            item {
                Spacer(Modifier.height(14.dp))
                Text(
                    "Available Plugins",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Add a repository to discover its plugins.",
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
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
            Text(plugin.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Version ${plugin.version}")

            if (plugin.description.isNotBlank()) {
                Text(plugin.description, color = Color.LightGray)
            }

            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

/* ---------------- CATALOGUE CARD ---------------- */

@Composable
fun CatalogCard(
    item: CatalogItem,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .background(Color(0xFF1D1D25), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = item.poster,
            contentDescription = item.name,
            modifier = Modifier.width(86.dp).height(120.dp)
        )

        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            Text(item.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(item.year, color = Color.LightGray)
            Text(
                if (item.type == "series") "Series" else "Movie",
                color = RED,
                fontSize = 12.sp
            )

            if (item.rating.isNotBlank()) {
                Text("★ ${item.rating}", color = Color(0xFFFFC857))
            }
        }

        Icon(
            Icons.Default.ChevronRight,
            contentDescription = "Open",
            tint = Color.LightGray
        )
    }
}

/* ---------------- DETAILS SCREEN ---------------- */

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
    Column(
        modifier.fillMaxSize().padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }

            Text("Title details", fontWeight = FontWeight.Bold)
        }

        LazyColumn {
            item {
                AsyncImage(
                    model = item.poster,
                    contentDescription = item.name,
                    modifier = Modifier.fillMaxWidth().height(300.dp)
                )

                Spacer(Modifier.height(16.dp))

                Text(
                    item.name,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    "${item.year} • ${item.type}",
                    color = Color.LightGray
                )

                if (item.rating.isNotBlank()) {
                    Text("★ ${item.rating}", color = Color(0xFFFFC857))
                }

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

                Spacer(Modifier.height(16.dp))

                Text(
                    "Overview",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    item.description.ifBlank { "No description available." },
                    color = Color.LightGray
                )

                if (item.genres.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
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

            if (item.type == "series") {
                items(item.episodes) { episode ->
                    Card(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        colors = CardDefaults.cardColors(containerColor = CARD)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Season ${episode.season} • Episode ${episode.number}",
                                    color = RED,
                                    fontSize = 12.sp
                                )
                                Text(episode.title, fontWeight = FontWeight.Bold)
                            }

                            IconButton(
                                onClick = { onEpisode(episode, item) }
                            ) {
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
