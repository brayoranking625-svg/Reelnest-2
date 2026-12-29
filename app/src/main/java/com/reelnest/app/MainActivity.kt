
package com.reelnest.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private val Ink = Color(0xFF090B14)
private val Panel = Color(0xFF171B2A)
private val Violet = Color(0xFF8B5CF6)
private val Cyan = Color(0xFF27D7D0)

data class CatalogItem(
    val id: String,
    val title: String,
    val type: String,
    val year: String,
    val description: String,
    val poster: String
)

private const val CINEMETA = "https://v3-cinemeta.strem.io"

suspend fun fetchCatalog(
    type: String,
    search: String = ""
): List<CatalogItem> = withContext(Dispatchers.IO) {

    val path = if (search.isBlank()) {
        "/catalog/$type/top.json"
    } else {
        "/catalog/$type/top/search=${URLEncoder.encode(search, "UTF-8")}.json"
    }

    val connection = URL("$CINEMETA$path").openConnection()
        as HttpURLConnection

    try {
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json")

        val response = connection.inputStream.bufferedReader().use {
            it.readText()
        }

        val array = JSONObject(response).optJSONArray("metas")
            ?: return@withContext emptyList()

        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue

                add(
                    CatalogItem(
                        id = item.optString("id"),
                        title = item.optString("name", "Unknown title"),
                        type = item.optString("type", type),
                        year = item.optString("year", ""),
                        description = item.optString(
                            "description",
                            "No description available."
                        ),
                        poster = item.optString("poster", "")
                    )
                )
            }
        }
    } finally {
        connection.disconnect()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelNestApp() }
    }
}

@Composable
fun ReelNestApp() {
    var selected by remember { mutableStateOf("Home") }
    var category by remember { mutableStateOf("All") }
    var query by remember { mutableStateOf("") }
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var saved by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    fun load(type: String, search: String = "") {
        scope.launch {
            loading = true
            error = ""
            try {
                movies = when (type) {
                    "all" -> fetchCatalog("movie", search) +
                            fetchCatalog("series", search)
                    else -> fetchCatalog(type, search)
                }
                if (movies.isEmpty()) {
                    error = "No titles found. Try again."
                }
            } catch (e: Exception) {
                error = "Could not connect to Cinemeta. Check your internet and retry."
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(selected) {
        when (selected) {
            "Home", "Discover" -> load("all")
            "Movies" -> load("movie")
            "Series" -> load("series")
            "Search" -> {
                movies = emptyList()
                error = ""
            }
            "My List", "Settings" -> Unit
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Ink,
            surface = Panel,
            primary = Violet,
            secondary = Cyan
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Ink
        ) {
            Column(Modifier.fillMaxSize()) {

                Row(
                    Modifier.fillMaxWidth().padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "REEL",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        "NEST",
                        color = Cyan,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black
                    )
                    Spacer(Modifier.weight(1f))
                    Text("CINEMETA", color = Cyan, fontSize = 10.sp)
                }

                Box(Modifier.weight(1f)) {
                    when (selected) {
                        "Home", "Discover", "Movies", "Series" -> {
                            CatalogScreen(
                                selected,
                                category,
                                { category = it },
                                movies,
                                saved,
                                loading,
                                error,
                                { load(if (selected == "Home" || selected == "Discover") "all" else if (selected == "Movies") "movie" else "series") },
                                { item ->
                                    saved = if (saved.contains(item)) {
                                        saved - item
                                    } else {
                                        saved + item
                                    }
                                }
                            )
                        }

                        "Search" -> {
                            Column {
                                SectionTitle("Search ReelNest")
                                OutlinedTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    placeholder = { Text("Search movies or series...") },
                                    singleLine = true,
                                    leadingIcon = {
                                        Icon(Icons.Default.Search, null)
                                    }
                                )

                                Button(
                                    onClick = { load("movie", query) },
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                ) {
                                    Text("Search movies")
                                }

                                Button(
                                    onClick = { load("series", query) },
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                ) {
                                    Text("Search series")
                                }

                                CatalogResults(
                                    movies,
                                    saved,
                                    loading,
                                    error,
                                    { item ->
                                        saved = if (saved.contains(item)) {
                                            saved - item
                                        } else {
                                            saved + item
                                        }
                                    },
                                    { load("movie", query) }
                                )
                            }
                        }

                        "My List" -> {
                            Column {
                                SectionTitle("My List")
                                if (saved.isEmpty()) {
                                    Text(
                                        "Your watchlist is empty.",
                                        color = Color.LightGray,
                                        modifier = Modifier.padding(20.dp)
                                    )
                                } else {
                                    CatalogResults(
                                        saved,
                                        saved,
                                        false,
                                        "",
                                        { item -> saved = saved - item },
                                        {}
                                    )
                                }
                            }
                        }

                        "Settings" -> SettingsPage()
                    }
                }

                NavigationBar(containerColor = Panel) {
                    listOf(
                        "Home", "Discover", "Search", "My List", "Settings"
                    ).forEach { tab ->
                        NavigationBarItem(
                            selected = selected == tab,
                            onClick = { selected = tab },
                            icon = {
                                Icon(
                                    when (tab) {
                                        "Home" -> Icons.Default.Home
                                        "Discover" -> Icons.Default.Explore
                                        "Search" -> Icons.Default.Search
                                        "My List" -> Icons.Default.Bookmark
                                        else -> Icons.Default.Settings
                                    },
                                    contentDescription = tab
                                )
                            },
                            label = { Text(tab, fontSize = 9.sp) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CatalogScreen(
    title: String,
    category: String,
    onCategory: (String) -> Unit,
    movies: List<CatalogItem>,
    saved: List<CatalogItem>,
    loading: Boolean,
    error: String,
    onRetry: () -> Unit,
    onSave: (CatalogItem) -> Unit
) {
    Column {
        SectionTitle(
            when (title) {
                "Home" -> "Discover your next story"
                "Movies" -> "Movies"
                "Series" -> "Series"
                else -> "Discover"
            }
        )

        if (title == "Discover" || title == "Home") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("All", "movie", "series").forEach { option ->
                    FilterChip(
                        selected = category == option,
                        onClick = { onCategory(option) },
                        label = {
                            Text(
                                when (option) {
                                    "movie" -> "Movies"
                                    "series" -> "Series"
                                    else -> "All"
                                }
                            )
                        }
                    )
                }
            }
        }

        val filtered = when {
            category == "movie" && title != "Movies" ->
                movies.filter { it.type == "movie" }
            category == "series" && title != "Series" ->
                movies.filter { it.type == "series" }
            else -> movies
        }

        CatalogResults(
            filtered,
            saved,
            loading,
            error,
            onSave,
            onRetry
        )
    }
}

@Composable
fun CatalogResults(
    movies: List<CatalogItem>,
    saved: List<CatalogItem>,
    loading: Boolean,
    error: String,
    onSave: (CatalogItem) -> Unit,
    onRetry: () -> Unit
) {
    when {
        loading -> {
            Box(
                Modifier.fillMaxWidth().padding(30.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Cyan)
            }
        }

        error.isNotBlank() -> {
            Column(Modifier.padding(20.dp)) {
                Text(error, color = Color.LightGray)
                Button(onClick = onRetry) {
                    Text("Retry")
                }
            }
        }

        else -> {
            LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
                items(movies, key = { it.id }) { item ->
                    MediaCard(item, saved.contains(item)) {
                        onSave(item)
                    }
                }
            }
        }
    }
}

@Composable
fun MediaCard(
    item: CatalogItem,
    isSaved: Boolean,
    onSave: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(
            horizontal = 14.dp,
            vertical = 6.dp
        ),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(52.dp, 70.dp).background(
                    Brush.linearGradient(listOf(Violet, Cyan)),
                    RoundedCornerShape(8.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Movie,
                    null,
                    tint = Color.White
                )
            }

            Column(
                Modifier.weight(1f).padding(start = 12.dp)
            ) {
                Text(
                    item.title,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${item.type.uppercase()}  •  ${item.year}",
                    color = Cyan,
                    fontSize = 11.sp
                )
                Text(
                    item.description,
                    color = Color.LightGray,
                    fontSize = 12.sp,
                    maxLines = 3
                )
            }

            IconButton(onClick = onSave) {
                Icon(
                    if (isSaved) Icons.Default.Bookmark
                    else Icons.Default.BookmarkBorder,
                    contentDescription = "Save",
                    tint = Cyan
                )
            }
        }
    }
}

@Composable
fun SettingsPage() {
    Column(Modifier.padding(20.dp)) {
        SectionTitle("Settings")
        Text("ReelNest preferences", color = Color.LightGray)
        Spacer(Modifier.height(16.dp))
        SettingItem("Catalogue provider", "Cinemeta")
        SettingItem("Add-ons", "Compatible add-on support")
        SettingItem("Plugins and repositories", "Extensions")
        SettingItem("Accounts", "Account integrations")
        SettingItem("About ReelNest", "Version 1.4.0")
    }
}

@Composable
fun SettingItem(title: String, subtitle: String) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Color.LightGray, fontSize = 12.sp)
        }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(
        title,
        Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
        color = Color.White,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold
    )
}
