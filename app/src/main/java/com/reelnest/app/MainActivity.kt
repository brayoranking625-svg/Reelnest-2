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
        values[key] = Entry(JSONObject(value.toString()), System.currentTimeMillis())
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

private suspend fun requestJson(address: String, useCache: Boolean = true): JSONObject =
    withContext(Dispatchers.IO) {
        if (useCache) ReelNestCache.get(address)?.let { return@withContext it }

        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 18000
        connection.setRequestProperty("User-Agent", "ReelNest Android")

        try {
            val code = connection.responseCode
            if (code !in 200..299) throw Exception("Server returned HTTP $code")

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
    val date = json.optString(if (type == "movie") "release_date" else "first_air_date")
    val genres = mutableListOf<String>()
    val genreArray = json.optJSONArray("genres") ?: JSONArray()

    for (i in 0 until genreArray.length()) {
        genreArray.optJSONObject(i)?.optString("name")
            ?.takeIf { it.isNotBlank() }?.let { genres.add(it) }
    }

    val score = json.optDouble("vote_average", 0.0)

    return CatalogItem(
        id = json.optInt("id").toString(),
        type = type,
        name = json.optString(if (type == "movie") "title" else "name", "Untitled"),
        year = date.take(4),
        poster = if (poster.isBlank() || poster == "null") "" else IMAGE_BASE + poster,
        backdrop = if (backdrop.isBlank() || backdrop == "null") "" else BACKDROP_BASE + backdrop,
        overview = json.optString("overview"),
        rating = if (score > 0) String.format("%.1f", score) else "",
        genres = genres,
        imdbId = json.optString("imdb_id")
    )
}

private suspend fun loadCatalog(path: String, type: String): List<CatalogItem> {
    val array = requestJson(tmdbAddress(path)).optJSONArray("results") ?: JSONArray()
    return (0 until array.length()).mapNotNull { i ->
        array.optJSONObject(i)?.let { parseItem(it, type) }
    }
}

private suspend fun loadTrending(): List<CatalogItem> {
    val array = requestJson(tmdbAddress("/trending/all/week"))
        .optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        when (obj.optString("media_type")) {
            "movie" -> parseItem(obj, "movie")
            "tv" -> parseItem(obj, "series")
            else -> null
        }
    }
}

private suspend fun searchCatalog(query: String, year: String): List<CatalogItem> {
    if (query.isBlank()) return emptyList()

    val array = requestJson(
        tmdbAddress("/search/multi", "&query=${encodeText(query)}")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        when (obj.optString("media_type")) {
            "movie" -> parseItem(obj, "movie")
            "tv" -> parseItem(obj, "series")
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
    val cast = mutableListOf<Pair<String, String>>()
    val castArray = json.optJSONObject("credits")?.optJSONArray("cast") ?: JSONArray()

    for (i in 0 until minOf(castArray.length(), 12)) {
        val person = castArray.optJSONObject(i) ?: continue
        cast.add(person.optString("name") to person.optString("character"))
    }

    val videos = json.optJSONObject("videos")?.optJSONArray("results") ?: JSONArray()
    var trailer = ""

    for (i in 0 until videos.length()) {
        val video = videos.optJSONObject(i) ?: continue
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

    return parsed.copy(cast = cast, trailer = trailer, imdbId = imdb)
}

private suspend fun loadSeasons(item: CatalogItem): List<SeasonInfo> {
    if (item.type != "series") return emptyList()

    val array = requestJson(tmdbAddress("/tv/${item.id}"))
        .optJSONArray("seasons") ?: JSONArray()

    return (0 until array.length()).mapNotNull { i ->
        val season = array.optJSONObject(i) ?: return@mapNotNull null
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

    return (0 until array.length()).mapNotNull { i ->
        val episode = array.optJSONObject(i) ?: return@mapNotNull null
        val still = episode.optString("still_path")
        val rating = episode.optDouble("vote_average", 0.0)

        EpisodeInfo(
            episode.optInt("episode_number"),
            episode.optString("name", "Episode ${i + 1}"),
            episode.optString("overview"),
            if (still.isBlank() || still == "null") "" else IMAGE_BASE + still,
            if (rating > 0) String.format("%.1f", rating) else ""
        )
    }
}

private suspend fun loadRecommendations(item: CatalogItem): List<CatalogItem> {
    val category = if (item.type == "series") "tv" else "movie"
    val array = requestJson(
        tmdbAddress("/$category/${item.id}/recommendations")
    ).optJSONArray("results") ?: JSONArray()

    return (0 until array.length()).mapNotNull { i ->
        array.optJSONObject(i)?.let { parseItem(it, item.type) }
    }.filter { it.id != item.id }
}private fun saveCatalogList(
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

    preferences(context).edit().putString(key, array.toString()).apply()
}

private fun readCatalogList(
    context: Context,
    key: String
): List<CatalogItem> {
    val raw = preferences(context).getString(key, null) ?: return emptyList()

    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null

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

private fun saveAddons(context: Context, addons: List<AddonInfo>) {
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

    preferences(context).edit().putString("installed_addons", array.toString()).apply()
}

private fun loadAddons(context: Context): List<AddonInfo> {
    val raw = preferences(context).getString("installed_addons", null)
        ?: return emptyList()

    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null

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
    require(cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) {
        "Enter a valid add-on manifest URL."
    }

    val manifest = requestJson(cleanUrl, useCache = false)

    val addonId = manifest.optString("id").ifBlank {
        throw Exception("This manifest has no add-on ID.")
    }

    val addonName = manifest.optString("name").ifBlank {
        "Unnamed add-on"
    }

    val addonVersion = manifest.optString("version", "Unknown")
    val description = manifest.optString("description", "")

    val addon = AddonInfo(
        id = addonId,
        name = addonName,
        version = addonVersion,
        description = description,
        url = cleanUrl
    )

    val existing = loadAddons(context).filterNot { it.id == addon.id }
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
            val response = requestJson(base + streamPath, useCache = false)
            val streams = response.optJSONArray("streams") ?: JSONArray()

            for (index in 0 until streams.length()) {
                val stream = streams.optJSONObject(index) ?: continue
                val streamUrl = stream.optString("url")

                if (streamUrl.startsWith("https://") ||
                    streamUrl.startsWith("http://")
                ) {
                    results.add(
                        StreamInfo(
                            addon = addon.name,
                            title = stream.optString("title").ifBlank {
                                stream.optString("name").ifBlank {
                                    "Stream ${results.size + 1}"
                                }
                            },
                            url = streamUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // One unavailable add-on should not stop other add-ons.
        }
    }

    results.distinctBy { it.url }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = android.graphics.Color.rgb(16, 16, 20)
        window.navigationBarColor = android.graphics.Color.rgb(16, 16, 20)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = RN_RED,
                    background = RN_DARK,
                    surface = RN_CARD
                )
            ) {
                ReelNestApp()
            }
        }
    }
}

@Composable
private fun CinematicIntro(onFinished: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    var glow by remember { mutableFloatStateOf(0.35f) }
    val context = LocalContext.current

    val infinite = rememberInfiniteTransition(label = "logoGlow")
    val animatedGlow by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow"
    )

    LaunchedEffect(Unit) {
        visible = true

        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 65)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 220)
            delay(260)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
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
            .background(RN_DARK),
        contentAlignment = Alignment.Center
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(800)) + scaleIn(
                initialScale = 0.65f,
                animationSpec = tween(900, easing = EaseOutBack)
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
                    color = Color.White,
                    style = MaterialTheme.typography.displayLarge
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

@Composable
private fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var introFinished by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("Home") }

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
            preferences(context).getBoolean("autoplay_enabled", true)
        )
    }

    var playingItem by remember { mutableStateOf<CatalogItem?>(null) }
    var selectedStream by remember { mutableStateOf<StreamInfo?>(null) }
    var playingSeason by remember { mutableIntStateOf(1) }
    var playingEpisode by remember { mutableIntStateOf(1) }
    var nextPlayback by remember { mutableStateOf<NextPlayback?>(null) }

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var detailItem by remember { mutableStateOf<CatalogItem?>(null) }

    fun updateHistory(item: CatalogItem) {
        watchHistory = (listOf(item) + watchHistory.filterNot {
            it.id == item.id && it.type == item.type
        }).take(50)

        saveCatalogList(context, "watch_history", watchHistory)
    }

    fun toggleList(item: CatalogItem) {
        myList = if (myList.any { it.id == item.id && it.type == item.type }) {
            myList.filterNot { it.id == item.id && it.type == item.type }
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
                    status = "No playable stream found. Check your installed add-ons."
                } else {
                    playingItem = detailed
                    selectedStream = streams.first()
                    playingSeason = season
                    playingEpisode = episode
                    updateHistory(detailed)
                    selected = "Player"
                    status = ""
                }
            } catch (error: Exception) {
                status = error.message ?: "Could not find a playable stream."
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

                for (index in currentSeasonIndex + 1 until seasons.size) {
                    val nextSeason = seasons[index]
                    val episodes = loadEpisodes(item, nextSeason.number)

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

    when (selected) {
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
                    onPlaybackEnded = { handlePlaybackEnded() },
                    onPlayNext = { playNext() },
                    onCancelNext = { nextPlayback = null },
                    onAutoplayChange = {
                        autoplayEnabled = it
                        preferences(context).edit()
                            .putBoolean("autoplay_enabled", it)
                            .apply()
                    },
                    onBack = {
                        selected = "Home"
                        nextPlayback = null
                    }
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
                    onBack = { selected = "Home" },
                    onToggleSaved = { toggleList(item) },
                    onPlay = { season, episode ->
                        startPlayback(item, season, episode)
                    }
                )
            }
        }

        "My List" -> {
            LibraryPage(
                title = "My List",
                items = myList,
                onBack = { selected = "Home" },
                onItemClick = {
                    detailItem = it
                    selected = "Detail"
                },
                onRemove = { toggleList(it) }
            )
        }

        "History" -> {
            LibraryPage(
                title = "Watch History",
                items = watchHistory,
                onBack = { selected = "Home" },
                onItemClick = {
                    detailItem = it
                    selected = "Detail"
                },
                onRemove = {
                    watchHistory = watchHistory.filterNot { entry ->
                        entry.id == it.id && entry.type == it.type
                    }
                    saveCatalogList(context, "watch_history", watchHistory)
                }
            )
        }

        "Add-ons" -> {
            AddonsPage(
                addons = addons,
                busy = busy,
                status = status,
                onBack = { selected = "Home" },
                onInstall = { url ->
                    scope.launch {
                        busy = true
                        status = "Installing add-on…"

                        try {
                            val addon = installAddon(context, url)
                            addons = loadAddons(context)
                            status = "${addon.name} installed successfully."
                        } catch (error: Exception) {
                            status = error.message ?: "Add-on installation failed."
                        } finally {
                            busy = false
                        }
                    }
                },
                onRemove = { addon ->
                    addons = addons.filterNot { it.id == addon.id }
                    saveAddons(context, addons)
                    status = "${addon.name} removed."
                }
            )
        }

        "Plugins" -> {
            SimpleLinksPage(
                title = "Plugins & Repositories",
                subtitle = "Manage your entertainment sources through compatible add-ons.",
                onBack = { selected = "Home" },
                actionText = "Manage Add-ons",
                onAction = { selected = "Add-ons" }
            )
        }

        "Settings" -> {
            SettingsPage(
                autoplayEnabled = autoplayEnabled,
                onAutoplayChange = {
                    autoplayEnabled = it
                    preferences(context).edit()
                        .putBoolean("autoplay_enabled", it)
                        .apply()
                },
                onBack = { selected = "Home" },
                onHistory = { selected = "History" }
            )
        }

        else -> {
            HomePage(
                onItemClick = {
                    detailItem = it
                    selected = "Detail"
                },
                onNavigate = { selected = it },
                status = status
            )
        }
    }
}@Composable
private fun HomePage(
    onItemClick: (CatalogItem) -> Unit,
    onNavigate: (String) -> Unit,
    status: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var trending by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var popular by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var section by remember { mutableStateOf("Home") }

    LaunchedEffect(Unit) {
        scope.launch {
            loading = true
            error = ""

            try {
                val results = coroutineScope {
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

                    listOf(
                        trendingTask.await(),
                        movieTask.await(),
                        seriesTask.await(),
                        popularTask.await()
                    )
                }

                trending = results[0]
                movies = results[1]
                series = results[2]
                popular = results[3]
            } catch (exception: Exception) {
                error = exception.message ?: "Could not load the catalogue."
            } finally {
                loading = false
            }
        }
    }

    val featured = trending.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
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
                color = RN_RED,
                fontSize = 23.sp,
                fontWeight = FontWeight.Black
            )

            Spacer(Modifier.weight(1f))

            IconButton(onClick = { onNavigate("Search") }) {
                Icon(Icons.Default.Search, "Search", tint = Color.White)
            }

            IconButton(onClick = { onNavigate("Settings") }) {
                Icon(Icons.Default.Settings, "Settings", tint = Color.White)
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
                        color = if (section == tab) RN_RED else Color.LightGray,
                        fontWeight = if (section == tab) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .clickable { section = tab }
                            .padding(vertical = 9.dp)
                    )

                    if (section == tab) {
                        Box(
                            Modifier
                                .width(24.dp)
                                .height(3.dp)
                                .background(RN_RED, RoundedCornerShape(4.dp))
                        )
                    }
                }
            }
        }

         Box(
            modifier = Modifier.weight(1f)
        ) {
            when {
                loading -> {
                    Box(
                        Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = RN_RED)
                        Spacer(Modifier.height(12.dp))
                        Text("Loading ReelNest…", color = Color.LightGray)
                    }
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
                    Text(error, color = Color.White)
                    Spacer(Modifier.height(15.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                loading = true
                                error = ""
                                try {
                                    trending = loadTrending()
                                    movies = loadCatalog("/movie/popular", "movie")
                                    series = loadCatalog("/tv/popular", "series")
                                    popular = loadCatalog("/movie/top_rated", "movie")
                                } catch (e: Exception) {
                                    error = e.message ?: "Loading failed."
                                } finally {
                                    loading = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RN_RED
                        )
                    ) {
                        Text("Try Again")
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    if (section == "Home" || section == "Discover") {
                        featured?.let { item ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(390.dp)
                            ) {
                                AsyncImage(
                                    model = item.backdrop.ifBlank { item.poster },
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
                                                    RN_DARK.copy(alpha = 0.5f),
                                                    RN_DARK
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
                                        color = RN_RED,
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
                                        onClick = { onItemClick(item) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = RN_RED
                                        )
                                    ) {
                                        Icon(Icons.Default.PlayArrow, null)
                                        Text(" Explore")
                                    }
                                }
                            }
                        }
                    }

                    when (section) {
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
                            PosterRow("Trending Now", trending, onItemClick)
                            PosterRow("Popular Movies", movies, onItemClick)
                            PosterRow("Popular Series", series, onItemClick)
                            PosterRow("Top Rated", popular, onItemClick)
                        }

                        else -> {
                            PosterRow("Trending Now", trending, onItemClick)
                            PosterRow("Popular Movies", movies, onItemClick)
                            PosterRow("Popular Series", series, onItemClick)
                            PosterRow("Top Rated Movies", popular, onItemClick)
                        }
                    }

                    Spacer(Modifier.height(90.dp))
                }
            }
        } 
         }  
        NavigationBar(
            containerColor = Color(0xFF19191F),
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
                    label = { Text(name, fontSize = 10.sp) },
                    colors = NavigationBarItemDefaults.colors(
                        unselectedIconColor = Color.LightGray,
                        unselectedTextColor = Color.LightGray,
                        selectedIconColor = RN_RED,
                        indicatorColor = RN_RED.copy(alpha = 0.15f)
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
            color = Color.White,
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
                Column(
                    modifier = Modifier
                        .width(125.dp)
                        .clickable { onItemClick(item) }
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(RN_CARD)
                    )

                    Spacer(Modifier.height(7.dp))

                    Text(
                        item.name,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        fontSize = 13.sp
                    )

                    Text(
                        item.year,
                        color = Color.LightGray,
                        fontSize = 11.sp
                    )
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
    var results by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    null,
                    tint = Color.White
                )
            }

            Text(
                "Search ReelNest",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search movies and series") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = year,
            onValueChange = { year = it.filter(Char::isDigit).take(4) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Release year (optional)") },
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
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            ),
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
            Text(error, color = RN_RED, modifier = Modifier.padding(top = 12.dp))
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
                        .background(RN_CARD)
                        .clickable { onItemClick(item) }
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
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "${item.type.replaceFirstChar { it.uppercase() }} • ${item.year}",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        Spacer(Modifier.height(6.dp))

                        Text(
                            item.overview,
                            color = Color.LightGray,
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
        scope.launch {
            loading = true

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
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
            .verticalScroll(rememberScrollState())
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(270.dp)
        ) {
            AsyncImage(
                model = details.backdrop.ifBlank { details.poster },
                contentDescription = details.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, RN_DARK)
                        )
                    )
            )

            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            ) {
                Icon(Icons.Default.ArrowBack, null, tint = Color.White)
            }
        }

        Column(Modifier.padding(horizontal = 18.dp)) {
            Text(
                details.name,
                color = Color.White,
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                "${details.year}  •  ${details.type.replaceFirstChar { it.uppercase() }}  •  ★ ${details.rating}",
                color = Color.LightGray,
                fontSize = 13.sp
            )

            if (details.genres.isNotEmpty()) {
                Text(
                    details.genres.joinToString("  •  "),
                    color = RN_RED,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(12.dp))

            Text(
                details.overview.ifBlank { "No description available." },
                color = Color.LightGray,
                fontSize = 14.sp
            )

            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
    onClick = { onPlay(1, 1) },
    enabled = !busy,
    colors = ButtonDefaults.buttonColors(
        containerColor = RN_RED
    )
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
                        if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        null
                    )
                    Text(if (isSaved) " Saved" else " My List")
                }
            }
                        if (status.isNotBlank()) {
                Text(
                    status,
                    color = RN_RED,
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
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
                    color = RN_RED
                )
            }

            if (error.isNotBlank()) {
                Text(error, color = RN_RED)
            }

            if (details.type == "series" && seasons.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))

                Text(
                    "Seasons & Episodes",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    seasons.forEach { season ->
                        FilterChip(
                            selected = selectedSeason == season.number,
                            onClick = {
                                selectedSeason = season.number

                                scope.launch {
                                    try {
                                        episodes = loadEpisodes(item, season.number)
                                    } catch (_: Exception) {
                                        episodes = emptyList()
                                    }
                                }
                            },
                            label = { Text(season.name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RN_RED,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                episodes.forEach { episode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 7.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(RN_CARD)
                            .clickable {
                                onPlay(selectedSeason, episode.number)
                            }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = episode.still.ifBlank { details.backdrop },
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
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2
                            )

                            Text(
                                episode.overview,
                                color = Color.LightGray,
                                fontSize = 11.sp,
                                maxLines = 2
                            )
                        }

                        Icon(
                            Icons.Default.PlayCircle,
                            null,
                            tint = RN_RED
                        )
                    }
                }
            }

            if (details.cast.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))

                Text(
                    "Cast",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                details.cast.forEach { person ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(person.first, color = Color.White)
                        Text(
                            person.second,
                            color = Color.LightGray,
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
            .background(RN_DARK)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, null, tint = Color.White)
            }

            Text(
                title,
                color = Color.White,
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
                    color = Color.LightGray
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
                            .background(RN_CARD)
                            .clickable { onItemClick(item) }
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
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "${item.year} • ${item.type}",
                                color = Color.LightGray,
                                fontSize = 12.sp
                            )
                        }

                        IconButton(onClick = { onRemove(item) }) {
                            Icon(
                                Icons.Default.Delete,
                                "Remove",
                                tint = RN_RED
                            )
                        }
                    }
                }
            }
        }
    }
}@Composable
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
            .background(RN_DARK)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, null, tint = Color.White)
            }

            Text(
                "Add-ons",
                color = Color.White,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            "Install compatible Stremio-style add-ons using their manifest URL.",
            color = Color.LightGray
        )

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = manifestUrl,
            onValueChange = { manifestUrl = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Enter manifest URL") },
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        Button(
            onClick = {
                onInstall(manifestUrl)
                manifestUrl = ""
            },
            enabled = manifestUrl.isNotBlank() && !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            ),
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
                color = if (status.contains("failed", true) ||
                    status.contains("couldn't", true)
                ) RN_RED else Color.LightGray,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        }

        Spacer(Modifier.height(12.dp))

        Text(
            "Installed Add-ons (${addons.size})",
            color = Color.White,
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
                        .background(RN_CARD)
                        .padding(13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Extension,
                        null,
                        tint = RN_RED,
                        modifier = Modifier.size(30.dp)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                    ) {
                        Text(
                            addon.name,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "Version ${addon.version}",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        if (addon.description.isNotBlank()) {
                            Text(
                                addon.description,
                                color = Color.LightGray,
                                fontSize = 11.sp,
                                maxLines = 2
                            )
                        }
                    }

                    IconButton(onClick = { onRemove(addon) }) {
                        Icon(
                            Icons.Default.Delete,
                            "Remove add-on",
                            tint = RN_RED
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
            .background(RN_DARK)
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, null, tint = Color.White)
            }

            Text(
                title,
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(22.dp))

        Icon(
            Icons.Default.Extension,
            null,
            tint = RN_RED,
            modifier = Modifier.size(55.dp)
        )

        Spacer(Modifier.height(15.dp))

        Text(
            subtitle,
            color = Color.LightGray
        )

        Spacer(Modifier.height(22.dp))

        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            ),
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
    onBack: () -> Unit,
    onHistory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, null, tint = Color.White)
            }

            Text(
                "Settings",
                color = Color.White,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(22.dp))

        Text(
            "Playback",
            color = RN_RED,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Autoplay next",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    "Automatically prepare the next playable episode or movie.",
                    color = Color.LightGray,
                    fontSize = 12.sp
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

        Spacer(Modifier.height(22.dp))

        Text(
            "Library",
            color = RN_RED,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )

        ListItem(
            headlineContent = {
                Text("Watch History", color = Color.White)
            },
            supportingContent = {
                Text("View your recently watched titles.", color = Color.LightGray)
            },
            leadingContent = {
                Icon(
                    Icons.Default.History,
                    null,
                    tint = RN_RED
                )
            },
            modifier = Modifier.clickable { onHistory() },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent
            )
        )

        Spacer(Modifier.height(25.dp))

        Text(
            "About ReelNest",
            color = RN_RED,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(10.dp))

        Text(
            "ReelNest 1.8.1",
            color = Color.White,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Performance & Cinematic Startup",
            color = Color.LightGray,
            fontSize = 13.sp
        )

        Text(
            "Discover. Stream. Enjoy.",
            color = Color.LightGray,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun PlayerPage(
    item: CatalogItem,
    stream: StreamInfo,
    season: Int,
    episode: Int,
    nextPlayback: NextPlayback?,
    autoplayEnabled: Boolean,
    busy: Boolean,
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
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && !ended) {
                    ended = true
                    onPlaybackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playerError = error.message ?: "Playback failed."
            }
        }

        exoPlayer.addListener(listener)

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(nextPlayback, autoplayEnabled, ended) {
        if (ended && nextPlayback != null && autoplayEnabled) {
            countdownActive = true
            countdown = 10

            while (countdown > 0 && countdownActive) {
                delay(1000)
                countdown--
            }

            if (countdownActive && countdown == 0) {
                onPlayNext()
            }
        } else {
            countdownActive = false
        }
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
                    }
                },
                modifier = Modifier.fillMaxSize(),
                update = { it.player = exoPlayer }
            )

            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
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
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RN_RED
                        )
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
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RN_RED
                    )
                )
            }
        }
    }
}
