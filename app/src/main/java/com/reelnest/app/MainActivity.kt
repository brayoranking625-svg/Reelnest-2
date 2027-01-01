package com.reelnest.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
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
private const val CINEMETA_BASE = "https://v3-cinemeta.strem.io"
private const val CACHE_DURATION = 5 * 60 * 1000L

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

data class NextPlayback(
    val item: CatalogItem,
    val stream: StreamInfo,
    val season: Int = 1,
    val episode: Int = 1
)

private object ReelNestCache {
    private data class Entry(
        val value: JSONObject,
        val savedAt: Long
    )

    private val values = ConcurrentHashMap<String, Entry>()

    fun get(key: String): JSONObject? {
        val entry = values[key] ?: return null
        if (System.currentTimeMillis() - entry.savedAt > CACHE_DURATION) {
            values.remove(key)
            return null
        }
        return JSONObject(entry.value.toString())
    }

    fun put(key: String, value: JSONObject) {
        values[key] = Entry(
            JSONObject(value.toString()),
            System.currentTimeMillis()
        )
    }
}

private fun preferences(context: Context) =
    context.getSharedPreferences("reelnest_data", Context.MODE_PRIVATE)

private fun encodeText(value: String): String =
    URLEncoder.encode(value, "UTF-8")

private fun tmdbAddress(path: String, extra: String = ""): String {
    val key = BuildConfig.TMDB_API_KEY.trim()
    if (key.isBlank()) {
        throw Exception("TMDB API key is missing. Check your GitHub Actions secret.")
    }
    return "$TMDB_BASE$path?api_key=$key&language=en-US$extra"
}

private suspend fun requestJson(
    address: String,
    useCache: Boolean = true
): JSONObject = withContext(Dispatchers.IO) {
    if (useCache) {
        ReelNestCache.get(address)?.let { return@withContext it }
    }

    val connection = URL(address).openConnection() as HttpURLConnection
    connection.connectTimeout = 12000
    connection.readTimeout = 18000
    connection.setRequestProperty("User-Agent", "ReelNest Android")

    try {
        val code = connection.responseCode
        if (code !in 200..299) {
            throw Exception("Server returned HTTP $code")
        }

        val result = JSONObject(
            connection.inputStream.bufferedReader().use { it.readText() }
        )

        if (useCache) ReelNestCache.put(address, result)
        result
    } finally {
        connection.disconnect()
    }
}

private fun parseItem(json: JSONObject, type: String): CatalogItem {
    val poster = json.optString("poster_path")
    val backdrop = json.optString("backdrop_path")
    val date = json.optString(
        if (type == "movie") "release_date" else "first_air_date"
    )

    val genres = mutableListOf<String>()
    val genreArray = json.optJSONArray("genres") ?: JSONArray()

    for (i in 0 until genreArray.length()) {
        genreArray.optJSONObject(i)?.optString("name")
            ?.takeIf { it.isNotBlank() }
            ?.let { genres.add(it) }
    }

    val score = json.optDouble("vote_average", 0.0)

    return CatalogItem(
        id = json.optInt("id").toString(),
        type = type,
        name = json.optString(
            if (type == "movie") "title" else "name",
            "Untitled"
        ),
        year = date.take(4),
        poster = if (poster.isBlank() || poster == "null") "" else IMAGE_BASE + poster,
        backdrop = if (backdrop.isBlank() || backdrop == "null") "" else BACKDROP_BASE + backdrop,
        overview = json.optString("overview"),
        rating = if (score > 0) String.format("%.1f", score) else "",
        genres = genres,
        imdbId = json.optString("imdb_id")
    )
}

private suspend fun loadCatalog(
    path: String,
    type: String
): List<CatalogItem> {
    val array = requestJson(tmdbAddress(path))
        .optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        array.optJSONObject(index)?.let { parseItem(it, type) }
    }
}

private suspend fun loadTrending(): List<CatalogItem> {
    val array = requestJson(tmdbAddress("/trending/all/week"))
        .optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null
        when (obj.optString("media_type")) {
            "movie" -> parseItem(obj, "movie")
            "tv" -> parseItem(obj, "series")
            else -> null
        }
    }
}

private suspend fun searchCatalog(
    query: String,
    year: String
): List<CatalogItem> {
    if (query.isBlank()) return emptyList()

    val array = requestJson(
        tmdbAddress("/search/multi", "&query=${encodeText(query)}")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null
        when (obj.optString("media_type")) {
            "movie" -> parseItem(obj, "movie")
            "tv" -> parseItem(obj, "series")
            else -> null
        }
    }.filter { year.isBlank() || it.year == year }
}

/*
 * Cinemeta metadata lookup.
 * TMDB remains the main catalogue. Cinemeta is used as an additional
 * metadata source when an IMDb ID is available.
 */
private suspend fun loadCinemetaMetadata(
    item: CatalogItem
): JSONObject? = withContext(Dispatchers.IO) {
    if (item.imdbId.isBlank()) return@withContext null

    val mediaType = if (item.type == "series") "series" else "movie"
    val address = "$CINEMETA_BASE/meta/$mediaType/${encodeText(item.imdbId)}.json"

    try {
        val response = requestJson(address, useCache = true)
        response.optJSONObject("meta")
    } catch (_: Exception) {
        null
    }
}

private suspend fun enrichWithCinemeta(
    item: CatalogItem
): CatalogItem {
    val meta = loadCinemetaMetadata(item) ?: return item

    val cast = mutableListOf<Pair<String, String>>()
    val castArray = meta.optJSONArray("cast") ?: JSONArray()

    for (index in 0 until minOf(castArray.length(), 12)) {
        val person = castArray.optString(index)
        if (person.isNotBlank()) cast.add(person to "")
    }

    val genres = mutableListOf<String>()
    val genreArray = meta.optJSONArray("genres") ?: JSONArray()

    for (index in 0 until genreArray.length()) {
        val genre = genreArray.optString(index)
        if (genre.isNotBlank()) genres.add(genre)
    }

    return item.copy(
        name = meta.optString("name").ifBlank { item.name },
        year = meta.optString("year").ifBlank { item.year },
        poster = meta.optString("poster").ifBlank { item.poster },
        backdrop = meta.optString("background").ifBlank { item.backdrop },
        overview = meta.optString("description").ifBlank { item.overview },
        rating = meta.optString("imdbRating").ifBlank { item.rating },
        genres = if (genres.isNotEmpty()) genres else item.genres,
        cast = if (cast.isNotEmpty()) cast else item.cast,
        trailer = meta.optString("trailer").ifBlank { item.trailer }
    )
}

private suspend fun loadDetails(item: CatalogItem): CatalogItem {
    val category = if (item.type == "series") "tv" else "movie"

    val json = requestJson(
        tmdbAddress(
            "/$category/${item.id}",
            "&append_to_response=credits,videos"
        )
    )

    val parsed = parseItem(json, item.type)
    val cast = mutableListOf<Pair<String, String>>()
    val castArray = json.optJSONObject("credits")
        ?.optJSONArray("cast") ?: JSONArray()

    for (index in 0 until minOf(castArray.length(), 12)) {
        val person = castArray.optJSONObject(index) ?: continue
        cast.add(
            person.optString("name") to person.optString("character")
        )
    }

    val videos = json.optJSONObject("videos")
        ?.optJSONArray("results") ?: JSONArray()

    var trailer = ""
    for (index in 0 until videos.length()) {
        val video = videos.optJSONObject(index) ?: continue
        if (video.optString("site") == "YouTube" &&
            video.optString("type") == "Trailer"
        ) {
            trailer = "https://www.youtube.com/watch?v=${video.optString("key")}"
            break
        }
    }

    val imdb = if (item.type == "movie") {
        json.optString("imdb_id")
    } else {
        try {
            requestJson(tmdbAddress("/tv/${item.id}/external_ids"))
                .optString("imdb_id")
        } catch (_: Exception) {
            ""
        }
    }

    val detailed = parsed.copy(
        cast = cast,
        trailer = trailer,
        imdbId = imdb
    )

    return enrichWithCinemeta(detailed)
}

private suspend fun loadSeasons(item: CatalogItem): List<SeasonInfo> {
    if (item.type != "series") return emptyList()

    val array = requestJson(tmdbAddress("/tv/${item.id}"))
        .optJSONArray("seasons") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        val season = array.optJSONObject(index)
            ?: return@mapNotNull null

        val number = season.optInt("season_number", -1)
        if (number <= 0) null else SeasonInfo(
            number,
            season.optString("name", "Season $number"),
            season.optInt("episode_count")
        )
    }
}

private suspend fun loadEpisodes(
    item: CatalogItem,
    seasonNumber: Int
): List<EpisodeInfo> {
    val array = requestJson(
        tmdbAddress("/tv/${item.id}/season/$seasonNumber")
    ).optJSONArray("episodes") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        val episode = array.optJSONObject(index)
            ?: return@mapNotNull null

        val still = episode.optString("still_path")
        val rating = episode.optDouble("vote_average", 0.0)

        EpisodeInfo(
            episode.optInt("episode_number"),
            episode.optString("name", "Episode ${index + 1}"),
            episode.optString("overview"),
            if (still.isBlank() || still == "null") "" else IMAGE_BASE + still,
            if (rating > 0) String.format("%.1f", rating) else ""
        )
    }
}

private suspend fun loadRecommendations(
    item: CatalogItem
): List<CatalogItem> {
    val category = if (item.type == "series") "tv" else "movie"

    val array = requestJson(
        tmdbAddress("/$category/${item.id}/recommendations")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { index ->
        array.optJSONObject(index)?.let {
            parseItem(it, item.type)
        }
    }.filter { it.id != item.id }
}
private fun saveCatalogList(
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
        obj.put("backdrop", item.backdrop)
        obj.put("overview", item.overview)
        obj.put("rating", item.rating)
        obj.put("trailer", item.trailer)
        obj.put("imdbId", item.imdbId)
        array.put(obj)
    }

    preferences(context).edit()
        .putString(key, array.toString())
        .apply()
}

private fun readCatalogList(
    context: Context,
    key: String
): List<CatalogItem> {
    val raw = preferences(context).getString(key, null)
        ?: return emptyList()

    return try {
        val array = JSONArray(raw)

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            CatalogItem(
                id = obj.optString("id"),
                type = obj.optString("type"),
                name = obj.optString("name"),
                year = obj.optString("year"),
                poster = obj.optString("poster"),
                backdrop = obj.optString("backdrop"),
                overview = obj.optString("overview"),
                rating = obj.optString("rating"),
                trailer = obj.optString("trailer"),
                imdbId = obj.optString("imdbId")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveAddons(
    context: Context,
    addons: List<AddonInfo>
) {
    val array = JSONArray()

    addons.forEach { addon ->
        val obj = JSONObject()
        obj.put("id", addon.id)
        obj.put("name", addon.name)
        obj.put("version", addon.version)
        obj.put("description", addon.description)
        obj.put("url", addon.url)
        array.put(obj)
    }

    preferences(context).edit()
        .putString("installed_addons", array.toString())
        .apply()
}

private fun loadAddons(context: Context): List<AddonInfo> {
    val raw = preferences(context)
        .getString("installed_addons", null)
        ?: return emptyList()

    return try {
        val array = JSONArray(raw)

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

private suspend fun installAddon(
    context: Context,
    manifestUrl: String
): AddonInfo = withContext(Dispatchers.IO) {
    val cleanUrl = manifestUrl.trim().removeSuffix("/")

    require(
        cleanUrl.startsWith("https://") ||
            cleanUrl.startsWith("http://")
    ) {
        "Enter a valid add-on manifest URL."
    }

    val manifest = requestJson(cleanUrl, useCache = false)

    val addonId = manifest.optString("id").ifBlank {
        throw Exception("This manifest has no add-on ID.")
    }

    val addonName = manifest.optString("name").ifBlank {
        "Unnamed add-on"
    }

    val addon = AddonInfo(
        id = addonId,
        name = addonName,
        version = manifest.optString("version", "Unknown"),
        description = manifest.optString("description", ""),
        url = cleanUrl
    )

    val existing = loadAddons(context)
        .filterNot { it.id == addon.id }

    saveAddons(context, existing + addon)
    addon
}

private suspend fun findStreams(
    addons: List<AddonInfo>,
    item: CatalogItem,
    seasonNumber: Int = 1,
    episodeNumber: Int = 1
): List<StreamInfo> = withContext(Dispatchers.IO) {

    val detailedItem = if (item.imdbId.isBlank()) {
        try {
            loadDetails(item)
        } catch (_: Exception) {
            item
        }
    } else {
        item
    }

    val imdbId = detailedItem.imdbId
    if (imdbId.isBlank()) return@withContext emptyList()

    val streamPath = if (item.type == "series") {
        "/stream/series/${encodeText("$imdbId:$seasonNumber:$episodeNumber")}.json"
    } else {
        "/stream/movie/${encodeText(imdbId)}.json"
    }

    val results = mutableListOf<StreamInfo>()

    for (addon in addons) {
        try {
            val base = addon.url.trim().removeSuffix("/")
            val response = requestJson(
                base + streamPath,
                useCache = false
            )

            val streams = response.optJSONArray("streams")
                ?: JSONArray()

            for (index in 0 until streams.length()) {
                val stream = streams.optJSONObject(index)
                    ?: continue

                // Only direct HTTP/HTTPS streams can be opened by
                // the current Media3 player implementation.
                val streamUrl = stream.optString("url").trim()
                val uri = Uri.parse(streamUrl)

                if ((uri.scheme == "https" || uri.scheme == "http") &&
                    uri.host != null
                ) {
                    val title = stream.optString("title")
                        .ifBlank {
                            stream.optString("name")
                        }
                        .ifBlank {
                            "Stream ${results.size + 1}"
                        }

                    results.add(
                        StreamInfo(
                            addon = addon.name,
                            title = title,
                            url = streamUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Continue checking other installed add-ons.
        }
    }

    results.distinctBy { it.url }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor =
            android.graphics.Color.BLACK

        window.navigationBarColor =
            android.graphics.Color.BLACK

        setContent {
            ReelNestApp()
        }
    }
}

@Composable
private fun CinematicIntro(
    onFinished: () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    val infinite = rememberInfiniteTransition(label = "logoGlow")

    val animatedGlow by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                1100,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow"
    )

    LaunchedEffect(Unit) {
        visible = true

        try {
            val tone = ToneGenerator(
                AudioManager.STREAM_MUSIC,
                65
            )
            tone.startTone(
                ToneGenerator.TONE_PROP_ACK,
                220
            )
            delay(260)
            tone.startTone(
                ToneGenerator.TONE_PROP_BEEP,
                180
            )
            delay(350)
            tone.release()
        } catch (_: Exception) {
        }

        delay(2100)
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(800)) +
                scaleIn(
                    initialScale = 0.65f,
                    animationSpec = tween(
                        900,
                        easing = EaseOutBack
                    )
                )
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "R",
                    fontSize = 150.sp,
                    fontWeight = FontWeight.Black,
                    color = RN_RED.copy(alpha = animatedGlow),
                    modifier = Modifier
                        .blur(35.dp)
                        .scale(1.15f)
                )

                Text(
                    text = "R",
                    fontSize = 132.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "REELNEST",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 7.sp
            )

            Spacer(Modifier.height(10.dp))

            Text(
                "YOUR WORLD OF ENTERTAINMENT",
                color = Color.LightGray,
                fontSize = 10.sp,
                letterSpacing = 2.sp
            )
        }
    }
}
private data class ReelTheme(
    val name: String,
    val background: Color,
    val card: Color,
    val accent: Color
)

private val reelThemes = listOf(
    ReelTheme(
        "AMOLED Black",
        Color.Black,
        Color(0xFF171717),
        Color(0xFF00C853)
    ),
    ReelTheme(
        "Charcoal Dark",
        Color(0xFF101014),
        Color(0xFF24242D),
        RN_RED
    ),
    ReelTheme(
        "Light",
        Color(0xFFF3F3F3),
        Color(0xFFFFFFFF),
        Color(0xFF1565C0)
    )
)

private val accentOptions = listOf(
    "Green" to Color(0xFF00C853),
    "Black" to Color(0xFF212121),
    "Blue" to Color(0xFF1976D2),
    "Yellow" to Color(0xFFFFC107),
    "Brown" to Color(0xFF795548),
    "Red" to Color(0xFFE50935)
)

@Composable
private fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { preferences(context) }

    var introFinished by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("Home") }
    val navigationHistory = remember { mutableStateListOf<String>() }

    var showExitDialog by remember { mutableStateOf(false) }

    var themeName by remember {
        mutableStateOf(
            prefs.getString("theme_name", "Charcoal Dark")
                ?: "Charcoal Dark"
        )
    }

    var accentName by remember {
        mutableStateOf(
            prefs.getString("accent_name", "Red") ?: "Red"
        )
    }

    val selectedTheme = reelThemes.firstOrNull {
        it.name == themeName
    } ?: reelThemes[1]

    val selectedAccent = accentOptions.firstOrNull {
        it.first == accentName
    }?.second ?: selectedTheme.accent

    val appBackground = selectedTheme.background
    val appCard = selectedTheme.card

    var addons by remember {
        mutableStateOf(loadAddons(context))
    }

    var myList by remember {
        mutableStateOf(readCatalogList(context, "my_list"))
    }

    var watchHistory by remember {
        mutableStateOf(readCatalogList(context, "watch_history"))
    }

    var autoplayEnabled by remember {
        mutableStateOf(
            prefs.getBoolean("autoplay_enabled", true)
        )
    }

    var subtitleColorName by remember {
        mutableStateOf(
            prefs.getString("subtitle_color", "White") ?: "White"
        )
    }

    var subtitleBackgroundName by remember {
        mutableStateOf(
            prefs.getString("subtitle_background", "Semi-transparent")
                ?: "Semi-transparent"
        )
    }

    var subtitleSizeName by remember {
        mutableStateOf(
            prefs.getString("subtitle_size", "Medium") ?: "Medium"
        )
    }

    var subtitleBold by remember {
        mutableStateOf(
            prefs.getBoolean("subtitle_bold", false)
        )
    }

    var subtitlePositionName by remember {
        mutableStateOf(
            prefs.getString("subtitle_position", "Bottom") ?: "Bottom"
        )
    }

    var playingItem by remember {
        mutableStateOf<CatalogItem?>(null)
    }

    var selectedStream by remember {
        mutableStateOf<StreamInfo?>(null)
    }

    var playingSeason by remember {
        mutableIntStateOf(1)
    }

    var playingEpisode by remember {
        mutableIntStateOf(1)
    }

    var nextPlayback by remember {
        mutableStateOf<NextPlayback?>(null)
    }

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var detailItem by remember { mutableStateOf<CatalogItem?>(null) }

    fun navigate(destination: String) {
        if (destination == selected) return

        navigationHistory.add(selected)
        selected = destination
        status = ""
    }

    fun goBack() {
        if (selected == "Home") {
            showExitDialog = true
            return
        }

        if (navigationHistory.isNotEmpty()) {
            selected = navigationHistory.removeAt(
                navigationHistory.lastIndex
            )
        } else {
            selected = "Home"
        }

        status = ""
    }

    BackHandler(
        enabled = introFinished && selected != "Player"
    ) {
        goBack()
    }

    BackHandler(
        enabled = introFinished && selected == "Player"
    ) {
        goBack()
        nextPlayback = null
    }

    fun updateHistory(item: CatalogItem) {
        watchHistory = (
            listOf(item) + watchHistory.filterNot {
                it.id == item.id && it.type == item.type
            }
        ).take(50)

        saveCatalogList(
            context,
            "watch_history",
            watchHistory
        )
    }

    fun toggleList(item: CatalogItem) {
        myList = if (
            myList.any {
                it.id == item.id && it.type == item.type
            }
        ) {
            myList.filterNot {
                it.id == item.id && it.type == item.type
            }
        } else {
            myList + item
        }

        saveCatalogList(context, "my_list", myList)
    }

    fun startPlayback(
        item: CatalogItem,
        season: Int = 1,
        episode: Int = 1
    ) {
        if (busy) return

        scope.launch {
            busy = true
            status = "Finding playable streams…"
            nextPlayback = null

            try {
                val detailed = loadDetails(item)
                val streams = findStreams(
                    addons,
                    detailed,
                    season,
                    episode
                )

                if (streams.isEmpty()) {
                    status = "No playable direct stream found. Check your installed add-ons."
                } else {
                    playingItem = detailed
                    selectedStream = streams.first()
                    playingSeason = season
                    playingEpisode = episode
                    updateHistory(detailed)
                    navigate("Player")
                }
            } catch (error: Exception) {
                status = error.message
                    ?: "Could not find a playable stream."
            } finally {
                busy = false
            }
        }
    }

    suspend fun findNextPlayback(
        item: CatalogItem,
        season: Int,
        episode: Int
    ): NextPlayback? {
        if (item.type == "series") {
            val seasons = loadSeasons(item).sortedBy { it.number }

            val currentSeasonIndex = seasons.indexOfFirst {
                it.number == season
            }

            if (currentSeasonIndex >= 0) {
                val currentEpisodes = loadEpisodes(item, season)

                val nextEpisode = currentEpisodes.firstOrNull {
                    it.number > episode
                }

                if (nextEpisode != null) {
                    val streams = findStreams(
                        addons,
                        item,
                        season,
                        nextEpisode.number
                    )

                    if (streams.isNotEmpty()) {
                        return NextPlayback(
                            item,
                            streams.first(),
                            season,
                            nextEpisode.number
                        )
                    }
                }

                for (
                    index in currentSeasonIndex + 1 until seasons.size
                ) {
                    val nextSeason = seasons[index]
                    val episodes = loadEpisodes(
                        item,
                        nextSeason.number
                    )

                    for (candidate in episodes) {
                        val streams = findStreams(
                            addons,
                            item,
                            nextSeason.number,
                            candidate.number
                        )

                        if (streams.isNotEmpty()) {
                            return NextPlayback(
                                item,
                                streams.first(),
                                nextSeason.number,
                                candidate.number
                            )
                        }
                    }
                }
            }
        } else {
            val recommendations = loadRecommendations(item)

            for (candidate in recommendations.take(8)) {
                val detailed = try {
                    loadDetails(candidate)
                } catch (_: Exception) {
                    candidate
                }

                val streams = findStreams(addons, detailed)

                if (streams.isNotEmpty()) {
                    return NextPlayback(
                        detailed,
                        streams.first()
                    )
                }
            }
        }

        return null
    }

    fun playNext() {
        val next = nextPlayback ?: return

        playingItem = next.item
        selectedStream = next.stream
        playingSeason = next.season
        playingEpisode = next.episode

        updateHistory(next.item)
        nextPlayback = null

        // Keep player in the navigation stack.
        selected = "Player"
    }

    fun handlePlaybackEnded() {
        val item = playingItem ?: return
        if (busy) return

        scope.launch {
            busy = true
            status = "Checking what plays next…"

            try {
                nextPlayback = findNextPlayback(
                    item,
                    playingSeason,
                    playingEpisode
                )

                status = if (nextPlayback != null) {
                    "Next playable title found."
                } else {
                    "No playable next title was found."
                }
            } catch (_: Exception) {
                nextPlayback = null
                status = "Couldn't find the next playable title."
            } finally {
                busy = false
            }
        }
    }

    if (!introFinished) {
        CinematicIntro {
            introFinished = true
        }
        return
    }

    MaterialTheme(
        colorScheme = if (themeName == "Light") {
            lightColorScheme(
                primary = selectedAccent,
                background = appBackground,
                surface = appCard
            )
        } else {
            darkColorScheme(
                primary = selectedAccent,
                background = appBackground,
                surface = appCard
            )
        }
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = appBackground
        ) {
            when (selected) {
                "Search" -> SearchPage(
                    onBack = { goBack() },
                    onItemClick = {
                        detailItem = it
                        navigate("Detail")
                    }
                )

                "Player" -> {
                    val item = playingItem
                    val stream = selectedStream

                    if (item != null && stream != null) {
                        PlayerPage(
                            item = item,
                            stream = stream,
                            season = playingSeason,
                            episode = playingEpisode,
                            nextPlayback = nextPlayback,
                            autoplayEnabled = autoplayEnabled,
                            busy = busy,
                            subtitleColorName = subtitleColorName,
                            subtitleBackgroundName = subtitleBackgroundName,
                            subtitleSizeName = subtitleSizeName,
                            subtitleBold = subtitleBold,
                            subtitlePositionName = subtitlePositionName,
                            onPlaybackEnded = {
                                handlePlaybackEnded()
                            },
                            onPlayNext = { playNext() },
                            onCancelNext = {
                                nextPlayback = null
                            },
                            onAutoplayChange = {
                                autoplayEnabled = it
                                prefs.edit()
                                    .putBoolean("autoplay_enabled", it)
                                    .apply()
                            },
                            onBack = { goBack() }
                        )
                    }
                }

                "Detail" -> {
                    detailItem?.let { item ->
                        DetailPage(
                            item = item,
                            isSaved = myList.any {
                                it.id == item.id && it.type == item.type
                            },
                            busy = busy,
                            status = status,
                            onBack = { goBack() },
                            onToggleSaved = {
                                toggleList(item)
                            },
                            onPlay = { season, episode ->
                                startPlayback(item, season, episode)
                            }
                        )
                    }
                }

                "My List" -> LibraryPage(
                    title = "My List",
                    items = myList,
                    onBack = { goBack() },
                    onItemClick = {
                        detailItem = it
                        navigate("Detail")
                    },
                    onRemove = { toggleList(it) }
                )

                "History" -> LibraryPage(
                    title = "Watch History",
                    items = watchHistory,
                    onBack = { goBack() },
                    onItemClick = {
                        detailItem = it
                        navigate("Detail")
                    },
                    onRemove = {
                        watchHistory = watchHistory.filterNot { entry ->
                            entry.id == it.id && entry.type == it.type
                        }
                        saveCatalogList(
                            context,
                            "watch_history",
                            watchHistory
                        )
                    }
                )

                "Add-ons" -> AddonsPage(
                    addons = addons,
                    busy = busy,
                    status = status,
                    onBack = { goBack() },
                    onInstall = { url ->
                        scope.launch {
                            busy = true
                            status = "Installing add-on…"

                            try {
                                val addon = installAddon(context, url)
                                addons = loadAddons(context)
                                status = "${addon.name} installed successfully."
                            } catch (error: Exception) {
                                status = error.message
                                    ?: "Add-on installation failed."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    onRemove = { addon ->
                        addons = addons.filterNot {
                            it.id == addon.id
                        }
                        saveAddons(context, addons)
                        status = "${addon.name} removed."
                    }
                )

                "Plugins" -> SimpleLinksPage(
                    title = "Plugins & Repositories",
                    subtitle = "Manage your entertainment sources through compatible add-ons.",
                    onBack = { goBack() },
                    actionText = "Manage Add-ons",
                    onAction = { navigate("Add-ons") }
                )

                "Settings" -> SettingsPage(
                    autoplayEnabled = autoplayEnabled,
                    onAutoplayChange = {
                        autoplayEnabled = it
                        prefs.edit()
                            .putBoolean("autoplay_enabled", it)
                            .apply()
                    },
                    themeName = themeName,
                    accentName = accentName,
                    onThemeChange = {
                        themeName = it
                        prefs.edit()
                            .putString("theme_name", it)
                            .apply()
                    },
                    onAccentChange = {
                        accentName = it
                        prefs.edit()
                            .putString("accent_name", it)
                            .apply()
                    },
                    subtitleColorName = subtitleColorName,
                    subtitleBackgroundName = subtitleBackgroundName,
                    subtitleSizeName = subtitleSizeName,
                    subtitleBold = subtitleBold,
                    subtitlePositionName = subtitlePositionName,
                    onSubtitleColorChange = {
                        subtitleColorName = it
                        prefs.edit().putString("subtitle_color", it).apply()
                    },
                    onSubtitleBackgroundChange = {
                        subtitleBackgroundName = it
                        prefs.edit().putString("subtitle_background", it).apply()
                    },
                    onSubtitleSizeChange = {
                        subtitleSizeName = it
                        prefs.edit().putString("subtitle_size", it).apply()
                    },
                    onSubtitleBoldChange = {
                        subtitleBold = it
                        prefs.edit().putBoolean("subtitle_bold", it).apply()
                    },
                    onSubtitlePositionChange = {
                        subtitlePositionName = it
                        prefs.edit().putString("subtitle_position", it).apply()
                    },
                    onBack = { goBack() },
                    onHistory = { navigate("History") }
                )

                else -> HomePage(
                    onItemClick = {
                        detailItem = it
                        navigate("Detail")
                    },
                    onNavigate = { navigate(it) },
                    status = status
                )
            }
        }

        if (showExitDialog) {
            AlertDialog(
                onDismissRequest = {
                    showExitDialog = false
                },
                title = {
                    Text("Exit ReelNest?")
                },
                text = {
                    Text("Are you sure you want to exit ReelNest?")
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showExitDialog = false
                            (context as? ComponentActivity)?.finish()
                        }
                    ) {
                        Text("Exit")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showExitDialog = false
                        }
                    ) {
                        Text("Stay")
                    }
                }
            )
        }
    }
}
@Composable
private fun HomePage(
    onItemClick: (CatalogItem) -> Unit,
    onNavigate: (String) -> Unit,
    status: String
) {
    val scope = rememberCoroutineScope()

    var trending by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }
    var movies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }
    var series by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }
    var popular by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var section by remember { mutableStateOf("Home") }

    LaunchedEffect(Unit) {
        loading = true
        error = ""

        try {
            coroutineScope {
                val trendingTask = async { loadTrending() }
                val movieTask = async {
                    loadCatalog("/movie/popular", "movie")
                }
                val seriesTask = async {
                    loadCatalog("/tv/popular", "series")
                }
                val popularTask = async {
                    loadCatalog("/movie/top_rated", "movie")
                }

                trending = trendingTask.await()
                movies = movieTask.await()
                series = seriesTask.await()
                popular = popularTask.await()
            }
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load the catalogue."
        } finally {
            loading = false
        }
    }

    val featured = trending.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "REEL",
                color = Color.White,
                fontSize = 23.sp,
                fontWeight = FontWeight.Black
            )
            Text(
                "NEST",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 23.sp,
                fontWeight = FontWeight.Black
            )

            Spacer(Modifier.weight(1f))

            IconButton(onClick = { onNavigate("Search") }) {
                Icon(
                    Icons.Default.Search,
                    "Search",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            IconButton(onClick = { onNavigate("Settings") }) {
                Icon(
                    Icons.Default.Settings,
                    "Settings",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            listOf("Home", "Discover", "Movies", "Series").forEach { tab ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        tab,
                        color = if (section == tab) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onBackground.copy(
                                alpha = 0.7f
                            )
                        },
                        fontWeight = if (section == tab) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Normal
                        },
                        modifier = Modifier
                            .clickable {
                                section = tab
                            }
                            .padding(vertical = 9.dp)
                    )

                    AnimatedVisibility(
                        visible = section == tab,
                        enter = fadeIn(tween(180)) +
                            expandHorizontally(tween(180)),
                        exit = fadeOut(tween(120)) +
                            shrinkHorizontally(tween(120))
                    ) {
                        Box(
                            Modifier
                                .width(24.dp)
                                .height(3.dp)
                                .background(
                                    MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(4.dp)
                                )
                        )
                    }
                }
            }
        }

        if (status.isNotBlank()) {
            Text(
                status,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        Box(
            modifier = Modifier.weight(1f)
        ) {
            when {
                loading -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Loading ReelNest…",
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }

                error.isNotBlank() && trending.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            error,
                            color = MaterialTheme.colorScheme.onBackground
                        )

                        Spacer(Modifier.height(15.dp))

                        Button(
                            onClick = {
                                scope.launch {
                                    loading = true
                                    error = ""

                                    try {
                                        trending = loadTrending()
                                        movies = loadCatalog(
                                            "/movie/popular",
                                            "movie"
                                        )
                                        series = loadCatalog(
                                            "/tv/popular",
                                            "series"
                                        )
                                        popular = loadCatalog(
                                            "/movie/top_rated",
                                            "movie"
                                        )
                                    } catch (e: Exception) {
                                        error = e.message
                                            ?: "Loading failed."
                                    } finally {
                                        loading = false
                                    }
                                }
                            }
                        ) {
                            Text("Try Again")
                        }
                    }
                }

                else -> {
                    AnimatedContent(
                        targetState = section,
                        transitionSpec = {
                            fadeIn(tween(250)) togetherWith
                                fadeOut(tween(150))
                        },
                        label = "discoverTransition"
                    ) { activeSection ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (
                                activeSection == "Home" ||
                                activeSection == "Discover"
                            ) {
                                featured?.let { item ->
                                    var heroVisible by remember {
                                        mutableStateOf(false)
                                    }

                                    LaunchedEffect(item.id) {
                                        heroVisible = false
                                        delay(80)
                                        heroVisible = true
                                    }

                                    AnimatedVisibility(
                                        visible = heroVisible,
                                        enter = fadeIn(tween(650)) +
                                            slideInVertically(
                                                initialOffsetY = { it / 8 },
                                                animationSpec = tween(650)
                                            )
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(390.dp)
                                        ) {
                                            AsyncImage(
                                                model = item.backdrop
                                                    .ifBlank { item.poster },
                                                contentDescription = item.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            Box(
                                                Modifier
                                                    .fillMaxSize()
                                                    .background(
                                                        Brush.verticalGradient(
                                                            listOf(
                                                                Color.Transparent,
                                                                Color.Black.copy(
                                                                    alpha = 0.55f
                                                                ),
                                                                Color.Black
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
                                                    "FEATURED",
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.Bold,
                                                    letterSpacing = 2.sp
                                                )

                                                Text(
                                                    item.name,
                                                    color = Color.White,
                                                    fontSize = 29.sp,
                                                    fontWeight = FontWeight.Bold
                                                )

                                                Text(
                                                    item.overview,
                                                    color = Color.LightGray,
                                                    maxLines = 3
                                                )

                                                Spacer(Modifier.height(12.dp))

                                                Button(
                                                    onClick = {
                                                        onItemClick(item)
                                                    }
                                                ) {
                                                    Icon(
                                                        Icons.Default.PlayArrow,
                                                        null
                                                    )
                                                    Text(" Explore")
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            when (activeSection) {
                                "Movies" -> PosterRow(
                                    "Popular Movies",
                                    movies,
                                    onItemClick
                                )

                                "Series" -> PosterRow(
                                    "Popular Series",
                                    series,
                                    onItemClick
                                )

                                "Discover" -> {
                                    PosterRow(
                                        "Trending Now",
                                        trending,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Popular Movies",
                                        movies,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Popular Series",
                                        series,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Top Rated",
                                        popular,
                                        onItemClick
                                    )
                                }

                                else -> {
                                    PosterRow(
                                        "Trending Now",
                                        trending,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Popular Movies",
                                        movies,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Popular Series",
                                        series,
                                        onItemClick
                                    )
                                    PosterRow(
                                        "Top Rated Movies",
                                        popular,
                                        onItemClick
                                    )
                                }
                            }

                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
            }
        }

        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            val destinations = listOf(
                "Home" to Icons.Default.Home,
                "Search" to Icons.Default.Search,
                "My List" to Icons.Default.Bookmark,
                "Add-ons" to Icons.Default.Extension,
                "Plugins" to Icons.Default.Settings
            )

            destinations.forEach { (name, icon) ->
                NavigationBarItem(
                    selected = false,
                    onClick = { onNavigate(name) },
                    icon = { Icon(icon, null) },
                    label = {
                        Text(name, fontSize = 10.sp)
                    },
                    colors = NavigationBarItemDefaults.colors(
                        unselectedIconColor = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.7f
                        ),
                        unselectedTextColor = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = 0.7f
                        ),
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primary.copy(
                            alpha = 0.15f
                        )
                    )
                )
            }
        }
    }
}

@Composable
private fun PosterRow(
    title: String,
    items: List<CatalogItem>,
    onItemClick: (CatalogItem) -> Unit
) {
    if (items.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp)
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp)
        )

        Spacer(Modifier.height(12.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                items = items,
                key = { "${it.type}_${it.id}" }
            ) { item ->
                var visible by remember {
                    mutableStateOf(false)
                }

                LaunchedEffect(item.id) {
                    delay(35)
                    visible = true
                }

                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(350)) +
                        slideInHorizontally(
                            initialOffsetX = { it / 5 },
                            animationSpec = tween(350)
                        )
                ) {
                    var pressed by remember {
                        mutableFloatStateOf(1f)
                    }

                    val scale by animateFloatAsState(
                        targetValue = pressed,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy
                        ),
                        label = "posterScale"
                    )

                    Column(
                        modifier = Modifier
                            .width(125.dp)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                            .clickable {
                                onItemClick(item)
                            }
                    ) {
                        AsyncImage(
                            model = item.poster,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surface)
                        )

                        Spacer(Modifier.height(7.dp))

                        Text(
                            item.name,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            fontSize = 13.sp
                        )

                        Text(
                            item.year,
                            color = MaterialTheme.colorScheme.onBackground.copy(
                                alpha = 0.65f
                            ),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchPage(
    onBack: () -> Unit,
    onItemClick: (CatalogItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var results by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                "Search ReelNest",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text("Search movies and series")
            },
            leadingIcon = {
                Icon(Icons.Default.Search, null)
            },
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = year,
            onValueChange = {
                year = it.filter(Char::isDigit).take(4)
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text("Release year (optional)")
            },
            singleLine = true
        )

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                scope.launch {
                    loading = true
                    error = ""

                    try {
                        results = searchCatalog(query, year)
                    } catch (e: Exception) {
                        error = e.message ?: "Search failed."
                    } finally {
                        loading = false
                    }
                }
            },
            enabled = query.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(19.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Text("Search")
            }
        }

        if (error.isNotBlank()) {
            Text(
                error,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 12.dp)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                items = results,
                key = { "${it.type}_${it.id}" }
            ) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable {
                            onItemClick(item)
                        }
                        .padding(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(75.dp)
                            .height(105.dp)
                            .clip(RoundedCornerShape(7.dp))
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(
                            item.name,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "${item.type.replaceFirstChar { it.uppercase() }} • ${item.year}",
                            color = MaterialTheme.colorScheme.onSurface.copy(
                                alpha = 0.7f
                            ),
                            fontSize = 12.sp
                        )

                        Spacer(Modifier.height(6.dp))

                        Text(
                            item.overview,
                            color = MaterialTheme.colorScheme.onSurface.copy(
                                alpha = 0.75f
                            ),
                            maxLines = 3,
                            fontSize = 12.sp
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
    isSaved: Boolean,
    busy: Boolean,
    status: String,
    onBack: () -> Unit,
    onToggleSaved: () -> Unit,
    onPlay: (Int, Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var details by remember(item.id) {
        mutableStateOf(item)
    }

    var seasons by remember(item.id) {
        mutableStateOf<List<SeasonInfo>>(emptyList())
    }

    var episodes by remember(item.id) {
        mutableStateOf<List<EpisodeInfo>>(emptyList())
    }

    var selectedSeason by remember(item.id) {
        mutableIntStateOf(1)
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(item.id) {
        loading = true
        error = ""

        try {
            details = loadDetails(item)

            if (item.type == "series") {
                seasons = loadSeasons(item)
                selectedSeason = seasons.firstOrNull()?.number ?: 1
                episodes = loadEpisodes(item, selectedSeason)
            }
        } catch (e: Exception) {
            error = e.message ?: "Could not load details."
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(270.dp)
        ) {
            AsyncImage(
                model = details.backdrop.ifBlank {
                    details.poster
                },
                contentDescription = details.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                MaterialTheme.colorScheme.background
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
                        Color.Black.copy(alpha = 0.45f),
                        CircleShape
                    )
            ) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = Color.White
                )
            }
        }

        Column(Modifier.padding(horizontal = 18.dp)) {
            Text(
                details.name,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                "${details.year}  •  ${details.type.replaceFirstChar { it.uppercase() }}  •  ★ ${details.rating}",
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = 0.7f
                ),
                fontSize = 13.sp
            )

            if (details.genres.isNotEmpty()) {
                Text(
                    details.genres.joinToString("  •  "),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(12.dp))

            Text(
                details.overview.ifBlank {
                    "No description available."
                },
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = 0.8f
                ),
                fontSize = 14.sp
            )

            Spacer(Modifier.height(16.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        onPlay(1, 1)
                    },
                    enabled = !busy
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                        Text(" Finding streams…")
                    } else {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(" Play")
                    }
                }

                OutlinedButton(onClick = onToggleSaved) {
                    Icon(
                        if (isSaved) {
                            Icons.Default.Bookmark
                        } else {
                            Icons.Default.BookmarkBorder
                        },
                        null
                    )
                    Text(if (isSaved) " Saved" else " My List")
                }
            }

            if (status.isNotBlank()) {
                Text(
                    status,
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }

            if (details.trailer.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(details.trailer)
                        )
                        intent.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK
                        )
                        context.startActivity(intent)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.SmartDisplay, null)
                    Text(" Watch Trailer")
                }
            }

            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (error.isNotBlank()) {
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (details.type == "series" && seasons.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))

                Text(
                    "Seasons & Episodes",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState()
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    seasons.forEach { season ->
                        FilterChip(
                            selected = selectedSeason == season.number,
                            onClick = {
                                selectedSeason = season.number

                                scope.launch {
                                    try {
                                        episodes = loadEpisodes(
                                            item,
                                            season.number
                                        )
                                    } catch (_: Exception) {
                                        episodes = emptyList()
                                    }
                                }
                            },
                            label = {
                                Text(season.name)
                            }
                        )
                    }
                }

                episodes.forEach { episode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 7.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable {
                                onPlay(
                                    selectedSeason,
                                    episode.number
                                )
                            }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = episode.still.ifBlank {
                                details.backdrop
                            },
                            contentDescription = episode.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(105.dp)
                                .height(70.dp)
                                .clip(RoundedCornerShape(7.dp))
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 10.dp)
                        ) {
                            Text(
                                "Episode ${episode.number}: ${episode.name}",
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2
                            )

                            Text(
                                episode.overview,
                                color = MaterialTheme.colorScheme.onSurface.copy(
                                    alpha = 0.7f
                                ),
                                fontSize = 11.sp,
                                maxLines = 2
                            )
                        }

                        Icon(
                            Icons.Default.PlayCircle,
                            null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (details.cast.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))

                Text(
                    "Cast",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                details.cast.forEach { person ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(
                            person.first,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            person.second,
                            color = MaterialTheme.colorScheme.onBackground.copy(
                                alpha = 0.65f
                            ),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(35.dp))
        }
    }
}

@Composable
private fun LibraryPage(
    title: String,
    items: List<CatalogItem>,
    onBack: () -> Unit,
    onItemClick: (CatalogItem) -> Unit,
    onRemove: (CatalogItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                title,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (items.isEmpty()) {
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Nothing here yet.",
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = 0.7f
                    )
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(
                    items = items,
                    key = { "${it.type}_${it.id}" }
                ) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable {
                                onItemClick(item)
                            }
                            .padding(9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = item.poster,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(75.dp)
                                .height(105.dp)
                                .clip(RoundedCornerShape(7.dp))
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp)
                        ) {
                            Text(
                                item.name,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "${item.year} • ${item.type}",
                                color = MaterialTheme.colorScheme.onSurface.copy(
                                    alpha = 0.7f
                                ),
                                fontSize = 12.sp
                            )
                        }

                        IconButton(onClick = { onRemove(item) }) {
                            Icon(
                                Icons.Default.Delete,
                                "Remove",
                                tint = MaterialTheme.colorScheme.primary
                            )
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
    onBack: () -> Unit,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit
) {
    var manifestUrl by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                "Add-ons",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            "Install compatible Stremio-style add-ons using their manifest URL.",
            color = MaterialTheme.colorScheme.onBackground.copy(
                alpha = 0.7f
            )
        )

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = manifestUrl,
            onValueChange = { manifestUrl = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text("Enter manifest URL")
            },
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        Button(
            onClick = {
                onInstall(manifestUrl)
                manifestUrl = ""
            },
            enabled = manifestUrl.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(Icons.Default.Add, null)
                Text(" Install Add-on")
            }
        }

        if (status.isNotBlank()) {
            Text(
                status,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        }

        Spacer(Modifier.height(12.dp))

        Text(
            "Installed Add-ons (${addons.size})",
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                items = addons,
                key = { it.id }
            ) { addon ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Extension,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                    ) {
                        Text(
                            addon.name,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "Version ${addon.version}",
                            color = MaterialTheme.colorScheme.onSurface.copy(
                                alpha = 0.7f
                            ),
                            fontSize = 12.sp
                        )

                        if (addon.description.isNotBlank()) {
                            Text(
                                addon.description,
                                color = MaterialTheme.colorScheme.onSurface.copy(
                                    alpha = 0.7f
                                ),
                                fontSize = 11.sp,
                                maxLines = 2
                            )
                        }
                    }

                    IconButton(onClick = { onRemove(addon) }) {
                        Icon(
                            Icons.Default.Delete,
                            "Remove add-on",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimpleLinksPage(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    actionText: String,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                title,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(22.dp))

        Icon(
            Icons.Default.Extension,
            null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(55.dp)
        )

        Spacer(Modifier.height(15.dp))

        Text(
            subtitle,
            color = MaterialTheme.colorScheme.onBackground.copy(
                alpha = 0.75f
            )
        )

        Spacer(Modifier.height(22.dp))

        Button(
            onClick = onAction,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(actionText)
        }
    }
}

@Composable
private fun SettingsPage(
    autoplayEnabled: Boolean,
    onAutoplayChange: (Boolean) -> Unit,
    themeName: String,
    accentName: String,
    onThemeChange: (String) -> Unit,
    onAccentChange: (String) -> Unit,
    subtitleColorName: String,
    subtitleBackgroundName: String,
    subtitleSizeName: String,
    subtitleBold: Boolean,
    subtitlePositionName: String,
    onSubtitleColorChange: (String) -> Unit,
    onSubtitleBackgroundChange: (String) -> Unit,
    onSubtitleSizeChange: (String) -> Unit,
    onSubtitleBoldChange: (Boolean) -> Unit,
    onSubtitlePositionChange: (String) -> Unit,
    onBack: () -> Unit,
    onHistory: () -> Unit
) {
    val subtitleColors = listOf(
        "White", "Yellow", "Green", "Blue", "Red"
    )

    val subtitleBackgrounds = listOf(
        "Transparent", "Black", "Semi-transparent"
    )

    val subtitleSizes = listOf(
        "Small", "Medium", "Large", "Extra-large"
    )

    val subtitlePositions = listOf(
        "Bottom", "Middle", "Top"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                "Settings",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(18.dp))

        Text(
            "Appearance",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "App theme",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 12.dp)
        )

        reelThemes.forEach { theme ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onThemeChange(theme.name)
                    }
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = themeName == theme.name,
                    onClick = {
                        onThemeChange(theme.name)
                    }
                )
                Text(
                    theme.name,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Text(
            "Accent colour",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 10.dp)
        )

        accentOptions.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onAccentChange(option.first)
                    }
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = accentName == option.first,
                    onClick = {
                        onAccentChange(option.first)
                    }
                )

                Box(
                    Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(option.second)
                )

                Spacer(Modifier.width(10.dp))

                Text(
                    option.first,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 18.dp)
        )

        Text(
            "Playback",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Autoplay next",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    "Automatically prepare the next playable episode or movie.",
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = 0.7f
                    ),
                    fontSize = 12.sp
                )
            }

            Switch(
                checked = autoplayEnabled,
                onCheckedChange = onAutoplayChange
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 18.dp)
        )

        Text(
            "Subtitles",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Text colour",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 10.dp)
        )

        subtitleColors.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onSubtitleColorChange(option)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = subtitleColorName == option,
                    onClick = {
                        onSubtitleColorChange(option)
                    }
                )
                Text(
                    option,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Text(
            "Subtitle background",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 10.dp)
        )

        subtitleBackgrounds.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onSubtitleBackgroundChange(option)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = subtitleBackgroundName == option,
                    onClick = {
                        onSubtitleBackgroundChange(option)
                    }
                )
                Text(
                    option,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Text(
            "Text size",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 10.dp)
        )

        subtitleSizes.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onSubtitleSizeChange(option)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = subtitleSizeName == option,
                    onClick = {
                        onSubtitleSizeChange(option)
                    }
                )
                Text(
                    option,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Bold subtitles",
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = subtitleBold,
                onCheckedChange = onSubtitleBoldChange
            )
        }

        Text(
            "Subtitle position",
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 10.dp)
        )

        subtitlePositions.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onSubtitlePositionChange(option)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = subtitlePositionName == option,
                    onClick = {
                        onSubtitlePositionChange(option)
                    }
                )
                Text(
                    option,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 18.dp)
        )

        Text(
            "Library",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        ListItem(
            headlineContent = {
                Text(
                    "Watch History",
                    color = MaterialTheme.colorScheme.onBackground
                )
            },
            supportingContent = {
                Text(
                    "View your recently watched titles.",
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = 0.7f
                    )
                )
            },
            leadingContent = {
                Icon(
                    Icons.Default.History,
                    null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            modifier = Modifier.clickable {
                onHistory()
            },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent
            )
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 18.dp)
        )

        Text(
            "About ReelNest",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(10.dp))

        Text(
            "ReelNest 1.9.1",
            color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Discover. Stream. Enjoy.",
            color = MaterialTheme.colorScheme.onBackground.copy(
                alpha = 0.7f
            ),
            fontSize = 12.sp
        )

        Spacer(Modifier.height(25.dp))
    }
}
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerPage(
    item: CatalogItem,
    stream: StreamInfo,
    season: Int,
    episode: Int,
    nextPlayback: NextPlayback?,
    autoplayEnabled: Boolean,
    busy: Boolean,
    subtitleColorName: String,
    subtitleBackgroundName: String,
    subtitleSizeName: String,
    subtitleBold: Boolean,
    subtitlePositionName: String,
    onPlaybackEnded: () -> Unit,
    onPlayNext: () -> Unit,
    onCancelNext: () -> Unit,
    onAutoplayChange: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    var playerError by remember(stream.url) {
        mutableStateOf("")
    }

    var countdown by remember(stream.url) {
        mutableIntStateOf(10)
    }

    var ended by remember(stream.url) {
        mutableStateOf(false)
    }

    var countdownActive by remember(stream.url) {
        mutableStateOf(false)
    }

    val exoPlayer = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(stream.url))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(
                playbackState: Int
            ) {
                if (
                    playbackState == Player.STATE_ENDED &&
                    !ended
                ) {
                    ended = true
                    onPlaybackEnded()
                }
            }

            override fun onPlayerError(
                error: PlaybackException
            ) {
                playerError = error.message
                    ?: "Playback failed. This stream may not be supported."
            }
        }

        exoPlayer.addListener(listener)

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(
        nextPlayback,
        autoplayEnabled,
        ended
    ) {
        if (
            ended &&
            nextPlayback != null &&
            autoplayEnabled
        ) {
            countdownActive = true
            countdown = 10

            while (
                countdown > 0 &&
                countdownActive
            ) {
                delay(1000)
                countdown--
            }

            if (
                countdownActive &&
                countdown == 0
            ) {
                onPlayNext()
            }
        } else {
            countdownActive = false
        }
    }

    val subtitleForeground = when (subtitleColorName) {
        "Yellow" -> android.graphics.Color.YELLOW
        "Green" -> android.graphics.Color.GREEN
        "Blue" -> android.graphics.Color.CYAN
        "Red" -> android.graphics.Color.RED
        else -> android.graphics.Color.WHITE
    }

    val subtitleBackground = when (subtitleBackgroundName) {
        "Black" -> android.graphics.Color.BLACK
        "Semi-transparent" ->
            android.graphics.Color.argb(150, 0, 0, 0)
        else -> android.graphics.Color.TRANSPARENT
    }

    val subtitleTextSize = when (subtitleSizeName) {
        "Small" -> 14f
        "Large" -> 22f
        "Extra-large" -> 28f
        else -> 18f
    }

    val subtitleBottomPadding = when (subtitlePositionName) {
        "Top" -> 0.78f
        "Middle" -> 0.42f
        else -> 0.08f
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        player = exoPlayer
                        useController = true
                        controllerAutoShow = true
                        keepScreenOn = true

                        subtitleView?.apply {
                            setStyle(
                                androidx.media3.ui.CaptionStyleCompat(
                                    subtitleForeground,
                                    subtitleBackground,
                                    android.graphics.Color.TRANSPARENT,
                                    androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                    android.graphics.Color.BLACK,
                                    if (subtitleBold) {
                                        android.graphics.Typeface.create(
                                            android.graphics.Typeface.DEFAULT,
                                            android.graphics.Typeface.BOLD
                                        )
                                    } else {
                                        android.graphics.Typeface.DEFAULT
                                    }
                                )
                            )

                            setFixedTextSize(
                                android.util.TypedValue.COMPLEX_UNIT_SP,
                                subtitleTextSize
                            )

                            setBottomPaddingFraction(
                                subtitleBottomPadding
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                update = { playerView ->
                    playerView.player = exoPlayer

                    playerView.subtitleView?.apply {
                        setStyle(
                            androidx.media3.ui.CaptionStyleCompat(
                                subtitleForeground,
                                subtitleBackground,
                                android.graphics.Color.TRANSPARENT,
                                androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                android.graphics.Color.BLACK,
                                if (subtitleBold) {
                                    android.graphics.Typeface.create(
                                        android.graphics.Typeface.DEFAULT,
                                        android.graphics.Typeface.BOLD
                                    )
                                } else {
                                    android.graphics.Typeface.DEFAULT
                                }
                            )
                        )

                        setFixedTextSize(
                            android.util.TypedValue.COMPLEX_UNIT_SP,
                            subtitleTextSize
                        )

                        setBottomPaddingFraction(
                            subtitleBottomPadding
                        )
                    }
                }
            )

            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(
                        Color.Black.copy(alpha = 0.6f),
                        CircleShape
                    )
            ) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = Color.White
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF17171D))
                .padding(15.dp)
        ) {
            Text(
                item.name,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            if (item.type == "series") {
                Text(
                    "Season $season • Episode $episode",
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }

            Text(
                "Source: ${stream.addon}",
                color = Color.LightGray,
                fontSize = 12.sp
            )

            Text(
                stream.title,
                color = Color.LightGray,
                fontSize = 12.sp
            )

            if (playerError.isNotBlank()) {
                Text(
                    playerError,
                    color = RN_RED,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            if (busy && ended) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    color = RN_RED
                )

                Text(
                    "Finding the next playable title…",
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }

            if (nextPlayback != null && ended) {
                Spacer(Modifier.height(12.dp))

                Text(
                    if (nextPlayback.item.type == "series") {
                        "Up Next: ${nextPlayback.item.name} — S${nextPlayback.season} E${nextPlayback.episode}"
                    } else {
                        "Up Next: ${nextPlayback.item.name}"
                    },
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )

                if (autoplayEnabled && countdownActive) {
                    Text(
                        "Playing in $countdown seconds",
                        color = RN_RED,
                        fontSize = 13.sp
                    )
                } else {
                    Text(
                        "Autoplay is off.",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            countdownActive = false
                            onPlayNext()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(" Play Next")
                    }

                    OutlinedButton(
                        onClick = {
                            countdownActive = false
                            onCancelNext()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Autoplay",
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )

                Switch(
                    checked = autoplayEnabled,
                    onCheckedChange = {
                        countdownActive = false
                        onAutoplayChange(it)
                    }
                )
            }
        }
    }
}
