package com.reelnest.app

import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TMDB = "https://api.themoviedb.org/3"
private const val IMAGE = "https://image.tmdb.org/t/p/w500"
private const val BACKDROP = "https://image.tmdb.org/t/p/w780"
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

data class CastMember(
    val name: String,
    val character: String,
    val photo: String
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
    val imdbId: String = "",
    val backdrop: String = "",
    val cast: List<CastMember> = emptyList(),
    val trailer: String = ""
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

private fun encode(s: String) =
    URLEncoder.encode(s, "UTF-8")

private suspend fun getJson(url: String): JSONObject =
    withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "ReelNest Android")

        try {
            val code = connection.responseCode

            if (code !in 200..299) {
                throw Exception("Server returned HTTP $code")
            }

            JSONObject(
                connection.inputStream.bufferedReader().use {
                    it.readText()
                }
            )
        } finally {
            connection.disconnect()
        }
    }

private fun tmdbUrl(path: String, extra: String = ""): String {
    val key = BuildConfig.TMDB_API_KEY.trim()

    if (key.isBlank()) {
        throw Exception(
            "TMDB API key missing. Check GitHub Actions secret TMDB_API_KEY."
        )
    }

    return "$TMDB$path?api_key=$key&language=en-US$extra"
}

private fun tmdbItem(
    obj: JSONObject,
    type: String
): CatalogItem {

    val id = obj.optInt("id").toString()

    val title = obj.optString(
        if (type == "movie") "title" else "name",
        "Unknown title"
    )

    val date = obj.optString(
        if (type == "movie") "release_date" else "first_air_date"
    )

    val poster = obj.optString("poster_path")
    val backdrop = obj.optString("backdrop_path")

    val genres = mutableListOf<String>()
    val genreArray = obj.optJSONArray("genres") ?: JSONArray()

    for (i in 0 until genreArray.length()) {
        genreArray.optJSONObject(i)?.let {
            genres.add(it.optString("name"))
        }
    }

    return CatalogItem(
        id = id,
        type = type,
        name = title,
        year = date.take(4),
        poster = if (poster.isBlank() || poster == "null") "" else IMAGE + poster,
        backdrop = if (backdrop.isBlank() || backdrop == "null") "" else BACKDROP + backdrop,
        description = obj.optString("overview"),
        rating = obj.optDouble("vote_average", 0.0)
            .takeIf { it > 0 }
            ?.let { String.format("%.1f", it) } ?: "",
        genres = genres,
        tmdbId = id,
        imdbId = obj.optString("imdb_id")
    )
}

private suspend fun tmdbList(
    path: String,
    type: String
): List<CatalogItem> {

    val json = getJson(tmdbUrl(path))
    val array = json.optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull {
        array.optJSONObject(it)?.let { obj ->
            tmdbItem(obj, type)
        }
    }
}

private suspend fun fetchTrending(): List<CatalogItem> {
    val json = getJson(tmdbUrl("/trending/all/week"))
    val array = json.optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull {
        val obj = array.optJSONObject(it) ?: return@mapNotNull null

        when (obj.optString("media_type")) {
            "movie" -> tmdbItem(obj, "movie")
            "tv" -> tmdbItem(obj, "series")
            else -> null
        }
    }
}

private suspend fun searchTmdb(
    query: String,
    genre: String = "",
    year: String = ""
): List<CatalogItem> {

    if (query.isBlank()) return emptyList()

    val json = getJson(
        tmdbUrl("/search/multi", "&query=${encode(query)}")
    )

    val array = json.optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull {
        val obj = array.optJSONObject(it)
            ?: return@mapNotNull null

        when (obj.optString("media_type")) {
            "movie" -> tmdbItem(obj, "movie")
            "tv" -> tmdbItem(obj, "series")
            else -> null
        }
    }.filter {
        (year.isBlank() || it.year == year) &&
        (genre.isBlank() || it.genres.any { g ->
            g.equals(genre, true)
        })
    }
}

private suspend fun fetchDetails(
    item: CatalogItem
): CatalogItem {

    if (item.tmdbId.isBlank()) return item

    val type = if (item.type == "series") "tv" else "movie"

    val json = getJson(
        tmdbUrl("/$type/${item.tmdbId}", "&append_to_response=credits,videos")
    )

    val details = tmdbItem(json, item.type)

    val cast = mutableListOf<CastMember>()

    val credits = json.optJSONObject("credits")
    val castArray = credits?.optJSONArray("cast") ?: JSONArray()

    for (i in 0 until minOf(castArray.length(), 15)) {
        val person = castArray.optJSONObject(i) ?: continue
        val photo = person.optString("profile_path")

        cast.add(
            CastMember(
                person.optString("name"),
                person.optString("character"),
                if (photo.isBlank() || photo == "null") "" else IMAGE + photo
            )
        )
    }

    val videos = json.optJSONObject("videos")
        ?.optJSONArray("results") ?: JSONArray()

    var trailer = ""

    for (i in 0 until videos.length()) {
        val video = videos.optJSONObject(i) ?: continue

        if (
            video.optString("site") == "YouTube" &&
            video.optString("type") == "Trailer"
        ) {
            trailer = "https://www.youtube.com/watch?v=" +
                video.optString("key")
            break
        }
    }

    val imdb = if (type == "movie") {
        json.optString("imdb_id")
    } else {
        getJson(
            tmdbUrl("/tv/${item.tmdbId}/external_ids")
        ).optString("imdb_id")
    }

    val episodes = mutableListOf<Episode>()

    if (type == "tv") {
        val seasons = json.optJSONArray("seasons") ?: JSONArray()

        for (i in 0 until seasons.length()) {
            val season = seasons.optJSONObject(i) ?: continue
            val seasonNo = season.optInt("season_number")

            if (seasonNo <= 0) continue

            try {
                val seasonJson = getJson(
                    tmdbUrl("/tv/${item.tmdbId}/season/$seasonNo")
                )

                val eps = seasonJson.optJSONArray("episodes")
                    ?: JSONArray()

                for (j in 0 until eps.length()) {
                    val ep = eps.optJSONObject(j) ?: continue

                    episodes.add(
                        Episode(
                            "tmdb:${item.tmdbId}:$seasonNo:${ep.optInt("episode_number")}",
                            ep.optString("name", "Episode ${j + 1}"),
                            seasonNo,
                            ep.optInt("episode_number")
                            
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
    }

    return details.copy(
        imdbId = imdb,
        cast = cast,
        trailer = trailer,
        episodes = episodes
    )
}
data class PluginInfo(
    val id: String,
    val name: String,
    val url: String
)

data class RepositoryInfo(
    val name: String,
    val url: String
)

private fun prefs(context: Context) =
    context.getSharedPreferences("reelnest_data", Context.MODE_PRIVATE)

private fun saveItems(
    context: Context,
    key: String,
    items: List<CatalogItem>
) {
    val array = JSONArray()

    items.forEach { item ->
        val obj = JSONObject()
        obj.put("id", item.id)
        obj.put("type", item.type)
        obj.put("name", item.name)
        obj.put("year", item.year)
        obj.put("poster", item.poster)
        obj.put("description", item.description)
        obj.put("rating", item.rating)
        obj.put("tmdbId", item.tmdbId)
        obj.put("imdbId", item.imdbId)
        obj.put("backdrop", item.backdrop)
        array.put(obj)
    }

    prefs(context).edit().putString(key, array.toString()).apply()
}

private fun loadItems(
    context: Context,
    key: String
): List<CatalogItem> {
    val raw = prefs(context).getString(key, "[]") ?: "[]"
    val array = JSONArray(raw)

    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null

        CatalogItem(
            id = obj.optString("id"),
            type = obj.optString("type", "movie"),
            name = obj.optString("name"),
            year = obj.optString("year"),
            poster = obj.optString("poster"),
            description = obj.optString("description"),
            rating = obj.optString("rating"),
            tmdbId = obj.optString("tmdbId"),
            imdbId = obj.optString("imdbId"),
            backdrop = obj.optString("backdrop")
        )
    }
}

private fun saveStringList(
    context: Context,
    key: String,
    values: List<String>
) {
    val array = JSONArray()
    values.forEach { array.put(it) }
    prefs(context).edit().putString(key, array.toString()).apply()
}

private fun loadStringList(
    context: Context,
    key: String
): List<String> {
    val array = JSONArray(
        prefs(context).getString(key, "[]") ?: "[]"
    )

    return (0 until array.length()).mapNotNull {
        array.optString(it).takeIf { value -> value.isNotBlank() }
    }
}

private suspend fun installAddon(url: String): AddonInfo {
    val cleanUrl = url.trim().trimEnd('/')
    val manifest = getJson("$cleanUrl/manifest.json")

    return AddonInfo(
        id = manifest.optString("id", cleanUrl),
        name = manifest.optString("name", "Unnamed add-on"),
        version = manifest.optString("version", "Unknown"),
        description = manifest.optString("description", ""),
        url = cleanUrl
    )
}

private suspend fun discoverStreams(
    addons: List<AddonInfo>,
    item: CatalogItem
): List<StreamSource> = withContext(Dispatchers.IO) {

    val imdb = item.imdbId.ifBlank { item.tmdbId }
    if (imdb.isBlank()) return@withContext emptyList()

    val type = if (item.type == "series") "series" else "movie"
    val found = mutableListOf<StreamSource>()

    addons.forEach { addon ->
        try {
            val id = if (type == "movie") {
                imdb
            } else {
                "$imdb:1:1"
            }

            val json = getJson(
                "${addon.url}/stream/$type/${encode(id)}.json"
            )

            val streams = json.optJSONArray("streams") ?: JSONArray()

            for (i in 0 until streams.length()) {
                val stream = streams.optJSONObject(i) ?: continue
                val streamUrl = stream.optString("url")

                if (streamUrl.startsWith("http")) {
                    found.add(
                        StreamSource(
                            name = addon.name,
                            title = stream.optString(
                                "title",
                                stream.optString("name", "Stream")
                            ),
                            url = streamUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // One unavailable add-on should not stop other add-ons.
        }
    }

    found.distinctBy { it.url }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ReelNestApp()
        }
    }
}

@Composable
fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableStateOf("Home") }
    var selectedItem by remember { mutableStateOf<CatalogItem?>(null) }
    var selectedStream by remember { mutableStateOf<StreamSource?>(null) }

    var myList by remember {
        mutableStateOf(loadItems(context, "my_list"))
    }

    var history by remember {
        mutableStateOf(loadItems(context, "watch_history"))
    }

    var addons by remember {
        mutableStateOf<List<AddonInfo>>(emptyList())
    }

    var plugins by remember {
        mutableStateOf(
            loadStringList(context, "plugins").map {
                PluginInfo(it, it, it)
            }
        )
    }

    var repositories by remember {
        mutableStateOf(
            loadStringList(context, "repositories").map {
                RepositoryInfo(it, it)
            }
        )
    }

    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun toggleSaved(item: CatalogItem) {
        myList = if (myList.any { it.id == item.id && it.type == item.type }) {
            myList.filterNot { it.id == item.id && it.type == item.type }
        } else {
            listOf(item) + myList
        }

        saveItems(context, "my_list", myList)
    }

    fun addToHistory(item: CatalogItem) {
        history = listOf(item) +
            history.filterNot { it.id == item.id && it.type == item.type }

        saveItems(context, "watch_history", history)
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = RED,
            background = DARK,
            surface = CARD
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = DARK
        ) {
            when {
                selectedStream != null -> {
                    PlayerScreen(
                        stream = selectedStream!!,
                        onBack = { selectedStream = null }
                    )
                }

                selectedItem != null -> {
                    DetailScreen(
                        item = selectedItem!!,
                        saved = myList.any {
                            it.id == selectedItem!!.id &&
                                it.type == selectedItem!!.type
                        },
                        onBack = { selectedItem = null },
                        onSave = { toggleSaved(selectedItem!!) },
                        onPlay = {
                            val item = selectedItem!!
                            addToHistory(item)

                            scope.launch {
                                loading = true
                                message = "Looking for available streams..."

                                try {
                                    val streams = discoverStreams(addons, item)

                                    if (streams.isNotEmpty()) {
                                        selectedStream = streams.first()
                                        message = ""
                                    } else {
                                        message = "No streams found. Check your installed add-ons."
                                    }
                                } catch (e: Exception) {
                                    message = e.message ?: "Could not find streams."
                                }

                                loading = false
                            }
                        },
                        onTrailer = {
                            val trailer = selectedItem!!.trailer
                            if (trailer.isNotBlank()) {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(trailer)
                                )
                                context.startActivity(intent)
                            }
                        },
                        loading = loading,
                        message = message
                    )
                }

                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "R",
                                    color = RED,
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
                            }

                            Icon(
                                Icons.Default.AccountCircle,
                                contentDescription = "Profile",
                                tint = Color.LightGray,
                                modifier = Modifier.size(29.dp)
                            )
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            when (selectedTab) {
                                "Home", "Discover" -> HomeScreen(
                                    onItemClick = { selectedItem = it }
                                )

                                "Search" -> SearchScreen(
                                    onItemClick = { selectedItem = it }
                                )

                                "My List" -> MyListScreen(
                                    items = myList,
                                    history = history,
                                    onItemClick = { selectedItem = it },
                                    onRemove = { toggleSaved(it) }
                                )

                                "Add-ons" -> AddonsScreen(
                                    addons = addons,
                                    onInstall = { url ->
                                        scope.launch {
                                            loading = true
                                            message = ""

                                            try {
                                                val addon = installAddon(url)
                                                addons = addons.filterNot {
                                                    it.id == addon.id
                                                } + addon
                                                message = "${addon.name} installed successfully."
                                            } catch (e: Exception) {
                                                message = e.message
                                                    ?: "Could not install this add-on."
                                            }

                                            loading = false
                                        }
                                    },
                                    onRemove = { addon ->
                                        addons = addons.filterNot {
                                            it.id == addon.id
                                        }
                                    },
                                    loading = loading,
                                    message = message
                                )

                                "Plugins" -> PluginsScreen(
                                    plugins = plugins,
                                    repositories = repositories,
                                    onAddPlugin = { url ->
                                        plugins = plugins + PluginInfo(
                                            id = url,
                                            name = url,
                                            url = url
                                        )
                                        saveStringList(
                                            context,
                                            "plugins",
                                            plugins.map { it.url }
                                        )
                                    },
                                    onRemovePlugin = { plugin ->
                                        plugins = plugins.filterNot {
                                            it.id == plugin.id
                                        }
                                        saveStringList(
                                            context,
                                            "plugins",
                                            plugins.map { it.url }
                                        )
                                    },
                                    onAddRepository = { url ->
                                        repositories = repositories + RepositoryInfo(
                                            name = url,
                                            url = url
                                        )
                                        saveStringList(
                                            context,
                                            "repositories",
                                            repositories.map { it.url }
                                        )
                                    },
                                    onRemoveRepository = { repository ->
                                        repositories = repositories.filterNot {
                                            it.url == repository.url
                                        }
                                        saveStringList(
                                            context,
                                            "repositories",
                                            repositories.map { it.url }
                                        )
                                    }
                                )

                                "Settings" -> SettingsScreen()
                            }
                        }

                        NavigationBar(
                            containerColor = Color(0xFF17171D),
                            contentColor = Color.White
                        ) {
                            val tabs = listOf(
                                "Home" to Icons.Default.Home,
                                "Search" to Icons.Default.Search,
                                "My List" to Icons.Default.Bookmarks,
                                "Add-ons" to Icons.Default.Extension,
                                "Plugins" to Icons.Default.Tune
                            )

                            tabs.forEach { (name, icon) ->
                                NavigationBarItem(
                                    selected = selectedTab == name,
                                    onClick = { selectedTab = name },
                                    icon = {
                                        Icon(
                                            icon,
                                            contentDescription = name
                                        )
                                    },
                                    label = {
                                        Text(
                                            name,
                                            fontSize = 10.sp
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = RED,
                                        selectedTextColor = RED,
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
private fun HomeScreen(
    onItemClick: (CatalogItem) -> Unit
) {
    var trending by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        loading = true
        error = ""

        try {
            coroutineScope {
                val trendingJob = async { fetchTrending() }
                val moviesJob = async {
                    tmdbList("/movie/popular", "movie")
                }
                val seriesJob = async {
                    tmdbList("/tv/popular", "series")
                }

                trending = trendingJob.await()
                movies = moviesJob.await()
                series = seriesJob.await()
            }
        } catch (e: Exception) {
            error = e.message ?: "Could not load the catalogue."
        }

        loading = false
    }

    val featured = trending.firstOrNull()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        if (featured != null) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(390.dp)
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
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(0xFF101014).copy(alpha = 0.65f),
                                        DARK
                                    )
                                )
                            )
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(20.dp)
                    ) {
                        Text(
                            "FEATURED THIS WEEK",
                            color = RED,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Spacer(Modifier.height(8.dp))

                        Text(
                            featured.name,
                            color = Color.White,
                            fontSize = 29.sp,
                            fontWeight = FontWeight.ExtraBold
                        )

                        if (featured.year.isNotBlank()) {
                            Text(
                                featured.year,
                                color = Color.LightGray,
                                fontSize = 13.sp
                            )
                        }

                        Spacer(Modifier.height(12.dp))

                        Button(
                            onClick = { onItemClick(featured) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RED
                            )
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Explore title")
                        }
                    }
                }
            }
        }

        item {
            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    color = RED
                )
            }

            if (error.isNotBlank()) {
                Text(
                    error,
                    color = Color(0xFFFF7777),
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        item {
            ContentRow(
                title = "Trending now",
                items = trending,
                onItemClick = onItemClick
            )
        }

        item {
            ContentRow(
                title = "Popular movies",
                items = movies,
                onItemClick = onItemClick
            )
        }

        item {
            ContentRow(
                title = "Popular series",
                items = series,
                onItemClick = onItemClick
            )
        }

        item {
            ContentRow(
                title = "More to discover",
                items = (trending + movies + series).distinctBy {
                    it.type + it.id
                }.take(20),
                onItemClick = onItemClick
            )
        }
    }
}

@Composable
private fun ContentRow(
    title: String,
    items: List<CatalogItem>,
    onItemClick: (CatalogItem) -> Unit
) {
    if (items.isEmpty()) return

    Column(
        modifier = Modifier.padding(top = 18.dp)
    ) {
        Text(
            title,
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                bottom = 12.dp
            )
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(items, key = { it.type + it.id }) { item ->
                PosterCard(
                    item = item,
                    onClick = { onItemClick(item) }
                )
            }
        }
    }
}

@Composable
private fun PosterCard(
    item: CatalogItem,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(125.dp)
            .clickable { onClick() }
    ) {
        AsyncImage(
            model = item.poster,
            contentDescription = item.name,
            modifier = Modifier
                .fillMaxWidth()
                .height(185.dp)
                .clip(RoundedCornerShape(12.dp)),
            contentScale = ContentScale.Crop
        )

        Spacer(Modifier.height(7.dp))

        Text(
            item.name,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2
        )

        Text(
            buildString {
                append(if (item.type == "series") "Series" else "Movie")
                if (item.year.isNotBlank()) append(" • ${item.year}")
                if (item.rating.isNotBlank()) append(" • ★ ${item.rating}")
            },
            color = Color.LightGray,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun SearchScreen(
    onItemClick: (CatalogItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("All") }
    var selectedYear by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            "Discover",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search movies and series") },
            leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = null)
            },
            trailingIcon = {
                if (query.isNotBlank()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear"
                        )
                    }
                }
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RED,
                unfocusedBorderColor = Color.Gray,
                cursorColor = RED
            )
        )

        Spacer(Modifier.height(12.dp))

        Text(
            "Content type",
            color = Color.LightGray,
            fontSize = 12.sp
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Movies", "Series").forEach { type ->
                FilterChip(
                    selected = selectedType == type,
                    onClick = { selectedType = type },
                    label = { Text(type) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RED,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        OutlinedTextField(
            value = selectedYear,
            onValueChange = {
                selectedYear = it.filter(Char::isDigit).take(4)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Release year (optional)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RED,
                unfocusedBorderColor = Color.Gray
            )
        )

        Spacer(Modifier.height(8.dp))

        Button(
            onClick = {
                scope.launch {
                    loading = true
                    error = ""

                    try {
                        val found = searchTmdb(
                            query,
                            year = selectedYear
                        )

                        results = when (selectedType) {
                            "Movies" -> found.filter {
                                it.type == "movie"
                            }

                            "Series" -> found.filter {
                                it.type == "series"
                            }

                            else -> found
                        }
                    } catch (e: Exception) {
                        error = e.message ?: "Search failed."
                        results = emptyList()
                    }

                    loading = false
                }
            },
            enabled = query.isNotBlank() && !loading,
            colors = ButtonDefaults.buttonColors(
                containerColor = RED
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Search, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Search")
        }

        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                color = RED
            )
        }

        if (error.isNotBlank()) {
            Text(
                error,
                color = Color(0xFFFF7777),
                modifier = Modifier.padding(top = 10.dp)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(top = 14.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(results, key = { it.type + it.id }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CARD)
                        .clickable { onItemClick(item) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        modifier = Modifier
                            .width(75.dp)
                            .height(110.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(
                            item.name,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "${item.type} • ${item.year}",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        if (item.rating.isNotBlank()) {
                            Text(
                                "★ ${item.rating}",
                                color = Color(0xFFFFC857),
                                fontSize = 12.sp
                            )
                        }

                        Text(
                            item.description,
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
private fun MyListScreen(
    items: List<CatalogItem>,
    history: List<CatalogItem>,
    onItemClick: (CatalogItem) -> Unit,
    onRemove: (CatalogItem) -> Unit
) {
    var showHistory by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            "My Library",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !showHistory,
                onClick = { showHistory = false },
                label = { Text("My List") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = RED,
                    selectedLabelColor = Color.White
                )
            )

            FilterChip(
                selected = showHistory,
                onClick = { showHistory = true },
                label = { Text("Watch history") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = RED,
                    selectedLabelColor = Color.White
                )
            )
        }

        val displayed = if (showHistory) history else items

        if (displayed.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (showHistory) {
                        "Your watch history will appear here."
                    } else {
                        "Your saved movies and series will appear here."
                    },
                    color = Color.LightGray
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(displayed, key = { it.type + it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CARD)
                            .clickable { onItemClick(item) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = item.poster,
                            contentDescription = item.name,
                            modifier = Modifier
                                .width(75.dp)
                                .height(105.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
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
                                fontSize = 12.sp
                            )
                        }

                        if (!showHistory) {
                            IconButton(
                                onClick = { onRemove(item) }
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Remove",
                                    tint = Color(0xFFFF7777)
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
private fun DetailScreen(
    item: CatalogItem,
    saved: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onPlay: () -> Unit,
    onTrailer: () -> Unit,
    loading: Boolean,
    message: String
) {
    var details by remember(item.id, item.type) {
        mutableStateOf(item)
    }

    var detailsLoading by remember {
        mutableStateOf(true)
    }

    var selectedSeason by remember {
        mutableIntStateOf(1)
    }

    LaunchedEffect(item.id, item.type) {
        detailsLoading = true

        try {
            details = fetchDetails(item)
        } catch (_: Exception) {
            details = item
        }

        detailsLoading = false
    }

    val seasons = details.episodes
        .map { it.season }
        .distinct()
        .sorted()

    val visibleEpisodes = details.episodes.filter {
        it.season == selectedSeason
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
            ) {
                AsyncImage(
                    model = details.backdrop.ifBlank {
                        details.poster
                    },
                    contentDescription = details.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.25f),
                                    DARK
                                )
                            )
                        )
                )

                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(
                            Color.Black.copy(alpha = 0.5f),
                            RoundedCornerShape(50)
                        )
                ) {
                    Icon(
                        Icons.Default.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp)
            ) {
                Text(
                    details.name,
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    buildString {
                        append(if (details.type == "series") "Series" else "Movie")
                        if (details.year.isNotBlank()) append(" • ${details.year}")
                        if (details.rating.isNotBlank()) append(" • ★ ${details.rating}")
                    },
                    color = Color.LightGray,
                    fontSize = 13.sp
                )

                if (details.genres.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        details.genres.joinToString("  •  "),
                        color = RED,
                        fontSize = 12.sp
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onPlay,
                        enabled = !loading,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RED
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Text(" Find streams")
                    }

                    OutlinedButton(
                        onClick = onSave
                    ) {
                        Icon(
                            if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = "Save"
                        )
                    }
                }

                if (details.trailer.isNotBlank()) {
                    OutlinedButton(
                        onClick = onTrailer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            Icons.Default.PlayCircleOutline,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Watch trailer")
                    }
                }

                if (loading || detailsLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        color = RED
                    )
                }

                if (message.isNotBlank()) {
                    Text(
                        message,
                        color = Color(0xFFFFC857),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                Spacer(Modifier.height(16.dp))

                Text(
                    "Overview",
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    details.description.ifBlank {
                        "No description available."
                    },
                    color = Color.LightGray,
                    fontSize = 14.sp
                )
            }
        }

        if (details.cast.isNotEmpty()) {
            item {
                Text(
                    "Cast",
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(
                        start = 18.dp,
                        top = 22.dp,
                        bottom = 12.dp
                    )
                )

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(details.cast) { person ->
                        Column(
                            modifier = Modifier.width(95.dp)
                        ) {
                            AsyncImage(
                                model = person.photo,
                                contentDescription = person.name,
                                modifier = Modifier
                                    .size(90.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Crop
                            )

                            Text(
                                person.name,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2
                            )

                            Text(
                                person.character,
                                color = Color.LightGray,
                                fontSize = 10.sp,
                                maxLines = 2
                            )
                        }
                    }
                }
            }
        }

        if (seasons.isNotEmpty()) {
            item {
                Text(
                    "Episodes",
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(
                        start = 18.dp,
                        top = 22.dp,
                        bottom = 10.dp
                    )
                )

                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState()
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    seasons.forEach { season ->
                        FilterChip(
                            selected = selectedSeason == season,
                            onClick = { selectedSeason = season },
                            label = { Text("Season $season") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RED,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }

            items(visibleEpisodes) { episode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 7.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CARD)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.PlayCircleOutline,
                        contentDescription = null,
                        tint = RED
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp)
                    ) {
                        Text(
                            "Episode ${episode.number}: ${episode.title}",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                        Text(
                            "Season ${episode.season}",
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddonsScreen(
    addons: List<AddonInfo>,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit,
    loading: Boolean,
    message: String
) {
    var url by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        Text(
            "Add-ons",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Install compatible Stremio-style add-ons using their manifest URL.",
            color = Color.LightGray,
            fontSize = 13.sp
        )

        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Add-on manifest URL") },
            placeholder = { Text("https://example.com") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RED,
                unfocusedBorderColor = Color.Gray
            )
        )

        Spacer(Modifier.height(10.dp))

        Button(
            onClick = {
                onInstall(url)
                url = ""
            },
            enabled = url.startsWith("http") && !loading,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RED
            )
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    Icons.Default.Add,
                    contentDescription = null
                )
                Spacer(Modifier.width(6.dp))
                Text("Install add-on")
            }
        }

        if (message.isNotBlank()) {
            Text(
                message,
                color = Color(0xFFFFC857),
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 10.dp)
            )
        }

        Text(
            "Installed add-ons (${addons.size})",
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(vertical = 14.dp)
        )

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(addons, key = { it.id }) { addon ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CARD)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Extension,
                        contentDescription = null,
                        tint = RED,
                        modifier = Modifier.size(30.dp)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    ) {
                        Text(
                            addon.name,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Version ${addon.version}",
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                        Text(
                            addon.description,
                            color = Color.Gray,
                            fontSize = 11.sp,
                            maxLines = 2
                        )
                    }

                    IconButton(
                        onClick = { onRemove(addon) }
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Remove add-on",
                            tint = Color(0xFFFF7777)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginsScreen(
    plugins: List<PluginInfo>,
    repositories: List<RepositoryInfo>,
    onAddPlugin: (String) -> Unit,
    onRemovePlugin: (PluginInfo) -> Unit,
    onAddRepository: (String) -> Unit,
    onRemoveRepository: (RepositoryInfo) -> Unit
) {
    var pluginUrl by remember { mutableStateOf("") }
    var repositoryUrl by remember { mutableStateOf("") }
    var showRepositories by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        Text(
            "Plugins & repositories",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !showRepositories,
                onClick = { showRepositories = false },
                label = { Text("Plugins") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = RED,
                    selectedLabelColor = Color.White
                )
            )

            FilterChip(
                selected = showRepositories,
                onClick = { showRepositories = true },
                label = { Text("Repositories") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = RED,
                    selectedLabelColor = Color.White
                )
            )
        }

        if (!showRepositories) {
            OutlinedTextField(
                value = pluginUrl,
                onValueChange = { pluginUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Plugin URL") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = RED
                )
            )

            Button(
                onClick = {
                    onAddPlugin(pluginUrl)
                    pluginUrl = ""
                },
                enabled = pluginUrl.startsWith("http"),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RED
                )
            ) {
                Text("Add plugin")
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(plugins, key = { it.id }) { plugin ->
                    ListEntry(
                        name = plugin.name,
                        url = plugin.url,
                        onRemove = { onRemovePlugin(plugin) }
                    )
                }
            }
        } else {
            OutlinedTextField(
                value = repositoryUrl,
                onValueChange = { repositoryUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Repository URL") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = RED
                )
            )

            Button(
                onClick = {
                    onAddRepository(repositoryUrl)
                    repositoryUrl = ""
                },
                enabled = repositoryUrl.startsWith("http"),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RED
                )
            ) {
                Text("Add repository")
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(repositories, key = { it.url }) { repository ->
                    ListEntry(
                        name = repository.name,
                        url = repository.url,
                        onRemove = {
                            onRemoveRepository(repository)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ListEntry(
    name: String,
    url: String,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CARD)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                name,
                color = Color.White,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                url,
                color = Color.LightGray,
                fontSize = 10.sp,
                maxLines = 2
            )
        }

        IconButton(onClick = onRemove) {
            Icon(
                Icons.Default.DeleteOutline,
                contentDescription = "Remove",
                tint = Color(0xFFFF7777)
            )
        }
    }
}

@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences(
            "reelnest_data",
            Context.MODE_PRIVATE
        )
    }

    var clientId by remember {
        mutableStateOf(
            preferences.getString("trakt_client_id", "") ?: ""
        )
    }

    var status by remember {
        mutableStateOf(
            "Trakt is not connected."
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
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
            "Trakt integration",
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Add your own Trakt API Client ID to prepare account authorization.",
            color = Color.LightGray,
            fontSize = 13.sp
        )

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Trakt Client ID") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RED,
                unfocusedBorderColor = Color.Gray
            )
        )

        Button(
            onClick = {
                preferences.edit()
                    .putString("trakt_client_id", clientId.trim())
                    .apply()

                status = "Client ID saved on this device."
            },
            enabled = clientId.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RED
            )
        ) {
            Text("Save Client ID")
        }

        OutlinedButton(
            onClick = {
                if (clientId.isBlank()) {
                    status = "Enter your Trakt Client ID first."
                } else {
                    val authUrl =
                        "https://api.trakt.tv/oauth/authorize" +
                            "?response_type=code" +
                            "&client_id=${encode(clientId.trim())}" +
                            "&redirect_uri=${encode("urn:ietf:wg:oauth:2.0:oob")}"

                    try {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(authUrl)
                            )
                        )

                        status = "Trakt authorization page opened. Full syncing still needs OAuth token setup."
                    } catch (_: Exception) {
                        status = "Could not open the Trakt authorization page."
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                Icons.Default.OpenInBrowser,
                contentDescription = null
            )
            Spacer(Modifier.width(6.dp))
            Text("Open Trakt authorization")
        }

        Text(
            status,
            color = Color(0xFFFFC857),
            fontSize = 12.sp
        )

        Spacer(Modifier.height(18.dp))

        Text(
            "Account syncing is not active yet. ReelNest still needs the Trakt OAuth authorization-code and token-exchange steps before it can sync watch history, progress, ratings, or lists.",
            color = Color.LightGray,
            fontSize = 12.sp
        )

        Spacer(Modifier.height(24.dp))

        Text(
            "About ReelNest",
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "ReelNest • Version 1.7.0",
            color = Color.LightGray,
            fontSize = 13.sp
        )

        Text(
            "Discover movies and series, manage your library, install compatible add-ons, and play available streams.",
            color = Color.LightGray,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun PlayerScreen(
    stream: StreamSource,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    val exoPlayer = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(stream.url))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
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

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stream.title,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )

                Text(
                    "Source: ${stream.name}",
                    color = Color.LightGray,
                    fontSize = 11.sp
                )
            }
        }

        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    player = exoPlayer
                    useController = true
                    setShowSubtitleButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )

        Text(
            "Audio and subtitle options depend on the selected stream.",
            color = Color.LightGray,
            fontSize = 11.sp,
            modifier = Modifier.padding(12.dp)
        )
    }
}
