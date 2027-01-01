
package com.reelnest.app

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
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
    val url: String,
    val enabled: Boolean = true
)

data class StreamInfo(
    val addon: String,
    val title: String,
    val url: String,
    val kind: String = "direct",
    val externalUrl: String = "",
    val mimeType: String = "",
    val behaviorHints: JSONObject? = null,
    val subtitles: List<SubtitleInfo> = emptyList()
)

data class SubtitleInfo(
    val id: String,
    val url: String,
    val language: String = "",
    val label: String = ""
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
    context.getSharedPreferences(
        "reelnest_data",
        Context.MODE_PRIVATE
    )

private fun encodeText(value: String): String =
    URLEncoder.encode(value, "UTF-8")

private fun tmdbAddress(
    path: String,
    extra: String = ""
): String {
    val key = BuildConfig.TMDB_API_KEY.trim()

    if (key.isBlank()) {
        throw Exception(
            "TMDB API key is missing. Check your GitHub Actions secret."
        )
    }

    return "$TMDB_BASE$path?api_key=$key&language=en-US$extra"
}

private fun requestJson(
    address: String,
    headers: Map<String, String> = emptyMap()
): JSONObject {
    val connection = URL(address).openConnection() as HttpURLConnection

    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            "ReelNest/1.9.2 Android"
        )
        connection.setRequestProperty(
            "Accept",
            "application/json"
        )

        headers.forEach { (key, value) ->
            connection.setRequestProperty(key, value)
        }

        val responseCode = connection.responseCode

        val response = if (responseCode in 200..299) {
            connection.inputStream.bufferedReader().use {
                it.readText()
            }
        } else {
            val error = connection.errorStream
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()

            throw Exception(
                "Server returned HTTP $responseCode: " +
                    error.take(250)
            )
        }

        return JSONObject(response)
    } finally {
        connection.disconnect()
    }
}

private fun requestText(
    address: String,
    headers: Map<String, String> = emptyMap()
): String {
    val connection = URL(address).openConnection() as HttpURLConnection

    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            "ReelNest/1.9.2 Android"
        )

        headers.forEach { (key, value) ->
            connection.setRequestProperty(key, value)
        }

        val responseCode = connection.responseCode

        if (responseCode !in 200..299) {
            throw Exception("HTTP error: $responseCode")
        }

        return connection.inputStream.bufferedReader().use {
            it.readText()
        }
    } finally {
        connection.disconnect()
    }
}

private fun safeString(
    json: JSONObject,
    key: String,
    fallback: String = ""
): String {
    return if (json.isNull(key)) {
        fallback
    } else {
        json.optString(key, fallback)
    }
}

private fun normalizeAddonUrl(value: String): String {
    val cleaned = value.trim()

    require(
        cleaned.startsWith("https://", true) ||
            cleaned.startsWith("http://", true)
    ) {
        "Enter a valid HTTP or HTTPS add-on URL."
    }

    return cleaned
}

private fun saveAddons(
    context: Context,
    addons: List<AddonInfo>
) {
    val array = JSONArray()

    addons.forEach { addon ->
        val item = JSONObject().apply {
            put("id", addon.id)
            put("name", addon.name)
            put("version", addon.version)
            put("description", addon.description)
            put("url", addon.url)
            put("enabled", addon.enabled)
        }

        array.put(item)
    }

    preferences(context)
        .edit()
        .putString("installed_addons", array.toString())
        .apply()
}

private fun loadAddons(
    context: Context
): List<AddonInfo> {
    val saved = preferences(context)
        .getString("installed_addons", null)
        ?: return emptyList()

    return try {
        val array = JSONArray(saved)
        val result = mutableListOf<AddonInfo>()

        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue

            val id = safeString(item, "id")
            val url = safeString(item, "url")

            if (id.isBlank() || url.isBlank()) continue

            result.add(
                AddonInfo(
                    id = id,
                    name = safeString(
                        item,
                        "name",
                        "Unknown add-on"
                    ),
                    version = safeString(
                        item,
                        "version",
                        "Unknown"
                    ),
                    description = safeString(
                        item,
                        "description"
                    ),
                    url = url,
                    enabled = item.optBoolean(
                        "enabled",
                        true
                    )
                )
            )
        }

        result.distinctBy { it.id }
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun installAddon(
    context: Context,
    manifestUrl: String
): AddonInfo = withContext(Dispatchers.IO) {
    val cleanUrl = normalizeAddonUrl(manifestUrl)

    val manifest = requestJson(cleanUrl)

    val addonId = safeString(manifest, "id")
    val addonName = safeString(
        manifest,
        "name",
        "Unnamed add-on"
    )

    if (addonId.isBlank()) {
        throw Exception(
            "This server did not provide a valid add-on ID."
        )
    }

    val addon = AddonInfo(
        id = addonId,
        name = addonName,
        version = safeString(
            manifest,
            "version",
            "Unknown"
        ),
        description = safeString(
            manifest,
            "description"
        ),
        url = cleanUrl,
        enabled = true
    )

    val existing = loadAddons(context).toMutableList()
    val existingIndex = existing.indexOfFirst {
        it.id == addon.id
    }

    if (existingIndex >= 0) {
        existing[existingIndex] = addon
    } else {
        existing.add(addon)
    }

    saveAddons(context, existing)

    addon
}

private fun updateAddonEnabled(
    context: Context,
    addonId: String,
    enabled: Boolean
) {
    val updated = loadAddons(context).map { addon ->
        if (addon.id == addonId) {
            addon.copy(enabled = enabled)
        } else {
            addon
        }
    }

    saveAddons(context, updated)
}

private fun removeAddon(
    context: Context,
    addonId: String
) {
    val updated = loadAddons(context).filterNot {
        it.id == addonId
    }

    saveAddons(context, updated)
}

private suspend fun refreshAddon(
    context: Context,
    addon: AddonInfo
): AddonInfo {
    return installAddon(
        context,
        addon.url
    )
}

private fun addonManifestUrl(
    addon: AddonInfo
): String {
    return addon.url
}

private fun tmdbImage(path: String?): String {
    if (path.isNullOrBlank()) return ""
    return IMAGE_BASE + path
}

private fun tmdbBackdrop(path: String?): String {
    if (path.isNullOrBlank()) return ""
    return BACKDROP_BASE + path
}

private fun parseTmdbItem(
    json: JSONObject,
    forcedType: String = ""
): CatalogItem {
    val mediaType = forcedType.ifBlank {
        safeString(json, "media_type", "movie")
    }

    val id = safeString(json, "id")
    val title = if (mediaType == "tv") {
        safeString(
            json,
            "name",
            safeString(json, "original_name", "Untitled")
        )
    } else {
        safeString(
            json,
            "title",
            safeString(json, "original_title", "Untitled")
        )
    }

    val date = if (mediaType == "tv") {
        safeString(json, "first_air_date")
    } else {
        safeString(json, "release_date")
    }

    val genres = mutableListOf<String>()
    val genreArray = json.optJSONArray("genres")

    if (genreArray != null) {
        for (i in 0 until genreArray.length()) {
            val genre = genreArray.optJSONObject(i)
            val name = genre?.optString("name").orEmpty()
            if (name.isNotBlank()) genres.add(name)
        }
    }

    val genreIds = json.optJSONArray("genre_ids")
    if (genreIds != null && genres.isEmpty()) {
        for (i in 0 until genreIds.length()) {
            genres.add(genreIds.optString(i))
        }
    }

    return CatalogItem(
        id = id,
        type = mediaType,
        name = title,
        year = date.take(4),
        poster = tmdbImage(
            json.optString("poster_path")
        ),
        backdrop = tmdbBackdrop(
            json.optString("backdrop_path")
        ),
        overview = safeString(json, "overview"),
        rating = if (json.has("vote_average")) {
            String.format(
                java.util.Locale.US,
                "%.1f",
                json.optDouble("vote_average")
            )
        } else {
            ""
        },
        genres = genres
    )
}

private suspend fun tmdbList(
    path: String,
    extra: String = "",
    forcedType: String = "movie"
): List<CatalogItem> = withContext(Dispatchers.IO) {
    val response = requestJson(
        tmdbAddress(path, extra)
    )

    val results = response.optJSONArray("results")
        ?: return@withContext emptyList()

    val items = mutableListOf<CatalogItem>()

    for (index in 0 until results.length()) {
        val item = results.optJSONObject(index) ?: continue

        val parsed = parseTmdbItem(
            item,
            forcedType
        )

        if (parsed.id.isNotBlank()) {
            items.add(parsed)
        }
    }

    items
}

private suspend fun tmdbMovieDetails(
    movieId: String
): CatalogItem = withContext(Dispatchers.IO) {
    val details = requestJson(
        tmdbAddress("/movie/$movieId")
    )

    val credits = requestJson(
        tmdbAddress("/movie/$movieId/credits")
    )

    val videos = requestJson(
        tmdbAddress("/movie/$movieId/videos")
    )

    val cast = mutableListOf<Pair<String, String>>()
    val castArray = credits.optJSONArray("cast")

    if (castArray != null) {
        for (i in 0 until minOf(castArray.length(), 12)) {
            val person = castArray.optJSONObject(i) ?: continue
            cast.add(
                safeString(person, "name") to
                    safeString(person, "character")
            )
        }
    }

    var trailer = ""
    val videoArray = videos.optJSONArray("results")

    if (videoArray != null) {
        for (i in 0 until videoArray.length()) {
            val video = videoArray.optJSONObject(i) ?: continue

            if (
                safeString(video, "site")
                    .equals("YouTube", true) &&
                safeString(video, "type")
                    .equals("Trailer", true)
            ) {
                val key = safeString(video, "key")
                if (key.isNotBlank()) {
                    trailer = "https://www.youtube.com/watch?v=$key"
                    break
                }
            }
        }
    }

    parseTmdbItem(details, "movie").copy(
        cast = cast,
        trailer = trailer
    )
}

private suspend fun tmdbSeriesDetails(
    seriesId: String
): CatalogItem = withContext(Dispatchers.IO) {
    val details = requestJson(
        tmdbAddress("/tv/$seriesId")
    )

    val credits = requestJson(
        tmdbAddress("/tv/$seriesId/credits")
    )

    val videos = requestJson(
        tmdbAddress("/tv/$seriesId/videos")
    )

    val cast = mutableListOf<Pair<String, String>>()
    val castArray = credits.optJSONArray("cast")

    if (castArray != null) {
        for (i in 0 until minOf(castArray.length(), 12)) {
            val person = castArray.optJSONObject(i) ?: continue
            cast.add(
                safeString(person, "name") to
                    safeString(person, "character")
            )
        }
    }

    var trailer = ""
    val videoArray = videos.optJSONArray("results")

    if (videoArray != null) {
        for (i in 0 until videoArray.length()) {
            val video = videoArray.optJSONObject(i) ?: continue

            if (
                safeString(video, "site")
                    .equals("YouTube", true) &&
                safeString(video, "type")
                    .equals("Trailer", true)
            ) {
                val key = safeString(video, "key")
                if (key.isNotBlank()) {
                    trailer = "https://www.youtube.com/watch?v=$key"
                    break
                }
            }
        }
    }

    parseTmdbItem(details, "tv").copy(
        cast = cast,
        trailer = trailer
    )
}

private suspend fun tmdbSearch(
    query: String
): List<CatalogItem> = withContext(Dispatchers.IO) {
    if (query.isBlank()) return@withContext emptyList()

    val response = requestJson(
        tmdbAddress(
            "/search/multi",
            "&query=${encodeText(query)}&include_adult=false"
        )
    )

    val results = response.optJSONArray("results")
        ?: return@withContext emptyList()

    val items = mutableListOf<CatalogItem>()

    for (i in 0 until results.length()) {
        val item = results.optJSONObject(i) ?: continue
        val type = safeString(item, "media_type")

        if (type != "movie" && type != "tv") continue

        val parsed = parseTmdbItem(item, type)

        if (parsed.id.isNotBlank()) {
            items.add(parsed)
        }
    }

    items
}

private suspend fun tmdbCollection(
    collectionId: String
): List<CatalogItem> = withContext(Dispatchers.IO) {
    val response = requestJson(
        tmdbAddress("/collection/$collectionId")
    )

    val parts = response.optJSONArray("parts")
        ?: return@withContext emptyList()

    val items = mutableListOf<CatalogItem>()

    for (i in 0 until parts.length()) {
        val movie = parts.optJSONObject(i) ?: continue
        val parsed = parseTmdbItem(movie, "movie")

        if (parsed.id.isNotBlank()) {
            items.add(parsed)
        }
    }

    items.sortedBy {
        it.year.toIntOrNull() ?: 0
    }
}

private suspend fun tmdbAnimeLatest(): List<CatalogItem> {
    return tmdbList(
        "/discover/tv",
        "&with_genres=16&with_origin_country=JP" +
            "&sort_by=first_air_date.desc" +
            "&include_adult=false",
        "tv"
    )
}

private suspend fun tmdbAnimeHighestRated(): List<CatalogItem> {
    return tmdbList(
        "/discover/tv",
        "&with_genres=16&with_origin_country=JP" +
            "&sort_by=vote_average.desc" +
            "&vote_count.gte=100" +
            "&include_adult=false",
        "tv"
    )
}

private suspend fun tmdbAnimeMovies(): List<CatalogItem> {
    return tmdbList(
        "/discover/movie",
        "&with_genres=16&with_origin_country=JP" +
            "&sort_by=popularity.desc" +
            "&include_adult=false",
        "movie"
    )
}

private suspend fun tmdbFranchiseSearch(
    query: String,
    mediaType: String
): List<CatalogItem> = withContext(Dispatchers.IO) {
    val endpoint = if (mediaType == "tv") {
        "/search/tv"
    } else {
        "/search/movie"
    }

    val response = requestJson(
        tmdbAddress(
            endpoint,
            "&query=${encodeText(query)}&include_adult=false"
        )
    )

    val results = response.optJSONArray("results")
        ?: return@withContext emptyList()

    val items = mutableListOf<CatalogItem>()

    for (i in 0 until results.length()) {
        val item = results.optJSONObject(i) ?: continue
        val parsed = parseTmdbItem(item, mediaType)

        if (parsed.id.isNotBlank()) {
            items.add(parsed)
        }
    }

    items
}

private fun normalizeManifestResource(
    resource: Any?
): List<String> {
    val result = mutableListOf<String>()

    when (resource) {
        is String -> {
            if (resource.isNotBlank()) result.add(resource)
        }

        is JSONObject -> {
            val name = safeString(resource, "name")
            if (name.isNotBlank()) result.add(name)
        }

        is JSONArray -> {
            for (i in 0 until resource.length()) {
                result.addAll(
                    normalizeManifestResource(
                        resource.opt(i)
                    )
                )
            }
        }
    }

    return result
}

private data class StremioManifest(
    val id: String,
    val name: String,
    val version: String,
    val resources: List<String>,
    val types: List<String>,
    val baseUrl: String
)

private suspend fun readAddonManifest(
    addon: AddonInfo
): StremioManifest = withContext(Dispatchers.IO) {
    val manifest = requestJson(
        addonManifestUrl(addon)
    )

    val resources = normalizeManifestResource(
        manifest.opt("resources")
    )

    val types = mutableListOf<String>()
    val typeArray = manifest.optJSONArray("types")

    if (typeArray != null) {
        for (i in 0 until typeArray.length()) {
            val value = typeArray.optString(i)
            if (value.isNotBlank()) types.add(value)
        }
    }

    StremioManifest(
        id = safeString(manifest, "id", addon.id),
        name = safeString(manifest, "name", addon.name),
        version = safeString(
            manifest,
            "version",
            addon.version
        ),
        resources = resources,
        types = types,
        baseUrl = addon.url.substringBeforeLast("/")
    )
}

private fun buildAddonEndpoint(
    addon: AddonInfo,
    resource: String,
    mediaType: String,
    contentId: String
): String {
    val base = addon.url.substringBeforeLast("/")
    val safeId = encodeText(contentId)

    return "$base/$resource/$mediaType/$safeId.json"
}

private fun parseStremioStreams(
    response: JSONObject,
    addonName: String
): List<StreamInfo> {
    val array = response.optJSONArray("streams")
        ?: return emptyList()

    val streams = mutableListOf<StreamInfo>()

    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue

        val name = safeString(
            item,
            "name",
            addonName
        )

        val title = safeString(
            item,
            "title",
            name
        )

        val directUrl = safeString(item, "url")
        var externalUrl = safeString(item, "externalUrl")
        val ytId = safeString(item, "ytId")
        val infoHash = safeString(item, "infoHash")

        val behaviorHints = item.optJSONObject(
            "behaviorHints"
        )

        val headers = behaviorHints?.optJSONObject(
            "proxyHeaders"
        )?.optJSONObject("request")

        val mimeType = safeString(
            item,
            "mimeType"
        )

        val subtitles = mutableListOf<SubtitleInfo>()
        val subtitleArray = item.optJSONArray("subtitles")

        if (subtitleArray != null) {
            for (j in 0 until subtitleArray.length()) {
                val subtitle = subtitleArray.optJSONObject(j)
                    ?: continue

                val subtitleUrl = safeString(
                    subtitle,
                    "url"
                )

                if (subtitleUrl.isBlank()) continue

                subtitles.add(
                    SubtitleInfo(
                        id = safeString(
                            subtitle,
                            "id",
                            "subtitle_$j"
                        ),
                        url = subtitleUrl,
                        language = safeString(
                            subtitle,
                            "lang"
                        ),
                        label = safeString(
                            subtitle,
                            "label",
                            safeString(subtitle, "lang")
                        )
                    )
                )
            }
        }

        val streamUrl: String
        val kind: String

        when {
            directUrl.startsWith("https://", true) ||
                directUrl.startsWith("http://", true) -> {
                streamUrl = directUrl
                kind = "direct"
            }

            externalUrl.isNotBlank() -> {
                streamUrl = ""
                kind = "external"
            }

            ytId.isNotBlank() -> {
    streamUrl = ""
    externalUrl = "https://www.youtube.com/watch?v=$ytId"
    kind = "youtube"
            }

            infoHash.isNotBlank() -> {
                streamUrl = ""
                kind = "torrent"
            }

            else -> continue
        }

        streams.add(
            StreamInfo(
                addon = name,
                title = title,
                url = streamUrl,
                kind = kind,
                externalUrl = externalUrl,
                mimeType = mimeType,
                behaviorHints = behaviorHints,
                subtitles = subtitles
            )
        )
    }

    return streams
}

private suspend fun findStreams(
    addons: List<AddonInfo>,
    item: CatalogItem,
    season: Int = 1,
    episode: Int = 1
): List<StreamInfo> = withContext(Dispatchers.IO) {
    val imdbId = item.imdbId.ifBlank {
    resolveImdbId(item)
    }

    if (imdbId.isBlank()) {
        return@withContext emptyList()
    }

    val mediaType = if (item.type == "tv") {
        "series"
    } else {
        "movie"
    }

    val contentId = if (mediaType == "series") {
        "$imdbId:$season:$episode"
    } else {
        imdbId
    }

    val streams = mutableListOf<StreamInfo>()

    addons.filter { it.enabled }.forEach { addon ->
        try {
            val manifest = readAddonManifest(addon)

            if (
                manifest.types.isNotEmpty() &&
                !manifest.types.contains(item.type) &&
                !manifest.types.contains(mediaType)
            ) {
                return@forEach
            }

            if (
                manifest.resources.isNotEmpty() &&
                !manifest.resources.contains("stream")
            ) {
                return@forEach
            }

            val address = buildAddonEndpoint(
                addon,
                "stream",
                mediaType,
                contentId
            )

            val response = requestJson(address)

            streams.addAll(
                parseStremioStreams(
                    response,
                    manifest.name
                )
            )
        } catch (_: Exception) {
            // An unavailable add-on must not stop other add-ons.
        }
    }

    streams.distinctBy {
        "${it.addon}|${it.title}|${it.url}|${it.externalUrl}"
    }
}

private fun streamDescription(
    stream: StreamInfo
): String {
    return when (stream.kind) {
        "direct" -> "Direct video stream"
        "external" -> "Open using an external app"
        "youtube" -> "YouTube video"
        "torrent" -> "Torrent stream — engine required"
        else -> "Unsupported stream type"
    }
}

private fun canPlayDirectly(
    stream: StreamInfo
): Boolean {
    return stream.kind == "direct" &&
        (
            stream.url.startsWith("https://", true) ||
                stream.url.startsWith("http://", true)
        )
}

private fun openExternalStream(
    context: Context,
    stream: StreamInfo
): Boolean {
    val target = when (stream.kind) {
        "external" -> stream.externalUrl
        "youtube" -> {
            "https://www.youtube.com/watch?v=${stream.title}"
        }
        else -> return false
    }

    if (target.isBlank()) return false

    return try {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(target)
        )

        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

private suspend fun resolveImdbId(
    item: CatalogItem
): String = withContext(Dispatchers.IO) {
    if (item.id.startsWith("tt")) {
        return@withContext item.id
    }

    try {
        val endpoint = if (item.type == "tv") {
            "/tv/${item.id}/external_ids"
        } else {
            "/movie/${item.id}/external_ids"
        }

        val response = requestJson(
            tmdbAddress(endpoint)
        )

        safeString(response, "imdb_id")
    } catch (_: Exception) {
        ""
    }
}

private suspend fun loadStremioSubtitles(
    addon: AddonInfo,
    mediaType: String,
    imdbId: String
): List<SubtitleInfo> = withContext(Dispatchers.IO) {
    try {
        val manifest = readAddonManifest(addon)

        if (
            manifest.resources.isNotEmpty() &&
            !manifest.resources.contains("subtitles")
        ) {
            return@withContext emptyList()
        }

        val address = buildAddonEndpoint(
            addon,
            "subtitles",
            mediaType,
            imdbId
        )

        val response = requestJson(address)
        val array = response.optJSONArray("subtitles")
            ?: return@withContext emptyList()

        val result = mutableListOf<SubtitleInfo>()

        for (i in 0 until array.length()) {
            val subtitle = array.optJSONObject(i) ?: continue
            val url = safeString(subtitle, "url")

            if (
                !url.startsWith("https://", true) &&
                !url.startsWith("http://", true)
            ) {
                continue
            }

            result.add(
                SubtitleInfo(
                    id = safeString(
                        subtitle,
                        "id",
                        "subtitle_$i"
                    ),
                    url = url,
                    language = safeString(
                        subtitle,
                        "lang"
                    ),
                    label = safeString(
                        subtitle,
                        "label",
                        safeString(subtitle, "lang", "Subtitle")
                    )
                )
            )
        }

        result
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun collectAddonSubtitles(
    addons: List<AddonInfo>,
    item: CatalogItem,
    season: Int = 1,
    episode: Int = 1
): List<SubtitleInfo> = withContext(Dispatchers.IO) {
    val imdbId = item.imdbId.ifBlank {
        resolveImdbId(item)
    }

    if (imdbId.isBlank()) {
        return@withContext emptyList()
    }

    val mediaType = if (item.type == "tv") {
        "series"
    } else {
        "movie"
    }

    val contentId = if (mediaType == "series") {
        "$imdbId:$season:$episode"
    } else {
        imdbId
    }

    val results = mutableListOf<SubtitleInfo>()

    addons.filter { it.enabled }.forEach { addon ->
        try {
            results.addAll(
                loadStremioSubtitles(
                    addon,
                    mediaType,
                    contentId
                )
            )
        } catch (_: Exception) {
            // Continue with other subtitle providers.
        }
    }

    results.distinctBy {
        it.url
    }
}

private fun subtitleLanguageName(
    code: String
): String {
    return when (code.lowercase()) {
        "en" -> "English"
        "sw" -> "Swahili"
        "fr" -> "French"
        "es" -> "Spanish"
        "de" -> "German"
        "it" -> "Italian"
        "pt" -> "Portuguese"
        "ja" -> "Japanese"
        "ko" -> "Korean"
        "zh" -> "Chinese"
        "ar" -> "Arabic"
        "ru" -> "Russian"
        "hi" -> "Hindi"
        else -> code.ifBlank { "Unknown" }
    }
}

private fun combineSubtitles(
    first: List<SubtitleInfo>,
    second: List<SubtitleInfo>
): List<SubtitleInfo> {
    return (first + second)
        .distinctBy { it.url }
}

private fun streamRequiresExternalApp(
    stream: StreamInfo
): Boolean {
    return stream.kind == "external" ||
        stream.kind == "youtube"
}

private fun streamRequiresTorrentEngine(
    stream: StreamInfo
): Boolean {
    return stream.kind == "torrent"
}

private fun streamStatusMessage(
    stream: StreamInfo
): String {
    return when {
        canPlayDirectly(stream) ->
            "Ready for ReelNest player"

        stream.kind == "youtube" ->
            "Available to open in YouTube"

        stream.kind == "external" ->
            "Available through an external app"

        stream.kind == "torrent" ->
            "Torrent engine is not installed"

        else ->
            "This stream format is not supported"
    }
}

private data class FranchiseGroup(
    val title: String,
    val movieQuery: String,
    val seriesQuery: String = ""
)

private val REELNEST_FRANCHISES = listOf(
    FranchiseGroup(
        "Marvel Universe",
        "Marvel",
        "Marvel"
    ),
    FranchiseGroup(
        "Middle-earth",
        "The Lord of the Rings",
        "The Lord of the Rings"
    ),
    FranchiseGroup(
        "The Chronicles of Narnia",
        "The Chronicles of Narnia"
    ),
    FranchiseGroup(
        "Harry Potter",
        "Harry Potter"
    ),
    FranchiseGroup(
        "DC Universe",
        "DC Comics",
        "DC Comics"
    ),
    FranchiseGroup(
        "Star Wars",
        "Star Wars",
        "Star Wars"
    ),
    FranchiseGroup(
        "Jurassic Park",
        "Jurassic Park"
    )
)

@Composable
private fun ReelNestPosterCard(
    item: CatalogItem,
    onClick: (CatalogItem) -> Unit
) {
    Column(
        modifier = Modifier
            .width(118.dp)
            .clickable { onClick(item) }
    ) {
        AsyncImage(
            model = item.poster.ifBlank {
                item.backdrop
            },
            contentDescription = item.name,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .clip(RoundedCornerShape(12.dp)),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = item.name,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2
        )

        if (item.year.isNotBlank()) {
            Text(
                text = item.year,
                color = Color.LightGray,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun ReelNestContentRail(
    title: String,
    items: List<CatalogItem>,
    loading: Boolean = false,
    onItemClick: (CatalogItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = 8.dp
            )
        )

        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = RN_RED
                    )
                }
            }

            items.isEmpty() -> {
                Text(
                    text = "No titles available right now.",
                    color = Color.LightGray,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = 12.dp
                    )
                )
            }

            else -> {
                LazyRow(
                    contentPadding = PaddingValues(
                        horizontal = 16.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(
                        items = items,
                        key = {
                            "${it.type}_${it.id}"
                        }
                    ) { item ->
                        ReelNestPosterCard(
                            item = item,
                            onClick = onItemClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReelNestFranchisePage(
    onItemClick: (CatalogItem) -> Unit
) {
    val groups = REELNEST_FRANCHISES

    val movieResults = remember {
        mutableStateMapOf<String, List<CatalogItem>>()
    }

    val seriesResults = remember {
        mutableStateMapOf<String, List<CatalogItem>>()
    }

    val loadingGroups = remember {
        mutableStateMapOf<String, Boolean>()
    }

    LaunchedEffect(Unit) {
        groups.forEach { group ->
            loadingGroups[group.title] = true

            try {
                val movies = tmdbFranchiseSearch(
                    group.movieQuery,
                    "movie"
                )

                movieResults[group.title] = movies

                if (group.seriesQuery.isNotBlank()) {
                    val series = tmdbFranchiseSearch(
                        group.seriesQuery,
                        "tv"
                    )

                    seriesResults[group.title] = series
                }
            } catch (_: Exception) {
                movieResults[group.title] = emptyList()
            } finally {
                loadingGroups[group.title] = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Text(
            text = "Universes & Franchises",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(18.dp)
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            groups.forEach { group ->
                item(key = group.title) {
                    ReelNestContentRail(
                        title = group.title,
                        items = movieResults[group.title]
                            ?: emptyList(),
                        loading = loadingGroups[group.title]
                            ?: true,
                        onItemClick = onItemClick
                    )

                    if (group.seriesQuery.isNotBlank()) {
                        ReelNestContentRail(
                            title = "${group.title} Series",
                            items = seriesResults[group.title]
                                ?: emptyList(),
                            loading = loadingGroups[group.title]
                                ?: true,
                            onItemClick = onItemClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReelNestAnimePage(
    onItemClick: (CatalogItem) -> Unit
) {
    var latest by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var highestRated by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var animeMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    var adultConfirmed by remember {
        mutableStateOf(false)
    }

    LaunchedEffect(Unit) {
        loading = true

        try {
            coroutineScope {
                val latestTask = async {
                    tmdbAnimeLatest()
                }

                val ratedTask = async {
                    tmdbAnimeHighestRated()
                }

                val moviesTask = async {
                    tmdbAnimeMovies()
                }

                latest = latestTask.await()
                highestRated = ratedTask.await()
                animeMovies = moviesTask.await()
            }
        } catch (_: Exception) {
            // Keep the page available if one request fails.
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Text(
            text = "Anime Hub",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = 18.dp
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                ReelNestContentRail(
                    title = "Latest Anime",
                    items = latest,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRail(
                    title = "Highest-Rated Anime",
                    items = highestRated,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRail(
                    title = "Anime Movies",
                    items = animeMovies,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(RN_CARD)
                        .padding(16.dp)
                ) {
                    Text(
                        text = "18+ Adult Category",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )

                    Spacer(
                        modifier = Modifier.height(8.dp)
                    )

                    Text(
                        text = "This category is separate from normal anime browsing and is hidden until age confirmation.",
                        color = Color.LightGray,
                        fontSize = 13.sp
                    )

                    Spacer(
                        modifier = Modifier.height(12.dp)
                    )

                    if (!adultConfirmed) {
                        Button(
                            onClick = {
                                adultConfirmed = true
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RN_RED
                            )
                        ) {
                            Text("I am 18 or older")
                        }
                    } else {
                        Text(
                            text = "Age confirmation accepted. No adult catalogue is connected yet.",
                            color = Color.LightGray,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReelNestAddonCard(
    addon: AddonInfo,
    onToggle: (AddonInfo, Boolean) -> Unit,
    onRefresh: (AddonInfo) -> Unit,
    onRemove: (AddonInfo) -> Unit
) {
    var showRemoveConfirmation by remember {
        mutableStateOf(false)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 7.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(RN_CARD)
            .padding(15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = addon.name,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )

                Text(
                    text = "Version ${addon.version}",
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }

            Switch(
                checked = addon.enabled,
                onCheckedChange = {
                    onToggle(addon, it)
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = RN_RED
                )
            )
        }

        if (addon.description.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = addon.description,
                color = Color.LightGray,
                fontSize = 13.sp,
                maxLines = 3
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = addon.url,
            color = Color.Gray,
            fontSize = 10.sp,
            maxLines = 2
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = {
                    onRefresh(addon)
                }
            ) {
                Text("Refresh", color = Color.White)
            }

            TextButton(
                onClick = {
                    showRemoveConfirmation = true
                }
            ) {
                Text("Remove", color = RN_RED)
            }
        }
    }

    if (showRemoveConfirmation) {
        AlertDialog(
            onDismissRequest = {
                showRemoveConfirmation = false
            },
            title = {
                Text("Remove add-on?")
            },
            text = {
                Text(
                    "Remove ${addon.name} from ReelNest?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveConfirmation = false
                        onRemove(addon)
                    }
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showRemoveConfirmation = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AddonsPage(
    addons: List<AddonInfo>,
    busy: Boolean,
    status: String,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit,
    onToggle: (AddonInfo, Boolean) -> Unit,
    onRefresh: (AddonInfo) -> Unit
) {
    var manifestUrl by remember {
        mutableStateOf("")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Text(
            text = "Add-on Manager",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(18.dp)
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(RN_CARD)
                .padding(15.dp)
        ) {
            Text(
                text = "Install Stremio Add-on",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = manifestUrl,
                onValueChange = {
                    manifestUrl = it
                },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text("Manifest URL")
                },
                placeholder = {
                    Text("https://example.com/manifest.json")
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = RN_RED,
                    unfocusedBorderColor = Color.Gray,
                    focusedLabelColor = RN_RED,
                    unfocusedLabelColor = Color.LightGray
                )
            )

            Spacer(modifier = Modifier.height(10.dp))

            Button(
                onClick = {
                    onInstall(manifestUrl)
                },
                enabled = !busy && manifestUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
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
                } else {
                    Text("Install Add-on")
                }
            }

            if (status.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = status,
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }
        }

        Text(
            text = "Installed Add-ons (${addons.size})",
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = 14.dp
            )
        )

        if (addons.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No add-ons installed yet.",
                    color = Color.LightGray
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f)
            ) {
                items(
                    items = addons,
                    key = { it.id }
                ) { addon ->
                    ReelNestAddonCard(
                        addon = addon,
                        onToggle = onToggle,
                        onRefresh = onRefresh,
                        onRemove = onRemove
                    )
                }
            }
        }
    }
}

@Composable
private fun ReelNestDetailPage(
    item: CatalogItem,
    loading: Boolean,
    onPlay: (CatalogItem) -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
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
                text = item.name,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                maxLines = 1
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                AsyncImage(
                    model = item.backdrop.ifBlank {
                        item.poster
                    },
                    contentDescription = item.name,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp),
                    contentScale = ContentScale.Crop
                )
            }

            item {
                Column(
                    modifier = Modifier.padding(18.dp)
                ) {
                    Text(
                        text = item.name,
                        color = Color.White,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = buildString {
                            if (item.year.isNotBlank()) {
                                append(item.year)
                            }

                            if (item.rating.isNotBlank()) {
                                if (isNotEmpty()) append("  •  ")
                                append("★ ${item.rating}")
                            }

                            if (item.type.isNotBlank()) {
                                if (isNotEmpty()) append("  •  ")
                                append(
                                    if (item.type == "tv") {
                                        "Series"
                                    } else {
                                        "Movie"
                                    }
                                )
                            }
                        },
                        color = Color.LightGray,
                        fontSize = 13.sp
                    )

                    Spacer(modifier = Modifier.height(15.dp))

                    Button(
                        onClick = {
                            onPlay(item)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RN_RED
                        )
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null
                        )

                        Spacer(
                            modifier = Modifier.width(6.dp)
                        )

                        Text("Find Streams")
                    }

                    if (item.overview.isNotBlank()) {
                        Spacer(
                            modifier = Modifier.height(18.dp)
                        )

                        Text(
                            text = "Overview",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Spacer(
                            modifier = Modifier.height(6.dp)
                        )

                        Text(
                            text = item.overview,
                            color = Color.LightGray,
                            fontSize = 14.sp
                        )
                    }

                    if (item.genres.isNotEmpty()) {
                        Spacer(
                            modifier = Modifier.height(15.dp)
                        )

                        Text(
                            text = "Genres: ${item.genres.joinToString(", ")}",
                            color = Color.LightGray,
                            fontSize = 13.sp
                        )
                    }

                    if (item.cast.isNotEmpty()) {
                        Spacer(
                            modifier = Modifier.height(18.dp)
                        )

                        Text(
                            text = "Cast",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )

                        item.cast.forEach { person ->
                            Text(
                                text = "${person.first} as ${person.second}",
                                color = Color.LightGray,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(
                                    vertical = 4.dp
                                )
                            )
                        }
                    }

                    if (item.trailer.isNotBlank()) {
                        Spacer(
                            modifier = Modifier.height(14.dp)
                        )

                        OutlinedButton(
                            onClick = {
                                onPlay(item.copy(
                                    trailer = item.trailer
                                ))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Trailer available")
                        }
                    }

                    if (loading) {
                        CircularProgressIndicator(
                            color = RN_RED
                        )
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ReelNestVideoPlayer(
    stream: StreamInfo,
    onClose: () -> Unit
) {
    val context = LocalContext.current

    var playerError by remember {
        mutableStateOf("")
    }

    val exoPlayer = remember(stream.url) {
        ExoPlayer.Builder(context).build().apply {
            val mediaItemBuilder = MediaItem.Builder()
                .setUri(stream.url)

            if (stream.mimeType.isNotBlank()) {
                mediaItemBuilder.setMimeType(
                    stream.mimeType
                )
            }

            if (stream.subtitles.isNotEmpty()) {
                val subtitleConfigurations =
                    stream.subtitles.mapNotNull { subtitle ->
                        if (
                            !subtitle.url.startsWith(
                                "https://",
                                true
                            ) &&
                            !subtitle.url.startsWith(
                                "http://",
                                true
                            )
                        ) {
                            null
                        } else {
                            val mime = when {
                                subtitle.url.contains(
                                    ".vtt",
                                    true
                                ) -> "text/vtt"

                                subtitle.url.contains(
                                    ".srt",
                                    true
                                ) -> "application/x-subrip"

                                subtitle.url.contains(
                                    ".ttml",
                                    true
                                ) -> "application/ttml+xml"

                                else -> "text/vtt"
                            }

                            MediaItem.SubtitleConfiguration
                                .Builder(
                                    Uri.parse(subtitle.url)
                                )
                                .setMimeType(mime)
                                .setLanguage(
                                    subtitle.language.ifBlank {
                                        "und"
                                    }
                                )
                                .setLabel(
                                    subtitle.label.ifBlank {
                                        subtitleLanguageName(
                                            subtitle.language
                                        )
                                    }
                                )
                                .setSelectionFlags(
                                    0
                                )
                                .build()
                        }
                    }

                mediaItemBuilder.setSubtitleConfigurations(
                    subtitleConfigurations
                )
            }

            setMediaItem(mediaItemBuilder.build())

            addListener(
                object : Player.Listener {
                    override fun onPlayerError(
                        error: PlaybackException
                    ) {
                        playerError = error.message
                            ?: "Playback failed."
                    }
                }
            )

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
            IconButton(onClick = onClose) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Close player",
                    tint = Color.White
                )
            }

            Text(
                text = stream.title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }

        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    player = exoPlayer
                    useController = true
                    controllerAutoShow = true
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )

        if (playerError.isNotBlank()) {
            Text(
                text = playerError,
                color = Color.White,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

private suspend fun playEpicFantasySound() =
    withContext(Dispatchers.IO) {
        val sampleRate = 22050
        val durationSeconds = 3.4
        val sampleCount = (sampleRate * durationSeconds).toInt()
        val samples = ShortArray(sampleCount)

        val frequencies = doubleArrayOf(
            65.41,
            98.00,
            130.81,
            164.81,
            196.00
        )

        for (i in samples.indices) {
            val time = i.toDouble() / sampleRate
            val progress = time / durationSeconds

            val attack = minOf(1.0, time / 0.8)
            val release = minOf(
                1.0,
                (durationSeconds - time) / 0.8
            )

            val envelope = attack * release
            var sound = 0.0

            frequencies.forEachIndexed { index, frequency ->
                val layer = kotlin.math.sin(
                    2.0 * Math.PI * frequency * time
                )

                val harmonic = kotlin.math.sin(
                    2.0 * Math.PI * frequency * 2.0 * time
                )

                val weight = 1.0 / (index + 1)

                sound += (
                    layer * 0.75 +
                        harmonic * 0.25
                    ) * weight
            }

            val normalized = sound / 2.0
            val finalSample = normalized * envelope * 0.35

            samples[i] = (
                finalSample.coerceIn(-1.0, 1.0) * 32767
            ).toInt().toShort()
        }

        var audioTrack: android.media.AudioTrack? = null

        try {
            val attributes =
                android.media.AudioAttributes.Builder()
                    .setUsage(
                        android.media.AudioAttributes.USAGE_MEDIA
                    )
                    .setContentType(
                        android.media.AudioAttributes.CONTENT_TYPE_MUSIC
                    )
                    .build()

            val format =
                android.media.AudioFormat.Builder()
                    .setEncoding(
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    )
                    .setSampleRate(sampleRate)
                    .setChannelMask(
                        android.media.AudioFormat.CHANNEL_OUT_MONO
                    )
                    .build()

            audioTrack =
                android.media.AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(
                        android.media.AudioTrack.MODE_STATIC
                    )
                    .setBufferSizeInBytes(samples.size * 2)
                    .build()

            audioTrack.write(
                samples,
                0,
                samples.size,
                android.media.AudioTrack.WRITE_BLOCKING
            )

            audioTrack.play()
            delay(3500)
        } catch (_: Exception) {
            // Sound failure must never prevent app startup.
        } finally {
            try {
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Exception) {
            }
        }
    }
    
@Composable
private fun ReelNestBrowsePage(
    page: ReelNestPage,
    onItemClick: (CatalogItem) -> Unit
) {
    var trending by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var popular by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var topRated by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    val pageTitle = when (page) {
        ReelNestPage.DISCOVER -> "Discover"
        ReelNestPage.MOVIES -> "Movies"
        ReelNestPage.SERIES -> "Series"
        else -> "Browse"
    }

    LaunchedEffect(page) {
        loading = true
        trending = emptyList()
        popular = emptyList()
        topRated = emptyList()

        try {
            coroutineScope {
                when (page) {
                    ReelNestPage.DISCOVER -> {
                        val trendingTask = async {
                            tmdbList(
                                "/trending/all/week",
                                "&include_adult=false",
                                "movie"
                            )
                        }

                        val moviesTask = async {
                            tmdbList(
                                "/movie/popular",
                                "&include_adult=false",
                                "movie"
                            )
                        }

                        val seriesTask = async {
                            tmdbList(
                                "/tv/popular",
                                "&include_adult=false",
                                "tv"
                            )
                        }

                        trending = trendingTask.await()
                        popular = moviesTask.await()
                        topRated = seriesTask.await()
                    }

                    ReelNestPage.MOVIES -> {
                        val popularTask = async {
                            tmdbList(
                                "/movie/popular",
                                "&include_adult=false",
                                "movie"
                            )
                        }

                        val ratedTask = async {
                            tmdbList(
                                "/movie/top_rated",
                                "&include_adult=false",
                                "movie"
                            )
                        }

                        popular = popularTask.await()
                        topRated = ratedTask.await()
                    }

                    ReelNestPage.SERIES -> {
                        val popularTask = async {
                            tmdbList(
                                "/tv/popular",
                                "&include_adult=false",
                                "tv"
                            )
                        }

                        val ratedTask = async {
                            tmdbList(
                                "/tv/top_rated",
                                "&include_adult=false",
                                "tv"
                            )
                        }

                        popular = popularTask.await()
                        topRated = ratedTask.await()
                    }

                    else -> Unit
                }
            }
        } catch (_: Exception) {
            // Keep the page usable if a catalogue request fails.
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Text(
            text = pageTitle,
            color = RN_RED,
            fontSize = 28.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(
                horizontal = 18.dp,
                vertical = 15.dp
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            if (page == ReelNestPage.DISCOVER) {
                item {
                    ReelNestContentRail(
                        title = "Trending This Week",
                        items = trending,
                        loading = loading,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRail(
                        title = "Popular Movies",
                        items = popular,
                        loading = loading,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRail(
                        title = "Popular Series",
                        items = topRated,
                        loading = loading,
                        onItemClick = onItemClick
                    )
                }
            } else {
                item {
                    ReelNestContentRail(
                        title = if (page == ReelNestPage.MOVIES) {
                            "Popular Movies"
                        } else {
                            "Popular Series"
                        },
                        items = popular,
                        loading = loading,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRail(
                        title = if (page == ReelNestPage.MOVIES) {
                            "Top Rated Movies"
                        } else {
                            "Top Rated Series"
                        },
                        items = topRated,
                        loading = loading,
                        onItemClick = onItemClick
                    )
                }
            }
        }
    }
}
@Composable
private fun ReelNestHomePage(
    onItemClick: (CatalogItem) -> Unit
) {
    var trending by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var popularMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var popularSeries by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    LaunchedEffect(Unit) {
        loading = true

        try {
            coroutineScope {
                val trendingTask = async {
                    tmdbList(
                        "/trending/all/week",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val moviesTask = async {
                    tmdbList(
                        "/movie/popular",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val seriesTask = async {
                    tmdbList(
                        "/tv/popular",
                        "&include_adult=false",
                        "tv"
                    )
                }

                trending = trendingTask.await()
                    .map {
                        if (it.type == "movie" || it.type == "tv") {
                            it
                        } else {
                            it.copy(type = "movie")
                        }
                    }

                popularMovies = moviesTask.await()
                popularSeries = seriesTask.await()
            }
        } catch (_: Exception) {
            // Home remains usable if a catalogue request fails.
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        Text(
            text = "ReelNest",
            color = RN_RED,
            fontSize = 28.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(
                horizontal = 18.dp,
                vertical = 15.dp
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                ReelNestContentRail(
                    title = "Trending This Week",
                    items = trending,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRail(
                    title = "Popular Movies",
                    items = popularMovies,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRail(
                    title = "Popular Series",
                    items = popularSeries,
                    loading = loading,
                    onItemClick = onItemClick
                )
            }
        }
    }
}

@Composable
private fun ReelNestSearchPage(
    onItemClick: (CatalogItem) -> Unit
) {
    var query by remember {
        mutableStateOf("")
    }

    var results by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(false)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
            .padding(16.dp)
    ) {
        Text(
            text = "Search ReelNest",
            color = Color.White,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text("Movies and series")
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = RN_RED,
                unfocusedBorderColor = Color.Gray,
                focusedLabelColor = RN_RED,
                unfocusedLabelColor = Color.LightGray
            )
        )

        Button(
            onClick = {
                loading = true
                results = emptyList()
            },
            enabled = query.isNotBlank() && !loading,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RN_RED
            )
        ) {
            Text("Search")
        }

        LaunchedEffect(loading) {
            if (loading) {
                try {
                    results = tmdbSearch(query)
                } catch (_: Exception) {
                    results = emptyList()
                } finally {
                    loading = false
                }
            }
        }

        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = RN_RED)
                }
            }

            results.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Search for a movie or series.",
                        color = Color.LightGray
                    )
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = results,
                        key = {
                            "${it.type}_${it.id}"
                        }
                    ) { result ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(RN_CARD)
                                .clickable {
                                    onItemClick(result)
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = result.poster,
                                contentDescription = result.name,
                                modifier = Modifier
                                    .width(65.dp)
                                    .height(95.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )

                            Spacer(
                                modifier = Modifier.width(12.dp)
                            )

                            Column {
                                Text(
                                    text = result.name,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    text = result.year,
                                    color = Color.LightGray,
                                    fontSize = 12.sp
                                )

                                Text(
                                    text = if (result.type == "tv") {
                                        "Series"
                                    } else {
                                        "Movie"
                                    },
                                    color = Color.LightGray,
                                    fontSize = 12.sp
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
private fun ReelNestStreamDialog(
    streams: List<StreamInfo>,
    onSelect: (StreamInfo) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Available Streams")
        },
        text = {
            if (streams.isEmpty()) {
                Text(
                    "No compatible streams were found. Check your installed add-ons."
                )
            } else {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp)
                ) {
                    LazyColumn {
                        items(
                            items = streams,
                            key = {
                                "${it.addon}_${it.title}_${it.kind}_${it.url}"
                            }
                        ) { stream ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelect(stream)
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = stream.title,
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    text = stream.addon,
                                    fontSize = 12.sp,
                                    color = Color.Gray
                                )

                                Text(
                                    text = streamStatusMessage(stream),
                                    fontSize = 11.sp,
                                    color = Color.Gray
                                )
                            }

                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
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
        Color.White,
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

private enum class ReelNestPage {
    HOME,
    DISCOVER,
    MOVIES,
    SERIES,
    SEARCH,
    ANIME,
    FRANCHISES,
    MY_LIST,
    HISTORY,
    ADDONS,
    SETTINGS
}
@Composable
private fun ReelNestAppearancePage(
    selectedTheme: String,
    selectedAccent: String,
    onThemeSelected: (String) -> Unit,
    onAccentSelected: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Text(
            text = "Appearance",
            color = Color.White,
            fontSize = 27.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "Personalise the look of ReelNest.",
            color = Color.LightGray,
            modifier = Modifier.padding(
                top = 6.dp,
                bottom = 20.dp
            )
        )

        Text(
            text = "Choose a theme",
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(12.dp))

        reelThemes.forEach { theme ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clickable {
                        onThemeSelected(theme.name)
                    },
                colors = CardDefaults.cardColors(
                    containerColor = theme.card
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.background)
                    )

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = theme.name,
                            color = if (theme.name == "Light") {
                                Color.Black
                            } else {
                                Color.White
                            },
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            text = "Background and card style",
                            color = if (theme.name == "Light") {
                                Color.DarkGray
                            } else {
                                Color.LightGray
                            },
                            fontSize = 12.sp
                        )
                    }

                    if (selectedTheme == theme.name) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Selected",
                            tint = theme.accent
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = "Accent colour",
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "Choose your preferred highlight colour.",
            color = Color.LightGray,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        accentOptions.forEach { option ->
            FilterChip(
                selected = selectedAccent == option.first,
                onClick = {
                    onAccentSelected(option.first)
                },
                label = {
                    Text(option.first)
                },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(option.second)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = "Your selections will be saved automatically.",
            color = Color.LightGray,
            fontSize = 12.sp
        )
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = android.graphics.Color.rgb(
            16,
            16,
            20
        )

        window.navigationBarColor = android.graphics.Color.rgb(
            16,
            16,
            20
        )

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
private fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appearancePrefs = remember {
    context.getSharedPreferences(
        "reelnest_appearance",
        Context.MODE_PRIVATE
    )
}

var selectedTheme by remember {
    mutableStateOf(
        appearancePrefs.getString(
            "theme",
            "Charcoal Dark"
        ) ?: "Charcoal Dark"
    )
}

var selectedAccent by remember {
    mutableStateOf(
        appearancePrefs.getString(
            "accent",
            "Red"
        ) ?: "Red"
    )
}

LaunchedEffect(selectedTheme, selectedAccent) {
    appearancePrefs.edit()
        .putString("theme", selectedTheme)
        .putString("accent", selectedAccent)
        .apply()
}
    var currentPage by remember {
        mutableStateOf(ReelNestPage.HOME)
    }

    var addons by remember {
        mutableStateOf(loadAddons(context))
    }

    var addonBusy by remember {
        mutableStateOf(false)
    }

    var addonStatus by remember {
        mutableStateOf("")
    }

    var selectedItem by remember {
        mutableStateOf<CatalogItem?>(null)
    }

    var selectedStream by remember {
        mutableStateOf<StreamInfo?>(null)
    }

    var availableStreams by remember {
        mutableStateOf<List<StreamInfo>>(emptyList())
    }

    var showStreamDialog by remember {
        mutableStateOf(false)
    }

    var detailLoading by remember {
        mutableStateOf(false)
    }

    var introFinished by remember {
        mutableStateOf(false)
    }

    var introSoundPlayed by remember {
        mutableStateOf(false)
    }

    LaunchedEffect(Unit) {
        if (!introSoundPlayed) {
            introSoundPlayed = true
            playEpicFantasySound()
        }

        delay(350)
        introFinished = true
    }

    fun updateAddonList() {
        addons = loadAddons(context)
    }

    fun selectContent(item: CatalogItem) {
        scope.launch {
            selectedItem = item
            detailLoading = true

            try {
                selectedItem = when (item.type) {
                    "tv" -> tmdbSeriesDetails(item.id)
                    "movie" -> tmdbMovieDetails(item.id)
                    else -> item
                }
            } catch (_: Exception) {
                selectedItem = item
            } finally {
                detailLoading = false
            }
        }
    }

    fun findContentStreams(item: CatalogItem) {
        scope.launch {
            detailLoading = true
            availableStreams = emptyList()

            try {
                val streams = findStreams(
                    addons,
                    item
                )

                val imdbId = item.imdbId.ifBlank {
                    resolveImdbId(item)
                }

                val mediaType = if (item.type == "tv") {
                    "series"
                } else {
                    "movie"
                }

                val subtitles = if (imdbId.isNotBlank()) {
                    collectAddonSubtitles(
                        addons,
                        item.copy(imdbId = imdbId),
                        1,
                        1
                    )
                } else {
                    emptyList()
                }

                availableStreams = streams.map {
                    it.copy(
                        subtitles = combineSubtitles(
                            it.subtitles,
                            subtitles
                        )
                    )
                }

                showStreamDialog = true
            } catch (_: Exception) {
                availableStreams = emptyList()
                showStreamDialog = true
            } finally {
                detailLoading = false
            }
        }
    }

    if (!introFinished) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(RN_DARK),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "R",
                    color = RN_RED,
                    fontSize = 100.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    text = "REELNEST",
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 5.sp
                )

                Spacer(
                    modifier = Modifier.height(20.dp)
                )

                CircularProgressIndicator(
                    color = RN_RED,
                    strokeWidth = 2.dp
                )
            }
        }

        return
    }

    BackHandler(
        enabled = selectedStream != null ||
            showStreamDialog ||
            selectedItem != null
    ) {
        when {
            selectedStream != null -> {
                selectedStream = null
            }

            showStreamDialog -> {
                showStreamDialog = false
            }

            selectedItem != null -> {
                selectedItem = null
            }
        }
    }

    when {
        selectedStream != null -> {
            ReelNestVideoPlayer(
                stream = selectedStream!!,
                onClose = {
                    selectedStream = null
                }
            )
        }

        selectedItem != null -> {
            ReelNestDetailPage(
                item = selectedItem!!,
                loading = detailLoading,
                onPlay = { item ->
                    if (item.trailer.isNotBlank()) {
                        try {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(item.trailer)
                                )
                            )
                        } catch (_: Exception) {
                        }
                    } else {
                        findContentStreams(item)
                    }
                },
                onBack = {
                    selectedItem = null
                }
            )
        }

        else -> {
            Scaffold(
                containerColor = RN_DARK,
                bottomBar = {
                    NavigationBar(
                        containerColor = Color(0xFF18181F)
                    ) {
                        NavigationBarItem(
                            selected = currentPage == ReelNestPage.HOME,
                            onClick = {
                                currentPage = ReelNestPage.HOME
                            },
                            icon = {
                                Icon(
                                    Icons.Default.Home,
                                    contentDescription = "Home"
                                )
                            },
                            label = {
                                Text("Home")
                            }
                        )

                        NavigationBarItem(
                            selected = currentPage == ReelNestPage.SEARCH,
                            onClick = {
                                currentPage = ReelNestPage.SEARCH
                            },
                            icon = {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "Search"
                                )
                            },
                            label = {
                                Text("Search")
                            }
                        )

                        NavigationBarItem(
                            selected = currentPage == ReelNestPage.ANIME,
                            onClick = {
                                currentPage = ReelNestPage.ANIME
                            },
                            icon = {
                                Icon(
                                    Icons.Default.Animation,
                                    contentDescription = "Anime"
                                )
                            },
                            label = {
                                Text("Anime")
                            }
                        )

                        NavigationBarItem(
                            selected = currentPage == ReelNestPage.FRANCHISES,
                            onClick = {
                                currentPage = ReelNestPage.FRANCHISES
                            },
                            icon = {
                                Icon(
                                    Icons.Default.Collections,
                                    contentDescription = "Franchises"
                                )
                            },
                            label = {
                                Text("Universes")
                            }
                        )

                        NavigationBarItem(
                            selected = currentPage == ReelNestPage.ADDONS,
                            onClick = {
                                currentPage = ReelNestPage.ADDONS
                                updateAddonList()
                            },
                            icon = {
                                Icon(
                                    Icons.Default.Extension,
                                    contentDescription = "Add-ons"
                                )
                            },
                            label = {
                                Text("Add-ons")
                            }
                        )
                        NavigationBarItem(
    selected = currentPage == ReelNestPage.SETTINGS,
    onClick = {
        currentPage = ReelNestPage.SETTINGS
    },
    icon = {
        Icon(
            Icons.Default.Settings,
            contentDescription = "Settings"
        )
    },
    label = {
        Text("Settings")
    }
)
                    }
                }
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    when (currentPage) {
                        ReelNestPage.HOME -> {
                            ReelNestHomePage(
                                onItemClick = ::selectContent
                            )
                        }
ReelNestPage.DISCOVER,
ReelNestPage.MOVIES,
ReelNestPage.SERIES -> {
ReelNestBrowsePage(
page = currentPage,
onItemClick = ::selectContent
    )
}

                            ReelNestPage.SEARCH -> {
                            ReelNestSearchPage(
                                onItemClick = ::selectContent
                            )
                        }

                        ReelNestPage.ANIME -> {
                            ReelNestAnimePage(
                                onItemClick = ::selectContent
                            )
                        }

                        ReelNestPage.FRANCHISES -> {
                            ReelNestFranchisePage(
                                onItemClick = ::selectContent
                            )
                        }

                        ReelNestPage.ADDONS -> {
                            AddonsPage(
                                addons = addons,
                                busy = addonBusy,
                                status = addonStatus,
                                onInstall = { url ->
                                    scope.launch {
                                        addonBusy = true
                                        addonStatus = "Installing add-on..."

                                        try {
                                            val addon = installAddon(
                                                context,
                                                url
                                            )

                                            updateAddonList()

                                            addonStatus =
                                                "${addon.name} installed successfully."
                                        } catch (error: Exception) {
                                            addonStatus =
                                                error.message
                                                    ?: "Installation failed."
                                        } finally {
                                            addonBusy = false
                                        }
                                    }
                                },
                                onRemove = { addon ->
                                    removeAddon(
                                        context,
                                        addon.id
                                    )

                                    updateAddonList()
                                    addonStatus =
                                        "${addon.name} removed."
                                },
                                onToggle = { addon, enabled ->
                                    updateAddonEnabled(
                                        context,
                                        addon.id,
                                        enabled
                                    )

                                    updateAddonList()
                                },
                                onRefresh = { addon ->
                                    scope.launch {
                                        
when (currentPage) {
    ReelNestPage.HOME -> {
        ReelNestHomePage(
            onItemClick = ::selectContent
        )
    }

    ReelNestPage.DISCOVER,
    ReelNestPage.MOVIES,
    ReelNestPage.SERIES -> {
        ReelNestBrowsePage(
            page = currentPage,
            onItemClick = ::selectContent
        )
    }

    ReelNestPage.SEARCH -> {
        ReelNestSearchPage(
            onItemClick = ::selectContent
        )
    }

    ReelNestPage.ANIME -> {
        ReelNestAnimePage(
            onItemClick = ::selectContent
        )
    }

    ReelNestPage.FRANCHISES -> {
        ReelNestFranchisePage(
            onItemClick = ::selectContent
        )
    }

    ReelNestPage.ADDONS -> {
        AddonsPage(
            addons = addons,
            busy = addonBusy,
            status = addonStatus,
            onInstall = { url ->
                scope.launch {
                    addonBusy = true
                    addonStatus = "Installing add-on..."

                    try {
                        val addon = installAddon(context, url)
                        updateAddonList()
                        addonStatus = "${addon.name} installed successfully."
                    } catch (error: Exception) {
                        addonStatus = error.message
                            ?: "Installation failed."
                    } finally {
                        addonBusy = false
                    }
                }
            },
            onRemove = { addon ->
                removeAddon(context, addon.id)
                updateAddonList()
                addonStatus = "${addon.name} removed."
            },
            onToggle = { addon, enabled ->
                updateAddonEnabled(context, addon.id, enabled)
                updateAddonList()
            },
            onRefresh = { addon ->
                scope.launch {
                    addonBusy = true
                    addonStatus = "Refreshing ${addon.name}..."

                    try {
                        refreshAddon(context, addon)
                        updateAddonList()
                        addonStatus = "${addon.name} refreshed."
                    } catch (error: Exception) {
                        addonStatus = error.message
                            ?: "Refresh failed."
                    } finally {
                        addonBusy = false
                    }
                }
            }
        )
    }

    ReelNestPage.SETTINGS -> {
        ReelNestAppearancePage(
            selectedTheme = selectedTheme,
            selectedAccent = selectedAccent,
            onThemeSelected = {
                selectedTheme = it
            },
            onAccentSelected = {
                selectedAccent = it
            }
        )
    }

    ReelNestPage.MY_LIST,
    ReelNestPage.HISTORY -> {
        ReelNestHomePage(
            onItemClick = ::selectContent
        )
    }
}


                }
            }
        }
    }

    if (showStreamDialog) {
        ReelNestStreamDialog(
            streams = availableStreams,
            onSelect = { stream ->
                showStreamDialog = false

                when {
                    canPlayDirectly(stream) -> {
                        selectedStream = stream
                    }

                    streamRequiresExternalApp(stream) -> {
                        openExternalStream(
                            context,
                            stream
                        )
                    }

                    streamRequiresTorrentEngine(stream) -> {
                        availableStreams = availableStreams
                    }
                }
            },
            onDismiss = {
                showStreamDialog = false
            }
        )
    }
}

