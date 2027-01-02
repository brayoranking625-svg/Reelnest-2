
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
import androidx.compose.foundation.lazy.grid.*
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
    val connection =
        URL(address).openConnection() as HttpURLConnection

    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true

        connection.setRequestProperty(
            "User-Agent",
            "ReelNest/1.9.4 Android"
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
    val connection =
        URL(address).openConnection() as HttpURLConnection

    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true

        connection.setRequestProperty(
            "User-Agent",
            "ReelNest/1.9.4 Android"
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
        genres = genres,
        imdbId = safeString(json, "imdb_id")
    )
}

private suspend fun resolveTmdbImdbId(
    mediaType: String,
    tmdbId: String
): String = withContext(Dispatchers.IO) {
    if (tmdbId.isBlank()) return@withContext ""

    val endpoint = when (mediaType.lowercase()) {
        "movie" -> "/movie/$tmdbId/external_ids"
        "tv" -> "/tv/$tmdbId/external_ids"
        else -> return@withContext ""
    }

    try {
        val response = requestJson(
            tmdbAddress(endpoint)
        )

        safeString(response, "imdb_id")
    } catch (_: Exception) {
        ""
    }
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

    val imdbId = resolveTmdbImdbId(
        "movie",
        movieId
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
        trailer = trailer,
        imdbId = imdbId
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

    val imdbId = resolveTmdbImdbId(
        "tv",
        seriesId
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
        trailer = trailer,
        imdbId = imdbId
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

        val title = safeString(
            item,
            "title",
            safeString(item, "description", "Available stream")
        )

        val url = safeString(item, "url")
        val externalUrl = safeString(item, "externalUrl")
        val infoHash = safeString(item, "infoHash")
        val fileIdx = item.optInt("fileIdx", -1)

        val behaviorHints = item.optJSONObject("behaviorHints")

        val mimeType = safeString(
            item,
            "mimeType",
            safeString(
                behaviorHints ?: JSONObject(),
                "mimeType"
            )
        )

        val subtitles = mutableListOf<SubtitleInfo>()
        val subtitleArray = item.optJSONArray("subtitles")

        if (subtitleArray != null) {
            for (j in 0 until subtitleArray.length()) {
                val subtitle = subtitleArray.optJSONObject(j)
                    ?: continue

                val subtitleUrl = safeString(subtitle, "url")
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
                            "lang",
                            safeString(subtitle, "language")
                        ),
                        label = safeString(
                            subtitle,
                            "label",
                            safeString(subtitle, "name")
                        )
                    )
                )
            }
        }

        val streamUrl = when {
            url.isNotBlank() -> url

            infoHash.isNotBlank() -> {
                val index = if (fileIdx >= 0) {
                    "&fileIdx=$fileIdx"
                } else {
                    ""
                }

                "magnet:?xt=urn:btih:$infoHash$index"
            }

            else -> ""
        }

        if (streamUrl.isBlank() && externalUrl.isBlank()) {
            continue
        }

        streams.add(
            StreamInfo(
                addon = addonName,
                title = title,
                url = streamUrl,
                kind = safeString(
                    item,
                    "type",
                    "direct"
                ),
                externalUrl = externalUrl,
                mimeType = mimeType,
                behaviorHints = behaviorHints,
                subtitles = subtitles
            )
        )
    }

    return streams
}

private suspend fun discoverAddonStreams(
    addon: AddonInfo,
    mediaType: String,
    contentId: String
): List<StreamInfo> = withContext(Dispatchers.IO) {
    if (!addon.enabled) return@withContext emptyList()

    try {
        val manifest = readAddonManifest(addon)

        if (
            manifest.resources.isNotEmpty() &&
            "stream" !in manifest.resources
        ) {
            return@withContext emptyList()
        }

        val type = when (mediaType.lowercase()) {
            "series", "tv" -> "series"
            else -> "movie"
        }

        if (
            manifest.types.isNotEmpty() &&
            type !in manifest.types
        ) {
            return@withContext emptyList()
        }

        val endpoint = buildAddonEndpoint(
            addon,
            "stream",
            type,
            contentId
        )

        val response = requestJson(endpoint)

        parseStremioStreams(
            response,
            manifest.name
        )
    } catch (_: Exception) {
        emptyList()
    }
}

private suspend fun discoverAllStreams(
    context: Context,
    mediaType: String,
    contentId: String
): List<StreamInfo> = withContext(Dispatchers.IO) {
    val addons = loadAddons(context).filter {
        it.enabled
    }

    val results = mutableListOf<StreamInfo>()

    for (addon in addons) {
        try {
            results.addAll(
                discoverAddonStreams(
                    addon,
                    mediaType,
                    contentId
                )
            )
        } catch (_: Exception) {
            // One unavailable add-on must not stop others.
        }
    }

    results.distinctBy {
        it.url.ifBlank { it.externalUrl }
    }
}

private fun saveMyList(
    context: Context,
    items: List<CatalogItem>
) {
    val array = JSONArray()

    items.forEach { item ->
        val json = JSONObject().apply {
            put("id", item.id)
            put("type", item.type)
            put("name", item.name)
            put("year", item.year)
            put("poster", item.poster)
            put("backdrop", item.backdrop)
            put("overview", item.overview)
            put("rating", item.rating)
            put("genres", JSONArray(item.genres))
            put("imdbId", item.imdbId)
        }

        array.put(json)
    }

    preferences(context)
        .edit()
        .putString("my_list", array.toString())
        .apply()
}

private fun loadMyList(
    context: Context
): List<CatalogItem> {
    val raw = preferences(context)
        .getString("my_list", null)
        ?: return emptyList()

    return try {
        val array = JSONArray(raw)
        val items = mutableListOf<CatalogItem>()

        for (i in 0 until array.length()) {
            val json = array.optJSONObject(i) ?: continue

            val genres = mutableListOf<String>()
            val genreArray = json.optJSONArray("genres")

            if (genreArray != null) {
                for (j in 0 until genreArray.length()) {
                    genres.add(genreArray.optString(j))
                }
            }

            items.add(
                CatalogItem(
                    id = safeString(json, "id"),
                    type = safeString(json, "type", "movie"),
                    name = safeString(json, "name"),
                    year = safeString(json, "year"),
                    poster = safeString(json, "poster"),
                    backdrop = safeString(json, "backdrop"),
                    overview = safeString(json, "overview"),
                    rating = safeString(json, "rating"),
                    genres = genres,
                    imdbId = safeString(json, "imdbId")
                )
            )
        }

        items
    } catch (_: Exception) {
        emptyList()
    }
}

private fun addToMyList(
    context: Context,
    item: CatalogItem
): Boolean {
    val current = loadMyList(context).toMutableList()

    val alreadySaved = current.any {
        it.id == item.id && it.type == item.type
    }

    if (alreadySaved) {
        current.removeAll {
            it.id == item.id && it.type == item.type
        }
    } else {
        current.add(0, item)
    }

    saveMyList(context, current)
    return !alreadySaved
}

private fun isInMyList(
    context: Context,
    item: CatalogItem
): Boolean {
    return loadMyList(context).any {
        it.id == item.id && it.type == item.type
    }
}

private fun saveWatchHistory(
    context: Context,
    item: CatalogItem,
    season: Int = 0,
    episode: Int = 0,
    position: Long = 0L,
    duration: Long = 0L
) {
    val history = loadWatchHistory(context).toMutableList()

    history.removeAll {
        it.item.id == item.id &&
            it.item.type == item.type &&
            it.season == season &&
            it.episode == episode
    }

    history.add(
        0,
        WatchHistoryEntry(
            item = item,
            season = season,
            episode = episode,
            position = position,
            duration = duration,
            watchedAt = System.currentTimeMillis()
        )
    )

    val limited = history.take(100)
    val array = JSONArray()

    limited.forEach { entry ->
        val json = JSONObject().apply {
            put("id", entry.item.id)
            put("type", entry.item.type)
            put("name", entry.item.name)
            put("year", entry.item.year)
            put("poster", entry.item.poster)
            put("backdrop", entry.item.backdrop)
            put("overview", entry.item.overview)
            put("rating", entry.item.rating)
            put("imdbId", entry.item.imdbId)
            put("season", entry.season)
            put("episode", entry.episode)
            put("position", entry.position)
            put("duration", entry.duration)
            put("watchedAt", entry.watchedAt)
        }

        array.put(json)
    }

    preferences(context)
        .edit()
        .putString("watch_history", array.toString())
        .apply()
}

private data class WatchHistoryEntry(
    val item: CatalogItem,
    val season: Int,
    val episode: Int,
    val position: Long,
    val duration: Long,
    val watchedAt: Long
)

private fun loadWatchHistory(
    context: Context
): List<WatchHistoryEntry> {
    val raw = preferences(context)
        .getString("watch_history", null)
        ?: return emptyList()

    return try {
        val array = JSONArray(raw)
        val history = mutableListOf<WatchHistoryEntry>()

        for (i in 0 until array.length()) {
            val json = array.optJSONObject(i) ?: continue

            val item = CatalogItem(
                id = safeString(json, "id"),
                type = safeString(json, "type", "movie"),
                name = safeString(json, "name"),
                year = safeString(json, "year"),
                poster = safeString(json, "poster"),
                backdrop = safeString(json, "backdrop"),
                overview = safeString(json, "overview"),
                rating = safeString(json, "rating"),
                imdbId = safeString(json, "imdbId")
            )

            history.add(
                WatchHistoryEntry(
                    item = item,
                    season = json.optInt("season", 0),
                    episode = json.optInt("episode", 0),
                    position = json.optLong("position", 0L),
                    duration = json.optLong("duration", 0L),
                    watchedAt = json.optLong("watchedAt", 0L)
                )
            )
        }

        history.sortedByDescending {
            it.watchedAt
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun clearWatchHistory(context: Context) {
    preferences(context)
        .edit()
        .remove("watch_history")
        .apply()
}

private fun savePlaybackPosition(
    context: Context,
    item: CatalogItem,
    position: Long,
    duration: Long
) {
    val key = "playback_${item.type}_${item.id}"

    preferences(context)
        .edit()
        .putLong("${key}_position", position)
        .putLong("${key}_duration", duration)
        .apply()
}

private fun getPlaybackPosition(
    context: Context,
    item: CatalogItem
): Long {
    val key = "playback_${item.type}_${item.id}"

    return preferences(context)
        .getLong("${key}_position", 0L)
}

private fun clearPlaybackPosition(
    context: Context,
    item: CatalogItem
) {
    val key = "playback_${item.type}_${item.id}"

    preferences(context)
        .edit()
        .remove("${key}_position")
        .remove("${key}_duration")
        .apply()
}

@Composable
private fun ReelNestBackground(
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK),
        content = content
    )
}

@Composable
private fun ReelNestHeader(
    title: String,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )

            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }
        }

        Row(content = actions)
    }
}

@Composable
private fun ReelNestPoster(
    item: CatalogItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .width(118.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(RN_CARD)
        ) {
            if (item.poster.isNotBlank()) {
                AsyncImage(
                    model = item.poster,
                    contentDescription = item.name,

                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.Movie,
                    contentDescription = null,
                    tint = Color.Gray,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                )
            }

            if (item.rating.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = null,
                        tint = Color(0xFFFFC107),
                        modifier = Modifier.size(12.dp)
                    )

                    Text(
                        text = item.rating,
                        color = Color.White,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Text(
            text = item.name,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2
        )

        if (item.year.isNotBlank()) {
            Text(
                text = item.year,
                color = Color.Gray,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun ReelNestContentRow(
    title: String,
    items: List<CatalogItem>,
    onItemClick: (CatalogItem) -> Unit,
    onSeeAll: (() -> Unit)? = null
) {
    if (items.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )

            if (onSeeAll != null) {
                TextButton(onClick = onSeeAll) {
                    Text(
                        "See all",
                        color = RN_RED
                    )
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                items = items,
                key = {
                    "${it.type}_${it.id}"
                }
            ) { item ->
                ReelNestPoster(
                    item = item,
                    onClick = {
                        onItemClick(item)
                    }
                )
            }
        }
    }
}

@Composable
private fun ReelNestHero(
    item: CatalogItem?,
    onPlay: (CatalogItem) -> Unit,
    onDetails: (CatalogItem) -> Unit
) {
    if (item == null) return

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(420.dp)
    ) {
        val image = item.backdrop.ifBlank {
            item.poster
        }

        if (image.isNotBlank()) {
            AsyncImage(
                model = image,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            RN_DARK.copy(alpha = 0.55f),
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
                text = item.name,
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2
            )

            if (item.year.isNotBlank()) {
                Text(
                    text = item.year,
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
            }

            if (item.overview.isNotBlank()) {
                Text(
                    text = item.overview,
                    color = Color.LightGray,
                    fontSize = 12.sp,
                    maxLines = 3,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        onPlay(item)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RN_RED
                    )
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Text("Watch")
                }

                }

                OutlinedButton(
                    onClick = {
                        onDetails(item)
                    }
                ) 
                    Text(
                        "More info",
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun ReelNestLoading(
    message: String = "Loading ReelNest..."
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(
            color = RN_RED
        )

        Spacer(Modifier.height(12.dp))

        Text(
            message,
            color = Color.LightGray,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun ReelNestEmptyState(
    title: String,
    description: String = "",
    actionText: String = "",
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Default.MovieFilter,
            contentDescription = null,
            tint = Color.Gray,
            modifier = Modifier.size(48.dp)
        )

        Spacer(Modifier.height(12.dp))

        Text(
            title,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp
        )

        if (description.isNotBlank()) {
            Text(
                description,
                color = Color.Gray,
                fontSize = 12.sp
            )
        }

        if (onAction != null && actionText.isNotBlank()) {
            Spacer(Modifier.height(12.dp))

            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = RN_RED
                )
            ) {
                Text(actionText)
            }
        }
    }
}

@Composable
private fun ReelNestBottomNavigation(
    currentPage: String,
    onNavigate: (String) -> Unit
) {
    val destinations = listOf(
        "HOME" to Icons.Default.Home,
        "DISCOVER" to Icons.Default.Explore,
        "SEARCH" to Icons.Default.Search,
        "MY_LIST" to Icons.Default.Bookmark,
        "SETTINGS" to Icons.Default.Settings
    )

    NavigationBar(
        containerColor = Color(0xFF18181F),
        contentColor = Color.White
    ) {
        destinations.forEach { (page, icon) ->
            NavigationBarItem(
                selected = currentPage == page,
                onClick = {
                    onNavigate(page)
                },
                icon = {
                    Icon(
                        icon,
                        contentDescription = page
                    )
                },
                label = {
                    Text(
                        page.replace("_", " "),
                        fontSize = 9.sp
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = RN_RED,
                    selectedTextColor = RN_RED,
                    indicatorColor = RN_RED.copy(alpha = 0.15f),
                    unselectedIconColor = Color.Gray,
                    unselectedTextColor = Color.Gray
                )
            )
        }
    }
}

@Composable
private fun ReelNestSectionTitle(
    title: String,
    subtitle: String = ""
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 8.dp
            )
    ) {
        Text(
            title,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 21.sp
        )

        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                color = Color.Gray,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun ReelNestCategoryChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(text)
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = RN_RED,
            selectedLabelColor = Color.White,
            containerColor = RN_CARD,
            labelColor = Color.LightGray
        )
    )
}

@Composable
private fun ReelNestCatalogGrid(
    items: List<CatalogItem>,
    onItemClick: (CatalogItem) -> Unit
) {
    if (items.isEmpty()) {
        ReelNestEmptyState(
            title = "No titles available",
            description = "Try refreshing or check your connection."
        )
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 112.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        items(
            items = items,
            key = {
                "${it.type}_${it.id}"
            }
        ) { item ->
            ReelNestPoster(
                item = item,
                onClick = {
                    onItemClick(item)
                }
            )
        }
    }
}

private val MARVEL_COLLECTION_IDS = listOf(
    "86311",
    "131292"
)

private val MIDDLE_EARTH_SEARCHES = listOf(
    "The Lord of the Rings",
    "The Hobbit"
)

private val NARNIA_SEARCHES = listOf(
    "The Chronicles of Narnia"
)

@Composable
private fun AnimeHubScreen(
    onItemClick: (CatalogItem) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    var latestAnime by remember {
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

    var error by remember {
        mutableStateOf("")
    }

    var showAdultCategory by remember {
        mutableStateOf(false)
    }

    var showAdultContent by remember {
        mutableStateOf(false)
    }

    var adultConfirmed by remember {
        mutableStateOf(
            preferences(context).getBoolean(
                "adult_age_confirmed",
                false
            )
        )
    }

    LaunchedEffect(Unit) {
        loading = true
        error = ""

        try {
            coroutineScope {
                val latest = async {
                    tmdbAnimeLatest()
                }

                val rated = async {
                    tmdbAnimeHighestRated()
                }

                val movies = async {
                    tmdbAnimeMovies()
                }

                latestAnime = latest.await()
                highestRated = rated.await()
                animeMovies = movies.await()
            }
        } catch (exception: Exception) {
            error = exception.message ?: "Unable to load anime."
        }

        loading = false
    }

    if (showAdultContent) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RN_DARK)
        ) {
            ReelNestHeader(
                title = "18+ Anime",
                subtitle = "Adults-only category",
                onBack = {
                    showAdultContent = false
                }
            )

            ReelNestEmptyState(
                title = "Adult catalogue unavailable",
                description = "The current ReelNest build does not have a configured provider for this category. Your normal anime catalogue remains available."
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RN_DARK)
        ) {
            ReelNestHeader(
                title = "Anime Hub",
                subtitle = "Explore anime series and movies",
                onBack = onBack
            )

            if (loading) {
                ReelNestLoading("Loading Anime Hub...")
            } else if (error.isNotBlank() && latestAnime.isEmpty()) {
                ReelNestEmptyState(
                    title = "Anime could not load",
                    description = error,
                    actionText = "Retry",
                    onAction = {
                        loading = true
                        error = ""
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        ReelNestContentRow(
                            title = "Latest Anime",
                            items = latestAnime,
                            onItemClick = onItemClick
                        )
                    }

                    item {
                        ReelNestContentRow(
                            title = "Highest-Rated Anime",
                            items = highestRated,
                            onItemClick = onItemClick
                        )
                    }

                    item {
                        ReelNestContentRow(
                            title = "Anime Movies",
                            items = animeMovies,
                            onItemClick = onItemClick
                        )
                    }

                    item {
                        ReelNestSectionTitle(
                            title = "Adults Only",
                            subtitle = "Separate 18+ category"
                        )

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = RN_CARD
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Text(
                                    "18+ Content",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )

                                Spacer(Modifier.height(6.dp))

                                Text(
                                    "This category is hidden by default and is separate from normal anime browsing.",
                                    color = Color.LightGray,
                                    fontSize = 12.sp
                                )

                                Spacer(Modifier.height(12.dp))

                                Button(
                                    onClick = {
                                        if (adultConfirmed) {
                                            showAdultContent = true
                                        } else {
                                            showAdultCategory = true
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RN_RED
                                    )
                                ) {
                                    Text("Open 18+ category")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdultCategory) {
        AlertDialog(
            onDismissRequest = {
                showAdultCategory = false
            },
            containerColor = RN_CARD,
            title = {
                Text(
                    "Age confirmation",
                    color = Color.White
                )
            },
            text = {
                Text(
                    "This separate category is intended only for adults aged 18 or older. Do you confirm that you are at least 18?",
                    color = Color.LightGray
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        adultConfirmed = true

                        preferences(context)
                            .edit()
                            .putBoolean(
                                "adult_age_confirmed",
                                true
                            )
                            .apply()

                        showAdultCategory = false
                        showAdultContent = true
                    }
                ) {
                    Text(
                        "I am 18+",
                        color = RN_RED
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAdultCategory = false
                    }
                ) {
                    Text(
                        "Cancel",
                        color = Color.LightGray
                    )
                }
            }
        )
    }
}

@Composable
private fun FranchiseScreen(
    onItemClick: (CatalogItem) -> Unit,
    onBack: () -> Unit
) {
    var marvelMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var marvelShows by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var middleEarth by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var narnia by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    var error by remember {
        mutableStateOf("")
    }

    LaunchedEffect(Unit) {
        loading = true
        error = ""

        try {
            coroutineScope {
                val marvel = async {
                    tmdbList(
                        "/discover/movie",
                        "&with_companies=420&sort_by=popularity.desc",
                        "movie"
                    )
                }

                val marvelTv = async {
                    tmdbList(
                        "/discover/tv",
                        "&with_companies=420&sort_by=popularity.desc",
                        "tv"
                    )
                }

                val lotr = async {
                    tmdbFranchiseSearch(
                        "The Lord of the Rings",
                        "movie"
                    )
                }

                val hobbit = async {
                    tmdbFranchiseSearch(
                        "The Hobbit",
                        "movie"
                    )
                }

                val narniaResults = async {
                    tmdbFranchiseSearch(
                        "The Chronicles of Narnia",
                        "movie"
                    )
                }

                marvelMovies = marvel.await()
                marvelShows = marvelTv.await()

                middleEarth = (
                    lotr.await() + hobbit.await()
                ).distinctBy {
                    it.id
                }

                narnia = narniaResults.await()
                    .distinctBy {
                        it.id
                    }
            }
        } catch (exception: Exception) {
            error = exception.message
                ?: "Unable to load franchises."
        }

        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Franchises",
            subtitle = "Explore cinematic universes",
            onBack = onBack
        )

        if (loading) {
            ReelNestLoading("Loading collections...")
        } else if (
            error.isNotBlank() &&
            marvelMovies.isEmpty() &&
            middleEarth.isEmpty()
        ) {
            ReelNestEmptyState(
                title = "Collections unavailable",
                description = error
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    ReelNestContentRow(
                        title = "Marvel Movies",
                        items = marvelMovies,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRow(
                        title = "Marvel Series",
                        items = marvelShows,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRow(
                        title = "The Lord of the Rings & Middle-earth",
                        items = middleEarth,
                        onItemClick = onItemClick
                    )
                }

                item {
                    ReelNestContentRow(
                        title = "The Chronicles of Narnia",
                        items = narnia,
                        onItemClick = onItemClick
                    )
                }
            }
        }
    }
}

@Composable
private fun ReelNestDetailScreen(
    item: CatalogItem,
    context: Context,
    onBack: () -> Unit,
    onPlay: (CatalogItem) -> Unit
) {
    var details by remember(item.id) {
        mutableStateOf(item)
    }

    var loading by remember(item.id) {
        mutableStateOf(true)
    }

    var saved by remember(item.id) {
        mutableStateOf(isInMyList(context, item))
    }

    var seasons by remember {
        mutableStateOf<List<SeasonInfo>>(emptyList())
    }

    var selectedSeason by remember {
        mutableIntStateOf(1)
    }

    var episodes by remember {
        mutableStateOf<List<EpisodeInfo>>(emptyList())
    }

    LaunchedEffect(item.id, item.type) {
        loading = true

        try {
            details = if (item.type == "tv") {
                tmdbSeriesDetails(item.id)
            } else {
                tmdbMovieDetails(item.id)
            }

            if (item.type == "tv") {
                val response = requestJson(
                    tmdbAddress("/tv/${item.id}")
                )

                val seasonArray =
                    response.optJSONArray("seasons")

                val parsedSeasons = mutableListOf<SeasonInfo>()

                if (seasonArray != null) {
                    for (i in 0 until seasonArray.length()) {
                        val season =
                            seasonArray.optJSONObject(i) ?: continue

                        val number = season.optInt("season_number")

                        if (number == 0) continue

                        parsedSeasons.add(
                            SeasonInfo(
                                number = number,
                                name = safeString(
                                    season,
                                    "name",
                                    "Season $number"
                                ),
                                episodeCount = season.optInt(
                                    "episode_count"
                                )
                            )
                        )
                    }
                }

                seasons = parsedSeasons
                selectedSeason = parsedSeasons.firstOrNull()
                    ?.number ?: 1
            }
        } catch (_: Exception) {
            details = item
        }

        loading = false
    }

    LaunchedEffect(item.id, item.type, selectedSeason) {
        if (item.type != "tv") return@LaunchedEffect

        try {
            val response = requestJson(
                tmdbAddress(
                    "/tv/${item.id}/season/$selectedSeason"
                )
            )

            val array = response.optJSONArray("episodes")
                ?: JSONArray()

            val parsed = mutableListOf<EpisodeInfo>()

            for (i in 0 until array.length()) {
                val episode = array.optJSONObject(i) ?: continue

                parsed.add(
                    EpisodeInfo(
                        number = episode.optInt("episode_number"),
                        name = safeString(
                            episode,
                            "name",
                            "Episode"
                        ),
                        overview = safeString(episode, "overview"),
                        still = tmdbImage(
                            episode.optString("still_path")
                        ),
                        rating = String.format(
                            java.util.Locale.US,
                            "%.1f",
                            episode.optDouble("vote_average")
                        )
                    )
                )
            }

            episodes = parsed
        } catch (_: Exception) {
            episodes = emptyList()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Details",
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = {
                        saved = addToMyList(context, item)
                    }
                ) {
                    Icon(
                        if (saved) {
                            Icons.Default.Bookmark
                        } else {
                            Icons.Default.BookmarkBorder
                        },
                        contentDescription = "My List",
                        tint = RN_RED
                    )
                }
            }
        )

        if (loading) {
            ReelNestLoading("Loading details...")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp)
                    ) {
                        val image = details.backdrop.ifBlank {
                            details.poster
                        }

                        if (image.isNotBlank()) {
                            AsyncImage(
                                model = image,
                                contentDescription = details.name,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            details.name,
                            color = Color.White,
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            "${details.year}  •  ${details.type.uppercase()}  •  ★ ${details.rating}",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )

                        Spacer(Modifier.height(12.dp))

                        Text(
                            details.overview.ifBlank {
                                "No description available."
                            },
                            color = Color.LightGray,
                            fontSize = 14.sp
                        )

                        Spacer(Modifier.height(16.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    onPlay(details)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RN_RED
                                )
                            ) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = null
                                )
                                Text("Watch now")
                            }

                            OutlinedButton(
                                onClick = {
                                    saved = addToMyList(context, item)
                                }
                            ) {
                                Icon(
                                    Icons.Default.Bookmark,
                                    contentDescription = null
                                )
                                Text(
                                    if (saved) "Saved" else "My List"
                                )
                            }
                        }

                        if (details.imdbId.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))

                            OutlinedButton(
                                onClick = {
                                    val imdbUrl =
                                        "https://www.imdb.com/title/${details.imdbId}/"

                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(imdbUrl)
                                        )
                                    )
                                }
                            ) {
                                Text("View on IMDb")
                            }
                        }

                        if (details.trailer.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))

                            OutlinedButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(details.trailer)
                                        )
                                    )
                                }
                            ) {
                                Icon(
                                    Icons.Default.PlayCircle,
                                    contentDescription = null
                                )
                                Text("Watch trailer")
                            }
                        }
                    }
                }

                if (details.cast.isNotEmpty()) {
                    item {
                        ReelNestSectionTitle(
                            "Cast",
                            "Featured actors and characters"
                        )

                        details.cast.forEach { (name, character) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = 16.dp,
                                        vertical = 6.dp
                                    )
                            ) {
                                Column {
                                    Text(
                                        name,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )

                                    Text(
                                        character,
                                        color = Color.Gray,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }

                if (item.type == "tv") {
                    item {
                        ReelNestSectionTitle(
                            "Seasons",
                            "Choose a season"
                        )

                        LazyRow(
                            contentPadding = PaddingValues(
                                horizontal = 16.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(seasons) { season ->
                                ReelNestCategoryChip(
                                    text = season.name,
                                    selected = selectedSeason == season.number,
                                    onClick = {
                                        selectedSeason = season.number
                                    }
                                )
                            }
                        }
                    }

                    item {
                        ReelNestSectionTitle(
                            "Episodes",
                            "Season $selectedSeason"
                        )
                    }

                    items(episodes) { episode ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = 16.dp,
                                    vertical = 6.dp
                                )
                                .clickable {
                                    onPlay(details)
                                },
                            colors = CardDefaults.cardColors(
                                containerColor = RN_CARD
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (episode.still.isNotBlank()) {
                                    AsyncImage(
                                        model = episode.still,
                                        contentDescription = episode.name,
                                        modifier = Modifier
                                            .size(110.dp, 65.dp)
                                            .clip(
                                                RoundedCornerShape(8.dp)
                                            ),
                                        contentScale = ContentScale.Crop
                                    )
                                }

                                Spacer(Modifier.width(12.dp))

                                Column(
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        "${episode.number}. ${episode.name}",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )

                                    Text(
                                        episode.overview,
                                        color = Color.Gray,
                                        fontSize = 11.sp,
                                        maxLines = 2
                                    )
                                }

                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Play episode",
                                    tint = RN_RED
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ReelNestPlayerScreen(
    item: CatalogItem,
    stream: StreamInfo,
    context: Context,
    onBack: () -> Unit,
    onNextEpisode: (() -> Unit)? = null
) {
    val player = remember {
        ExoPlayer.Builder(context).build()
    }

    var playerError by remember {
        mutableStateOf("")
    }

    var buffering by remember {
        mutableStateOf(true)
    }

    var playbackPosition by remember {
        mutableLongStateOf(
            getPlaybackPosition(context, item)
        )
    }

    var playbackDuration by remember {
        mutableLongStateOf(0L)
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playerError = error.message
                    ?: "Playback failed."
            }

            override fun onPlaybackStateChanged(
                playbackState: Int
            ) {
                buffering =
                    playbackState == Player.STATE_BUFFERING

                if (playbackState == Player.STATE_ENDED) {
                    clearPlaybackPosition(context, item)
                    onNextEpisode?.invoke()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    playerError = ""
                }
            }
        }

        player.addListener(listener)

        onDispose {
            playbackPosition = player.currentPosition
            playbackDuration = player.duration.coerceAtLeast(0L)

            savePlaybackPosition(
                context,
                item,
                playbackPosition,
                playbackDuration
            )

            saveWatchHistory(
                context,
                item,
                position = playbackPosition,
                duration = playbackDuration
            )

            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(stream.url) {
        if (stream.url.isBlank()) {
            playerError = "This stream has no playable URL."
            buffering = false
            return@LaunchedEffect
        }

        try {
            val mediaItem = MediaItem.Builder()
                .setUri(stream.url)
                .apply {
                    if (stream.mimeType.isNotBlank()) {
                        setMimeType(stream.mimeType)
                    }
                }
                .build()

            player.setMediaItem(mediaItem)
            player.prepare()

            if (playbackPosition > 0L) {
                player.seekTo(playbackPosition)
            }

            player.playWhenReady = true
        } catch (exception: Exception) {
            playerError = exception.message
                ?: "Unable to start playback."
        }
    }

    BackHandler {
        onBack()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = true
                    controllerAutoShow = true
                    setShowBuffering(
                        PlayerView.SHOW_BUFFERING_ALWAYS
                    )
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (buffering) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = RN_RED
            )
        }

        if (playerError.isNotBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    playerError,
                    color = Color.White
                )

                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = {
                        playerError = ""
                        player.prepare()
                        player.play()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RN_RED
                    )
                ) {
                    Text("Retry")
                }
            }
        }

        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .background(
                    Color.Black.copy(alpha = 0.5f),
                    CircleShape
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

private data class ReelNestSettings(
    val autoplay: Boolean = true,
    val subtitlesEnabled: Boolean = true,
    val subtitleLanguage: String = "English",
    val subtitleSize: Float = 20f,
    val playbackQuality: String = "Auto",
    val accent: String = "Red",
    val darkMode: Boolean = true
)

private fun loadReelNestSettings(
    context: Context
): ReelNestSettings {
    val prefs = preferences(context)

    return ReelNestSettings(
        autoplay = prefs.getBoolean("autoplay", true),
        subtitlesEnabled = prefs.getBoolean(
            "subtitles_enabled",
            true
        ),
        subtitleLanguage = prefs.getString(
            "subtitle_language",
            "English"
        ) ?: "English",
        subtitleSize = prefs.getFloat(
            "subtitle_size",
            20f
        ),
        playbackQuality = prefs.getString(
            "playback_quality",
            "Auto"
        ) ?: "Auto",
        accent = prefs.getString(
            "accent",
            "Red"
        ) ?: "Red",
        darkMode = prefs.getBoolean(
            "dark_mode",
            true
        )
    )
}

private fun saveReelNestSetting(
    context: Context,
    key: String,
    value: Any
) {
    val editor = preferences(context).edit()

    when (value) {
        is Boolean -> editor.putBoolean(key, value)
        is String -> editor.putString(key, value)
        is Float -> editor.putFloat(key, value)
        is Int -> editor.putInt(key, value)
        is Long -> editor.putLong(key, value)
    }

    editor.apply()
}

@Composable
private fun ReelNestSettingsScreen(
    context: Context,
    onBack: () -> Unit
) {
    var settings by remember {
        mutableStateOf(loadReelNestSettings(context))
    }

    fun updateSettings(updated: ReelNestSettings) {
        settings = updated

        saveReelNestSetting(context, "autoplay", updated.autoplay)
        saveReelNestSetting(
            context,
            "subtitles_enabled",
            updated.subtitlesEnabled
        )
        saveReelNestSetting(
            context,
            "subtitle_language",
            updated.subtitleLanguage
        )
        saveReelNestSetting(
            context,
            "subtitle_size",
            updated.subtitleSize
        )
        saveReelNestSetting(
            context,
            "playback_quality",
            updated.playbackQuality
        )
        saveReelNestSetting(context, "accent", updated.accent)
        saveReelNestSetting(
            context,
            "dark_mode",
            updated.darkMode
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Settings",
            subtitle = "Customize ReelNest",
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp)
        ) {
            item {
                ReelNestSectionTitle(
                    "Appearance",
                    "Personalize the app"
                )

                SettingSwitch(
                    title = "Dark appearance",
                    description = "Use the dark ReelNest interface",
                    checked = settings.darkMode,
                    onCheckedChange = {
                        updateSettings(
                            settings.copy(darkMode = it)
                        )
                    }
                )

                Text(
                    "Accent colour",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Red", "Blue", "Purple", "Green").forEach {
                        ReelNestCategoryChip(
                            text = it,
                            selected = settings.accent == it,
                            onClick = {
                                updateSettings(
                                    settings.copy(accent = it)
                                )
                            }
                        )
                    }
                }
            }

            item {
                Spacer(Modifier.height(20.dp))

                ReelNestSectionTitle(
                    "Playback",
                    "Video playback preferences"
                )

                SettingSwitch(
                    title = "Autoplay",
                    description = "Automatically continue playback",
                    checked = settings.autoplay,
                    onCheckedChange = {
                        updateSettings(
                            settings.copy(autoplay = it)
                        )
                    }
                )

                Text(
                    "Playback quality",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                Column {
                    listOf(
                        "Auto",
                        "1080p",
                        "720p",
                        "480p"
                    ).forEach { quality ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    updateSettings(
                                        settings.copy(
                                            playbackQuality = quality
                                        )
                                    )
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.playbackQuality == quality,
                                onClick = {
                                    updateSettings(
                                        settings.copy(
                                            playbackQuality = quality
                                        )
                                    )
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = RN_RED
                                )
                            )

                            Text(
                                quality,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(20.dp))

                ReelNestSectionTitle(
                    "Subtitles",
                    "Subtitle display preferences"
                )

                SettingSwitch(
                    title = "Enable subtitles",
                    description = "Show subtitles when available",
                    checked = settings.subtitlesEnabled,
                    onCheckedChange = {
                        updateSettings(
                            settings.copy(
                                subtitlesEnabled = it
                            )
                        )
                    }
                )

                Text(
                    "Preferred language",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                listOf(
                    "English",
                    "Swahili",
                    "French",
                    "Spanish",
                    "German",
                    "Arabic"
                ).forEach { language ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                updateSettings(
                                    settings.copy(
                                        subtitleLanguage = language
                                    )
                                )
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.subtitleLanguage == language,
                            onClick = {
                                updateSettings(
                                    settings.copy(
                                        subtitleLanguage = language
                                    )
                                )
                            },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = RN_RED
                            )
                        )

                        Text(
                            language,
                            color = Color.White
                        )
                    }
                }

                Text(
                    "Subtitle size: ${settings.subtitleSize.toInt()}",
                    color = Color.White,
                    modifier = Modifier.padding(top = 12.dp)
                )

                Slider(
                    value = settings.subtitleSize,
                    onValueChange = {
                        updateSettings(
                            settings.copy(subtitleSize = it)
                        )
                    },
                    valueRange = 12f..32f,
                    colors = SliderDefaults.colors(
                        thumbColor = RN_RED,
                        activeTrackColor = RN_RED
                    )
                )
            }

            item {
                Spacer(Modifier.height(20.dp))

                Text(
                    "ReelNest",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    "Version 1.9.3",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                title,
                color = Color.White,
                fontWeight = FontWeight.Medium
            )

            Text(
                description,
                color = Color.Gray,
                fontSize = 11.sp
            )
        }

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = RN_RED
            )
        )
    }
}

@Composable
private fun ReelNestMyListScreen(
    context: Context,
    onItemClick: (CatalogItem) -> Unit
) {
    var items by remember {
        mutableStateOf(loadMyList(context))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "My List",
            subtitle = "${items.size} saved titles"
        )

        if (items.isEmpty()) {
            ReelNestEmptyState(
                title = "Your list is empty",
                description = "Save movies and series to find them here."
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                items(
                    items = items,
                    key = {
                        "${it.type}_${it.id}"
                    }
                ) { item ->
                    ReelNestPoster(
                        item = item,
                        onClick = {
                            onItemClick(item)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReelNestHistoryScreen(
    context: Context,
    onItemClick: (CatalogItem) -> Unit
) {
    var history by remember {
        mutableStateOf(loadWatchHistory(context))
    }

    var showClearConfirmation by remember {
        mutableStateOf(false)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Watch History",
            subtitle = "${history.size} recently watched",
            actions = {
                if (history.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            showClearConfirmation = true
                        }
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Clear history",
                            tint = RN_RED
                        )
                    }
                }
            }
        )

        if (history.isEmpty()) {
            ReelNestEmptyState(
                title = "No watch history",
                description = "Your watched titles will appear here."
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp)
            ) {
                items(
                    items = history,
                    key = {
                        "${it.item.type}_${it.item.id}_${it.watchedAt}"
                    }
                ) { entry ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .clickable {
                                onItemClick(entry.item)
                            },
                        colors = CardDefaults.cardColors(
                            containerColor = RN_CARD
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = entry.item.poster,
                                contentDescription = entry.item.name,
                                modifier = Modifier
                                    .size(70.dp, 100.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )

                            Spacer(Modifier.width(12.dp))

                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    entry.item.name,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )

                                if (entry.season > 0) {
                                    Text(
                                        "Season ${entry.season}, Episode ${entry.episode}",
                                        color = Color.Gray,
                                        fontSize = 11.sp
                                    )
                                }

                                Text(
                                    "Resume position: ${entry.position / 60000} min",
                                    color = Color.LightGray,
                                    fontSize = 11.sp
                                )
                            }

                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Open",
                                tint = RN_RED
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = {
                showClearConfirmation = false
            },
            containerColor = RN_CARD,
            title = {
                Text(
                    "Clear watch history?",
                    color = Color.White
                )
            },
            text = {
                Text(
                    "This will remove all saved watch history.",
                    color = Color.LightGray
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearWatchHistory(context)
                        history = emptyList()
                        showClearConfirmation = false
                    }
                ) {
                    Text(
                        "Clear",
                        color = RN_RED
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showClearConfirmation = false
                    }
                ) {
                    Text(
                        "Cancel",
                        color = Color.LightGray
                    )
                }
            }
        )
    }
}

@Composable
private fun ReelNestAddonsScreen(
    context: Context,
    onBack: () -> Unit
) {
    var addons by remember {
        mutableStateOf(loadAddons(context))
    }

    var addonUrl by remember {
        mutableStateOf("")
    }

    var installing by remember {
        mutableStateOf(false)
    }

    var message by remember {
        mutableStateOf("")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Add-ons",
            subtitle = "Manage Stremio extensions",
            onBack = onBack
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            OutlinedTextField(
                value = addonUrl,
                onValueChange = {
                    addonUrl = it
                },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text("Add-on manifest URL")
                },
                placeholder = {
                    Text("https://example.com/manifest.json")
                },
                singleLine = true
            )

            Spacer(Modifier.height(8.dp))

            Button(
                onClick = {
                    if (addonUrl.isNotBlank() && !installing) {
                        installing = true
                        message = ""

                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                installAddon(
                                    context,
                                    addonUrl.trim()
                                )

                                val installed = true

                                withContext(Dispatchers.Main) {
                                    addons = loadAddons(context)
                                    addonUrl = ""
                                    message = if (installed) {
                                        "Add-on installed successfully."
                                    } else {
                                        "Add-on is already installed."
                                    }
                                    installing = false
                                }
                            } catch (exception: Exception) {
                                withContext(Dispatchers.Main) {
                                    message = exception.message
                                        ?: "Installation failed."
                                    installing = false
                                }
                            }
                        }
                    }
                },
                enabled = addonUrl.isNotBlank() && !installing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = RN_RED
                )
            ) {
                Text(
                    if (installing) "Installing..." else "Install add-on"
                )
            }

            if (message.isNotBlank()) {
                Text(
                    message,
                    color = Color.LightGray,
                    fontSize = 12.sp
                )
            }
        }

        if (addons.isEmpty()) {
            ReelNestEmptyState(
                title = "No add-ons installed",
                description = "Install a Stremio-compatible add-on using its manifest URL."
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp)
            ) {
                items(
                    items = addons,
                    key = {
                        it.id
                    }
                ) { addon ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = RN_CARD
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Text(
                                addon.name,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "Version ${addon.version}",
                                color = Color.Gray,
                                fontSize = 11.sp
                            )

                            if (addon.description.isNotBlank()) {
                                Text(
                                    addon.description,
                                    color = Color.LightGray,
                                    fontSize = 12.sp
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (addon.enabled) "Enabled" else "Disabled",
                                    color = Color.LightGray,
                                    modifier = Modifier.weight(1f)
                                )

                                Switch(
                                    checked = addon.enabled,
                                    onCheckedChange = { enabled ->
                                        updateAddonEnabled(
                                            context,
                                            addon.id,
                                            enabled
                                        )
                                        addons = loadAddons(context)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedTrackColor = RN_RED
                                    )
                                )

                                IconButton(
                                    onClick = {
                                        removeAddon(
                                            context,
                                            addon.id
                                        )
                                        addons = loadAddons(context)
                                    }
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Remove add-on",
                                        tint = RN_RED
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                ReelNestApp()
            }
        }
    }
}

@Composable
private fun ReelNestApp() {
    val context = LocalContext.current

    var currentPage by remember {
        mutableStateOf("HOME")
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

    var loadingStreams by remember {
        mutableStateOf(false)
    }

    var streamError by remember {
        mutableStateOf("")
    }

    var showStreamDialog by remember {
        mutableStateOf(false)
    }

    var isPlayerOpen by remember {
        mutableStateOf(false)
    }

    var featuredMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var popularMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var popularSeries by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var trendingItems by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var searchQuery by remember {
        mutableStateOf("")
    }

    var searchResults by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var searching by remember {
        mutableStateOf(false)
    }

    var homeLoading by remember {
        mutableStateOf(true)
    }

    var homeError by remember {
        mutableStateOf("")
    }

    fun navigate(page: String) {
        currentPage = page
        selectedItem = null
        isPlayerOpen = false
    }

    fun openItem(item: CatalogItem) {
        selectedItem = item
        currentPage = "DETAIL"
    }

    fun startStreamSearch(item: CatalogItem) {
        selectedItem = item
        availableStreams = emptyList()
        selectedStream = null
        streamError = ""
        loadingStreams = true
        showStreamDialog = true

        CoroutineScope(Dispatchers.Main).launch {
            try {
                val streams = withContext(Dispatchers.IO) {
                    discoverAllStreams(
                        context,
                        item.type,
                        item.imdbId.ifBlank {
                            item.id
                        }
                    )
                }

                availableStreams = streams

                if (streams.isEmpty()) {
                    streamError =
                        "No streams were returned by your enabled add-ons."
                }
            } catch (exception: Exception) {
                streamError = exception.message
                    ?: "Stream discovery failed."
            }

            loadingStreams = false
        }
    }

    LaunchedEffect(Unit) {
        homeLoading = true
        homeError = ""

        try {
            coroutineScope {
                val trending = async {
                    tmdbList(
                        "/trending/all/week",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val movies = async {
                    tmdbList(
                        "/movie/popular",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val series = async {
                    tmdbList(
                        "/tv/popular",
                        "&include_adult=false",
                        "tv"
                    )
                }

                val nowPlaying = async {
                    tmdbList(
                        "/movie/now_playing",
                        "&include_adult=false",
                        "movie"
                    )
                }

                trendingItems = trending.await()
                popularMovies = movies.await()
                popularSeries = series.await()
                featuredMovies = nowPlaying.await()
            }
        } catch (exception: Exception) {
            homeError = exception.message
                ?: "Unable to load the catalogue."
        }

        homeLoading = false
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) {
            searchResults = emptyList()
            searching = false
            return@LaunchedEffect
        }

        searching = true

        delay(400)

        try {
            searchResults = tmdbSearch(searchQuery)
        } catch (_: Exception) {
            searchResults = emptyList()
        }

        searching = false
    }

    BackHandler(
        enabled = isPlayerOpen ||
            showStreamDialog ||
            selectedItem != null ||
            currentPage != "HOME"
    ) {
        when {
            isPlayerOpen -> {
                isPlayerOpen = false
                selectedStream = null
            }

            showStreamDialog -> {
                showStreamDialog = false
            }

            selectedItem != null -> {
                selectedItem = null
                currentPage = "HOME"
            }

            currentPage != "HOME" -> {
                currentPage = "HOME"
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        when {
            isPlayerOpen &&
                selectedItem != null &&
                selectedStream != null -> {
                ReelNestPlayerScreen(
                    item = selectedItem!!,
                    stream = selectedStream!!,
                    context = context,
                    onBack = {
                        isPlayerOpen = false
                        selectedStream = null
                    }
                )
            }

            selectedItem != null -> {
                ReelNestDetailScreen(
                    item = selectedItem!!,
                    context = context,
                    onBack = {
                        selectedItem = null
                        currentPage = "HOME"
                    },
                    onPlay = { item ->
                        startStreamSearch(item)
                    }
                )
            }

            else -> {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(
                        modifier = Modifier.weight(1f)
                    ) {
                        when (currentPage) {
                            "HOME" -> {
                                HomeScreen(
                                    featuredMovies = featuredMovies,
                                    trendingItems = trendingItems,
                                    popularMovies = popularMovies,
                                    popularSeries = popularSeries,
                                    loading = homeLoading,
                                    error = homeError,
                                    onItemClick = ::openItem,
                                    onPlay = ::startStreamSearch,
                                    onNavigate = ::navigate
                                )
                            }

                            "DISCOVER" -> {
                                DiscoverScreen(
                                    onItemClick = ::openItem
                                )
                            }

                            "MOVIES" -> {
                                BrowseScreen(
                                    title = "Movies",
                                    endpoint = "/movie/popular",
                                    type = "movie",
                                    onItemClick = ::openItem
                                )
                            }

                            "SERIES" -> {
                                BrowseScreen(
                                    title = "Series",
                                    endpoint = "/tv/popular",
                                    type = "tv",
                                    onItemClick = ::openItem
                                )
                            }

                            "SEARCH" -> {
                                SearchScreen(
                                    query = searchQuery,
                                    onQueryChange = {
                                        searchQuery = it
                                    },
                                    results = searchResults,
                                    loading = searching,
                                    onItemClick = ::openItem
                                )
                            }

                            "ANIME" -> {
                                AnimeHubScreen(
                                    onItemClick = ::openItem,
                                    onBack = {
                                        currentPage = "HOME"
                                    }
                                )
                            }

                            "FRANCHISES" -> {
                                FranchiseScreen(
                                    onItemClick = ::openItem,
                                    onBack = {
                                        currentPage = "HOME"
                                    }
                                )
                            }

                            "MY_LIST" -> {
                                ReelNestMyListScreen(
                                    context = context,
                                    onItemClick = ::openItem
                                )
                            }

                            "HISTORY" -> {
                                ReelNestHistoryScreen(
                                    context = context,
                                    onItemClick = ::openItem
                                )
                            }

                            "ADDONS" -> {
                                ReelNestAddonsScreen(
                                    context = context,
                                    onBack = {
                                        currentPage = "HOME"
                                    }
                                )
                            }

                            "SETTINGS" -> {
                                ReelNestSettingsScreen(
                                    context = context,
                                    onBack = {
                                        currentPage = "HOME"
                                    }
                                )
                            }

                            else -> {
                                HomeScreen(
                                    featuredMovies = featuredMovies,
                                    trendingItems = trendingItems,
                                    popularMovies = popularMovies,
                                    popularSeries = popularSeries,
                                    loading = homeLoading,
                                    error = homeError,
                                    onItemClick = ::openItem,
                                    onPlay = ::startStreamSearch,
                                    onNavigate = ::navigate
                                )
                            }
                        }
                    }

                    if (
                        currentPage != "ANIME" &&
                        currentPage != "FRANCHISES" &&
                        currentPage != "ADDONS" &&
                        currentPage != "SETTINGS"
                    ) {
                        ReelNestBottomNavigation(
                            currentPage = currentPage,
                            onNavigate = ::navigate
                        )
                    }
                }
            }
        }
    }

    if (showStreamDialog) {
        AlertDialog(
            onDismissRequest = {
                showStreamDialog = false
            },
            containerColor = RN_CARD,
            title = {
                Text(
                    "Available streams",
                    color = Color.White
                )
            },
            text = {
                when {
                    loadingStreams -> {
                        Column(
                            horizontalAlignment =
                                Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(
                                color = RN_RED
                            )

                            Spacer(Modifier.height(12.dp))

                            Text(
                                "Searching installed add-ons...",
                                color = Color.LightGray
                            )
                        }
                    }

                    availableStreams.isNotEmpty() -> {
                        LazyColumn(
                            modifier = Modifier.heightIn(
                                max = 380.dp
                            )
                        ) {
                            items(
                                availableStreams
                            ) { stream ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (
                                                stream.url.isNotBlank()
                                            ) {
                                                selectedStream = stream
                                                showStreamDialog = false
                                                isPlayerOpen = true
                                            } else {
                                                streamError =
                                                    "This result requires an external player or link."
                                            }
                                        }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Text(
                                        stream.title,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )

                                    Text(
                                        stream.addon,
                                        color = Color.Gray,
                                        fontSize = 11.sp
                                    )

                                    Divider(
                                        color = Color.DarkGray
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Text(
                            streamError.ifBlank {
                                "No streams available."
                            },
                            color = Color.LightGray
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStreamDialog = false
                    }
                ) {
                    Text(
                        "Close",
                        color = RN_RED
                    )
                }
            },
            dismissButton = {
                if (
                    !loadingStreams &&
                    availableStreams.isEmpty()
                ) {
                    TextButton(
                        onClick = {
                            selectedItem?.let {
                                startStreamSearch(it)
                            }
                        }
                    ) {
                        Text(
                            "Retry",
                            color = Color.LightGray
                        )
                    }
                }
            }
        )
    }
}
@Composable
private fun ReelNestHero(
    item: CatalogItem?,
    onPlay: (CatalogItem) -> Unit,
    onDetails: (CatalogItem) -> Unit
) {
    if (item == null) return

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(420.dp)
    ) {
        val image = item.backdrop.ifBlank {
            item.poster
        }

        if (image.isNotBlank()) {
            AsyncImage(
                model = image,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            RN_DARK.copy(alpha = 0.55f),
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
                text = item.name,
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2
            )

            if (item.year.isNotBlank()) {
                Text(
                    text = item.year,
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
            }

            if (item.overview.isNotBlank()) {
                Text(
                    text = item.overview,
                    color = Color.LightGray,
                    fontSize = 12.sp,
                    maxLines = 3,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onPlay(item) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RN_RED
                    )
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Text("Watch")
                }

                OutlinedButton(
                    onClick = { onDetails(item) }
                ) {
                    Text(
                        "More info",
                        color = Color.White
                    )
                }
            }
        }
    }
}
@Composable
private fun HomeScreen(
    featuredMovies: List<CatalogItem>,
    trendingItems: List<CatalogItem>,
    popularMovies: List<CatalogItem>,
    popularSeries: List<CatalogItem>,
    loading: Boolean,
    error: String,
    onItemClick: (CatalogItem) -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onNavigate: (String) -> Unit
) {
    
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 16.dp,
                        vertical = 14.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Reel",
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    "Nest",
                    color = RN_RED,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Spacer(Modifier.weight(1f))

                IconButton(
                    onClick = {
                        onNavigate("SEARCH")
                    }
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.White
                    )
                }
            }
        }

}

        if (loading) {
            item {
                ReelNestLoading()
            }
        } else {
            item {
                ReelNestHero(
                    item = featuredMovies.firstOrNull()
                        ?: trendingItems.firstOrNull(),
                    onPlay = onPlay,
                    onDetails = onItemClick
                )
            }

            item {
                ReelNestContentRow(
                    title = "Trending This Week",
                    items = trendingItems,
                    onItemClick = onItemClick
                )
            }

            item {
@Composable
private fun HomeScreen(
    featuredMovies: List<CatalogItem>,
    trendingItems: List<CatalogItem>,
    popularMovies: List<CatalogItem>,
    popularSeries: List<CatalogItem>,
    loading: Boolean,
    error: String,
    onItemClick: (CatalogItem) -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onNavigate: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Reel",
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    "Nest",
                    color = RN_RED,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Spacer(Modifier.weight(1f))

                IconButton(onClick = { onNavigate("SEARCH") }) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.White
                    )
                }
            }
        }

        if (loading) {
            item {
                ReelNestLoading()
            }
        } else {
            item {
                ReelNestHero(
                    item = featuredMovies.firstOrNull()
                        ?: trendingItems.firstOrNull(),
                    onPlay = onPlay,
                    onDetails = onItemClick
                )
            }

            item {
                ReelNestContentRow(
                    title = "Trending This Week",
                    items = trendingItems,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRow(
                    title = "Popular Movies",
                    items = popularMovies,
                    onItemClick = onItemClick,
                    onSeeAll = { onNavigate("MOVIES") }
                )
            }

            item {
                ReelNestContentRow(
                    title = "Popular Series",
                    items = popularSeries,
                    onItemClick = onItemClick,
                    onSeeAll = { onNavigate("SERIES") }
                )
            }

            item {
                ReelNestSectionTitle("Explore ReelNest")

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onNavigate("ANIME") },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RN_RED
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Anime")
                    }

                    OutlinedButton(
                        onClick = { onNavigate("FRANCHISES") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Franchises", color = Color.White)
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onNavigate("HISTORY") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("History", color = Color.White)
                    }

                    OutlinedButton(
                        onClick = { onNavigate("ADDONS") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Add-ons", color = Color.White)
                    }
                }
            }
        }

        if (error.isNotBlank()) {
            item {
                Text(
                    error,
                    color = Color.Red,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
    }
}
@Composable
private fun HomeScreen(
    featuredMovies: List<CatalogItem>,
    trendingItems: List<CatalogItem>,
    popularMovies: List<CatalogItem>,
    popularSeries: List<CatalogItem>,
    loading: Boolean,
    error: String,
    onItemClick: (CatalogItem) -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onNavigate: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 16.dp,
                        vertical = 14.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Reel",
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    "Nest",
                    color = RN_RED,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Spacer(Modifier.weight(1f))

                IconButton(
                    onClick = {
                        onNavigate("SEARCH")
                    }
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.White
                    )
                }
            }
        }

        if (loading) {
            item {
                ReelNestLoading()
            }
        } else {
            item {
                ReelNestHero(
                    item = featuredMovies.firstOrNull()
                        ?: trendingItems.firstOrNull(),
                    onPlay = onPlay,
                    onDetails = onItemClick
                )
            }

            item {
                ReelNestContentRow(
                    title = "Trending This Week",
                    items = trendingItems,
                    onItemClick = onItemClick
                )
            }

            item {
                ReelNestContentRow(
                    title = "Popular Movies",
                    items = popularMovies,
                    onItemClick = onItemClick,
                    onSeeAll = {
                        onNavigate("MOVIES")
                    }
                )
            }

            item {
                ReelNestContentRow(
                    title = "Popular Series",
                    items = popularSeries,
                    onItemClick = onItemClick,
                    onSeeAll = {
                        onNavigate("SERIES")
                    }
                )
            }

            item {
                ReelNestSectionTitle("Explore ReelNest")

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onNavigate("ANIME")
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RN_RED
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Anime")
                    }

                    OutlinedButton(
                        onClick = {
                            onNavigate("FRANCHISES")
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            "Franchises",
                            color = Color.White
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onNavigate("HISTORY") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("History", color = Color.White)
                    }

                    OutlinedButton(
                        onClick = { onNavigate("ADDONS") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Add-ons", color = Color.White)
                    }
                }
            }
        }

        if (error.isNotBlank()) {
            item {
                Text(
                    error,
                    color = Color.Red,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
    }
}

@Composable
private fun DiscoverScreen(
    onItemClick: (CatalogItem) -> Unit
) {
    var trending by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var topMovies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var topSeries by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    LaunchedEffect(Unit) {
        try {
            coroutineScope {
                val trend = async {
                    tmdbList(
                        "/trending/all/week",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val movies = async {
                    tmdbList(
                        "/movie/top_rated",
                        "&include_adult=false",
                        "movie"
                    )
                }

                val series = async {
                    tmdbList(
                        "/tv/top_rated",
                        "&include_adult=false",
                        "tv"
                    )
                }

                trending = trend.await()
                topMovies = movies.await()
                topSeries = series.await()
            }
        } catch (_: Exception) {
            // Keep the screen usable if one catalogue request fails.
        }

        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Discover",
            subtitle = "Find something worth watching"
        )

        if (loading) {
            ReelNestLoading()
        } else {
            LazyColumn {
                item {
                    ReelNestContentRow(
                        "Trending",
                        trending,
                        onItemClick
                    )
                }

                item {
                    ReelNestContentRow(
                        "Top Rated Movies",
                        topMovies,
                        onItemClick
                    )
                }

                item {
                    ReelNestContentRow(
                        "Top Rated Series",
                        topSeries,
                        onItemClick
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowseScreen(
    title: String,
    endpoint: String,
    type: String,
    onItemClick: (CatalogItem) -> Unit
) {
    var items by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var loading by remember {
        mutableStateOf(true)
    }

    LaunchedEffect(endpoint) {
        loading = true

        try {
            items = tmdbList(
                endpoint,
                "&include_adult=false",
                type
            )
        } catch (_: Exception) {
            items = emptyList()
        }

        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = title,
            subtitle = "Explore the catalogue"
        )

        if (loading) {
            ReelNestLoading()
        } else {
            ReelNestCatalogGrid(
                items = items,
                onItemClick = onItemClick
            )
        }
    }
}

@Composable
private fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<CatalogItem>,
    loading: Boolean,
    onItemClick: (CatalogItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RN_DARK)
    ) {
        ReelNestHeader(
            title = "Search",
            subtitle = "Find movies and series"
        )

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            singleLine = true,
            leadingIcon = {
                Icon(
                    Icons.Default.Search,
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (query.isNotBlank()) {
                    IconButton(
                        onClick = {
                            onQueryChange("")
                        }
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear search"
                        )
                    }
                }
            },
            placeholder = {
                Text("Search movies and series...")
            }
        )

        when {
            query.isBlank() -> {
                ReelNestEmptyState(
                    title = "Start searching",
                    description = "Enter a title to discover movies and series."
                )
            }

            loading -> {
                ReelNestLoading("Searching...")
            }

            results.isEmpty() -> {
                ReelNestEmptyState(
                    title = "No results found",
                    description = "Try another title or spelling."
                )
            }

            else -> {
                ReelNestCatalogGrid(
                    items = results,
                    onItemClick = onItemClick
                )
            }
        }
    }
}
