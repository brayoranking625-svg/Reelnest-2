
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
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val CINEMETA = "https://v3-cinemeta.strem.io"

data class CatalogItem(
    val id: String,
    val type: String,
    val name: String,
    val year: String = "",
    val poster: String = "",
    val description: String = "",
    val rating: String = "",
    val genres: List<String> = emptyList()
)

data class AddonInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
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
        connection.readTimeout = 15000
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
            val obj = metas.optJSONObject(index) ?: return@mapNotNull null
            val item = parseCatalogItem(obj, type)
            item.takeIf { it.id.isNotBlank() }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private suspend fun searchCatalog(
    type: String,
    query: String
): List<CatalogItem> {
    return try {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val json = getJson(
            "$CINEMETA/catalog/$type/top/search=$encoded.json"
        )
        val metas = json.optJSONArray("metas") ?: JSONArray()

        (0 until metas.length()).mapNotNull { index ->
            val obj = metas.optJSONObject(index) ?: return@mapNotNull null
            val item = parseCatalogItem(obj, type)
            item.takeIf { it.id.isNotBlank() }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private suspend fun fetchDetails(item: CatalogItem): CatalogItem? {
    return try {
        val json = getJson(
            "$CINEMETA/meta/${item.type}/${item.id}.json"
        )
        val meta = json.optJSONObject("meta") ?: return null
        parseCatalogItem(meta, item.type)
    } catch (e: Exception) {
        null
    }
}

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
    } catch (e: Exception) {
        emptyList()
    }
}

private fun saveAddons(
    context: Context,
    list: List<AddonInfo>
) {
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

private fun loadSaved(context: Context): List<CatalogItem> {
    return try {
        val prefs = context.getSharedPreferences(
            "reelnest", Context.MODE_PRIVATE
        )

        val array = JSONArray(
            prefs.getString("saved", "[]") ?: "[]"
        )

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            parseCatalogItem(
                obj,
                obj.optString("type", "movie")
            )
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun saveSaved(
    context: Context,
    list: List<CatalogItem>
) {
    val array = JSONArray()

    list.forEach { item ->
        val obj = JSONObject()
        obj.put("id", item.id)
        obj.put("type", item.type)
        obj.put("name", item.name)
        obj.put("year", item.year)
        obj.put("poster", item.poster)
        obj.put("description", item.description)
        obj.put("imdbRating", item.rating)

        val genres = JSONArray()
        item.genres.forEach { genres.put(it) }
        obj.put("genres", genres)

        array.put(obj)
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("saved", array.toString())
        .apply()
}

private fun loadRepositories(context: Context): List<RepositoryInfo> {
    return try {
        val data = context.getSharedPreferences(
            "reelnest", Context.MODE_PRIVATE
        ).getString("repositories", "[]") ?: "[]"

        val array = JSONArray(data)

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            RepositoryInfo(
                obj.optString("name"),
                obj.optString("url")
            )
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun saveRepositories(
    context: Context,
    list: List<RepositoryInfo>
) {
    val array = JSONArray()

    list.forEach { repo ->
        array.put(JSONObject().apply {
            put("name", repo.name)
            put("url", repo.url)
        })
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("repositories", array.toString())
        .apply()
}

private fun loadPlugins(context: Context): List<PluginInfo> {
    return try {
        val data = context.getSharedPreferences(
            "reelnest", Context.MODE_PRIVATE
        ).getString("plugins", "[]") ?: "[]"

        val array = JSONArray(data)

        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index)
                ?: return@mapNotNull null

            PluginInfo(
                id = obj.optString("id"),
                name = obj.optString("name"),
                version = obj.optString("version"),
                description = obj.optString("description"),
                downloadUrl = obj.optString("downloadUrl"),
                repository = obj.optString("repository")
            )
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun savePlugins(
    context: Context,
    list: List<PluginInfo>
) {
    val array = JSONArray()

    list.forEach { plugin ->
        array.put(JSONObject().apply {
            put("id", plugin.id)
            put("name", plugin.name)
            put("version", plugin.version)
            put("description", plugin.description)
            put("downloadUrl", plugin.downloadUrl)
            put("repository", plugin.repository)
        })
    }

    context.getSharedPreferences("reelnest", Context.MODE_PRIVATE)
        .edit()
        .putString("plugins", array.toString())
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
            "This does not look like a valid add-on manifest."
        }

        val resources = manifest.optJSONArray("resources")
        val catalogs = manifest.optJSONArray("catalogs")

        require(resources != null || catalogs != null) {
            "The manifest does not contain add-on resources or catalogues."
        }

        AddonInfo(
            id = id,
            name = name,
            version = manifest.optString("version", "Unknown"),
            description = manifest.optString("description"),
            url = cleanUrl
        )
    }

private suspend fun fetchRepository(
    url: String
): Pair<String, List<PluginInfo>> {
    val json = getJson(url)

    val repoName = json.optString("name", "Plugin Repository")
    val array = json.optJSONArray("plugins")
        ?: throw Exception("Repository has no plugins list.")

    val plugins = (0 until array.length()).mapNotNull { index ->
        val plugin = array.optJSONObject(index)
            ?: return@mapNotNull null

        val id = plugin.optString("id")
        val name = plugin.optString("name")

        if (id.isBlank() || name.isBlank()) {
            null
        } else {
            PluginInfo(
                id = id,
                name = name,
                version = plugin.optString("version", "1.0"),
                description = plugin.optString("description"),
                downloadUrl = plugin.optString("downloadUrl"),
                repository = url
            )
        }
    }

    return Pair(repoName, plugins)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ReelNestApp()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelNestApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val accent = Color(0xFFE50935)
    val background = Color(0xFF101014)

    var tab by remember { mutableStateOf("Home") }

    var movies by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var series by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var results by remember {
        mutableStateOf<List<CatalogItem>>(emptyList())
    }

    var saved by remember {
        mutableStateOf(loadSaved(context))
    }

    var addons by remember {
        mutableStateOf(loadAddons(context))
    }

    var repositories by remember {
        mutableStateOf(loadRepositories(context))
    }

    var plugins by remember {
        mutableStateOf(loadPlugins(context))
    }

    var foundPlugins by remember {
        mutableStateOf<List<PluginInfo>>(emptyList())
    }

    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        movies = fetchCatalog("movie")
        series = fetchCatalog("series")
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent,
            background = background,
            surface = Color(0xFF1D1D25),
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(
            containerColor = background,
            bottomBar = {
                if (selected == null) {
                    NavigationBar(
                        containerColor = Color(0xFF181820)
                    ) {
                        val tabs = listOf(
                            "Home",
                            "Discover",
                            "Search",
                            "My List",
                            "Add-ons",
                            "Plugins"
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
                                    Icon(
                                        icons[index],
                                        contentDescription = name
                                    )
                                },
                                label = {
                                    Text(name, fontSize = 9.sp)
                                }
                            )
                        }
                    }
                }
            }
        ) { padding ->

            if (selected != null) {
                DetailScreen(
                    item = selected!!,
                    saved = saved.any {
                        it.id == selected!!.id &&
                            it.type == selected!!.type
                    },
                    onBack = {
                        selected = null
                    },
                    onSave = {
                        val item = selected!!

                        val updatedSaved = if (
                            saved.any {
                                it.id == item.id &&
                                    it.type == item.type
                            }
                        ) {
                            saved.filterNot {
                                it.id == item.id &&
                                    it.type == item.type
                            }
                        } else {
                            saved + item
                        }

                        saved = updatedSaved
                        saveSaved(context, updatedSaved)
                    },
                    modifier = Modifier.padding(padding)
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "R",
                            color = accent,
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
                                        selected = item

                                        scope.launch {
                                            fetchDetails(item)?.let {
                                                selected = it
                                            }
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
                                        selected = item

                                        scope.launch {
                                            fetchDetails(item)?.let {
                                                selected = it
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        "Discover" -> {
                            var filter by remember {
                                mutableStateOf("All")
                            }

                            Column {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        "All",
                                        "Movies",
                                        "Series"
                                    ).forEach { option ->
                                        FilterChip(
                                            selected = filter == option,
                                            onClick = {
                                                filter = option
                                            },
                                            label = {
                                                Text(option)
                                            }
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
                                            selected = item

                                            scope.launch {
                                                fetchDetails(item)?.let {
                                                    selected = it
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        "Search" -> {
                            Column(
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Text(
                                    "Find your next watch",
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold
                                )

                                OutlinedTextField(
                                    value = query,
                                    onValueChange = {
                                        query = it
                                    },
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
                                                    message = ""

                                                    results =
                                                        searchCatalog(
                                                            "movie",
                                                            query
                                                        ) +
                                                        searchCatalog(
                                                            "series",
                                                            query
                                                        )

                                                    loading = false

                                                    if (results.isEmpty()) {
                                                        message = "No results found."
                                                    }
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

                                Text(
                                    message,
                                    color = accent
                                )

                                LazyColumn {
                                    items(results) { item ->
                                        CatalogCard(item) {
                                            selected = item

                                            scope.launch {
                                                fetchDetails(item)?.let {
                                                    selected = it
                                                }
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
                                            selected = item
                                        }
                                    }
                                }
                            }
                        }

                        "Add-ons" -> {
                            AddonsScreen(
                                addons = addons,
                                message = message,
                                onMessage = {
                                    message = it
                                },
                                onInstall = { url ->
                                    scope.launch {
                                        loading = true
                                        message = "Checking manifest..."

                                        try {
                                            val addon = installAddon(url)

                                            if (addons.any {
                                                it.id == addon.id
                                            }) {
                                                message =
                                                    "This add-on is already installed."
                                            } else {
                                                addons = addons + addon
                                                saveAddons(context, addons)

                                                message =
                                                    "${addon.name} installed successfully!"
                                            }
                                        } catch (e: Exception) {
                                            message =
                                                e.message ?: "Installation failed."
                                        }

                                        loading = false
                                    }
                                },
                                onRemove = { addon ->
                                    addons = addons.filterNot {
                                        it.id == addon.id
                                    }

                                    saveAddons(context, addons)
                                    message = "${addon.name} removed."
                                },
                                loading = loading
                            )
                        }

                        "Plugins" -> {
                            PluginsScreen(
                                repositories = repositories,
                                plugins = plugins,
                                foundPlugins = foundPlugins,
                                message = message,
                                loading = loading,
                                onMessage = {
                                    message = it
                                },
                                onAddRepository = { url ->
                                    scope.launch {
                                        loading = true
                                        message = "Checking repository..."

                                        try {
                                            val (name, found) =
                                                fetchRepository(url)

                                            foundPlugins = found

                                            repositories =
                                                repositories.filterNot {
                                                    it.url == url
                                                } + RepositoryInfo(name, url)

                                            saveRepositories(
                                                context,
                                                repositories
                                            )

                                            message =
                                                "$name added. Found ${found.size} plugins."
                                        } catch (e: Exception) {
                                            message =
                                                e.message ?: "Repository failed."
                                        }

                                        loading = false
                                    }
                                },
                                onInstallPlugin = { plugin ->
                                    if (plugins.any {
                                        it.id == plugin.id
                                    }) {
                                        message = "Plugin already installed."
                                    } else {
                                        plugins = plugins + plugin
                                        savePlugins(context, plugins)

                                        message =
                                            "${plugin.name} added to your plugins."
                                    }
                                },
                                onRemovePlugin = { plugin ->
                                    plugins = plugins.filterNot {
                                        it.id == plugin.id
                                    }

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

@Composable
fun AddonsScreen(
    addons: List<AddonInfo>,
    message: String,
    onMessage: (String) -> Unit,
    onInstall: (String) -> Unit,
    onRemove: (AddonInfo) -> Unit,
    loading: Boolean
) {
    var url by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            "Add-ons Manager",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(8.dp))

        Text(
            "Install compatible Stremio add-ons using their manifest URL.",
            color = Color.LightGray
        )

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text("Manifest URL")
            },
            placeholder = {
                Text("https://example.com/manifest.json")
            },
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        Button(
            onClick = {
                onInstall(url)
            },
            enabled = url.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )

                Spacer(Modifier.width(8.dp))
            }

            Text("Install add-on")
        }

        Text(
            message,
            color = Color(0xFFE50935)
        )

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
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF24242D)
                        )
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                addon.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp
                            )

                            Text("Version: ${addon.version}")

                            if (addon.description.isNotBlank()) {
                                Text(
                                    addon.description,
                                    color = Color.LightGray
                                )
                            }

                            Text(
                                addon.url,
                                color = Color.Gray,
                                fontSize = 11.sp
                            )

                            TextButton(
                                onClick = {
                                    onRemove(addon)
                                }
                            ) {
                                Text("Uninstall")
                            }
                        }
                    }
                }
            }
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
    onMessage: (String) -> Unit,
    onAddRepository: (String) -> Unit,
    onInstallPlugin: (PluginInfo) -> Unit,
    onRemovePlugin: (PluginInfo) -> Unit,
    onRemoveRepository: (RepositoryInfo) -> Unit
) {
    var url by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            "Plugins & Repositories",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(8.dp))

        Text(
            "Manage plugin repositories separately from Stremio add-ons.",
            color = Color.LightGray
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text("Repository JSON URL")
            },
            placeholder = {
                Text("https://example.com/repository.json")
            },
            singleLine = true
        )

        Button(
            onClick = {
                onAddRepository(url.trim())
            },
            enabled = url.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Add repository")
        }

        Text(
            message,
            color = Color(0xFFE50935)
        )

        Spacer(Modifier.height(14.dp))

        Text(
            "Repositories (${repositories.size})",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        repositories.forEach { repo ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        repo.name,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        repo.url,
                        fontSize = 10.sp,
                        color = Color.LightGray
                    )
                }

                TextButton(
                    onClick = {
                        onRemoveRepository(repo)
                    }
                ) {
                    Text("Remove")
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Text(
            "Installed Plugins (${plugins.size})",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        plugins.forEach { plugin ->
            PluginCard(plugin, "Uninstall") {
                onRemovePlugin(plugin)
            }
        }

        Spacer(Modifier.height(14.dp))

        Text(
            "Available Plugins",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            "Add a repository to discover its plugins. Repository format: JSON with a name and plugins array.",
            fontSize = 12.sp,
            color = Color.LightGray
        )

        if (foundPlugins.isNotEmpty()) {
            foundPlugins.forEach { plugin ->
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color(0xFF24242D)
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                plugin.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )

            Text("Version ${plugin.version}")

            if (plugin.description.isNotBlank()) {
                Text(
                    plugin.description,
                    color = Color.LightGray
                )
            }

            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun CatalogCard(
    item: CatalogItem,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .background(
                Color(0xFF1D1D25),
                RoundedCornerShape(12.dp)
            )
            .clickable {
                onClick()
            }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = item.poster,
            contentDescription = item.name,
            modifier = Modifier
                .width(86.dp)
                .height(120.dp)
        )

        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                item.year,
                color = Color.LightGray
            )

            Text(
                if (item.type == "series") "Series" else "Movie",
                color = Color(0xFFE50935),
                fontSize = 12.sp
            )

            if (item.rating.isNotBlank()) {
                Text(
                    "★ ${item.rating}",
                    color = Color(0xFFFFC857)
                )
            }
        }

        Icon(
            Icons.Default.ChevronRight,
            contentDescription = "Open",
            tint = Color.LightGray
        )
    }
}

@Composable
fun DetailScreen(
    item: CatalogItem,
    saved: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back"
                )
            }

            Text(
                "Title details",
                fontWeight = FontWeight.Bold
            )
        }

        LazyColumn {
            item {
                AsyncImage(
                    model = item.poster,
                    contentDescription = item.name,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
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
                    Text(
                        "★ ${item.rating}",
                        color = Color(0xFFFFC857)
                    )
                }

                Button(onClick = onSave) {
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
                    item.description.ifBlank {
                        "No description available."
                    },
                    color = Color.LightGray
                )

                if (item.genres.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))

                    Text(
                        "Genres",
                        fontWeight = FontWeight.Bold
                    )

                    Text(item.genres.joinToString(" • "))
                }
            }
        }
    }
}

@Composable
fun EmptyMessage(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            message,
            color = Color.LightGray,
            fontSize = 16.sp
        )
    }
}
