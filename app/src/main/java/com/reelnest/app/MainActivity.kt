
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
import java.net.URLEncoder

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

private fun parseItem(obj: JSONObject, type: String): CatalogItem {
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

private suspend fun fetchCatalog(
    type: String,
    search: String = ""
): List<CatalogItem> = withContext(Dispatchers.IO) {
    try {
        val searchPart = if (search.isNotBlank()) {
            "/search=${URLEncoder.encode(search, "UTF-8")}"
        } else ""

        val url = URL("$CINEMETA/catalog/$type/top$searchPart.json")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.setRequestProperty("User-Agent", "ReelNest Android")

        val response = connection.inputStream.bufferedReader().use {
            it.readText()
        }
        connection.disconnect()

        val metas = JSONObject(response).optJSONArray("metas")
            ?: JSONArray()

        (0 until metas.length()).mapNotNull { index ->
            val item = parseItem(metas.getJSONObject(index), type)
            if (item.id.isNotBlank()) item else null
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private suspend fun fetchDetails(item: CatalogItem): CatalogItem? =
    withContext(Dispatchers.IO) {
        try {
            val url = URL("$CINEMETA/meta/${item.type}/${item.id}.json")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 15000

            val response = connection.inputStream.bufferedReader().use {
                it.readText()
            }
            connection.disconnect()

            val meta = JSONObject(response).optJSONObject("meta")
                ?: return@withContext null

            parseItem(meta, item.type)
        } catch (e: Exception) {
            null
        }
    }

private fun loadSaved(context: Context): List<CatalogItem> {
    return try {
        val stored = context.getSharedPreferences(
            "reelnest",
            Context.MODE_PRIVATE
        ).getString("saved", "[]") ?: "[]"

        val array = JSONArray(stored)
        (0 until array.length()).map {
            val obj = array.getJSONObject(it)
            parseItem(obj, obj.optString("type", "movie"))
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun saveList(context: Context, list: List<CatalogItem>) {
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

    val background = Color(0xFF101014)
    val surface = Color(0xFF1D1D25)
    val accent = Color(0xFFE50935)

    var tab by remember { mutableStateOf("Home") }
    var movies by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var results by remember { mutableStateOf<List<CatalogItem>>(emptyList()) }
    var saved by remember { mutableStateOf(loadSaved(context)) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<CatalogItem?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        loading = true
        movies = fetchCatalog("movie")
        series = fetchCatalog("series")
        loading = false
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = background,
            surface = surface,
            primary = accent,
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
                            "Home", "Discover", "Search",
                            "My List", "Add-ons", "Settings"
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
                                onClick = { tab = name },
                                icon = {
                                    Icon(icons[index], contentDescription = name)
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
                    accent = accent,
                    saved = saved.any {
                        it.id == selected!!.id && it.type == selected!!.type
                    },
                    onBack = { selected = null },
                    onSave = {
                        val item = selected!!
                        val exists = saved.any {
                            it.id == item.id && it.type == item.type
                        }

                        saved = if (exists) {
                            saved.filterNot {
                                it.id == item.id && it.type == item.type
                            }
                        } else {
                            saved + item
                        }
                        saveList(context, saved)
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
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "R",
                            color = accent,
                            fontSize = 38.sp,
                            fontWeight = FontWeight.Black
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            "ReelNest",
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    when (tab) {
                        "Home" -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(16.dp)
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
                                    Spacer(Modifier.height(10.dp))
                                }

                                items(movies.take(12)) { item ->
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
                                    Spacer(Modifier.height(10.dp))
                                }

                                items(series.take(12)) { item ->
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
                                    modifier = Modifier.padding(12.dp),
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
                                Spacer(Modifier.height(12.dp))

                                OutlinedTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text("Search movies or series") },
                                    singleLine = true,
                                    trailingIcon = {
                                        IconButton(onClick = {
                                            scope.launch {
                                                loading = true
                                                error = ""
                                                results =
                                                    fetchCatalog("movie", query) +
                                                    fetchCatalog("series", query)
                                                loading = false
                                                if (results.isEmpty()) {
                                                    error = "No results found. Try another title."
                                                }
                                            }
                                        }) {
                                            Icon(
                                                Icons.Default.Search,
                                                contentDescription = "Search"
                                            )
                                        }
                                    }
                                )

                                Spacer(Modifier.height(12.dp))

                                if (loading) {
                                    CircularProgressIndicator()
                                }

                                Text(error, color = accent)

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
                                EmptyMessage("Your list is empty. Save movies and series to find them here.")
                            } else {
                                LazyColumn(
                                    contentPadding = PaddingValues(12.dp)
                                ) {
                                    items(saved) { item ->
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

                        "Add-ons" -> {
                            Column(
                                modifier = Modifier.padding(20.dp)
                            ) {
                                Text(
                                    "Add-ons",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(10.dp))
                                Text("Install compatible catalogue add-ons using their URL.")
                                Spacer(Modifier.height(16.dp))
                                var addonUrl by remember {
                                    mutableStateOf("")
                                }
                                OutlinedTextField(
                                    value = addonUrl,
                                    onValueChange = { addonUrl = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Add-on manifest URL") }
                                )
                                Spacer(Modifier.height(10.dp))
                                Button(
                                    onClick = {
                                        error = "Add-on installation will be added in a future update."
                                    }
                                ) {
                                    Text("Install add-on")
                                }
                                Text(error, color = accent)
                            }
                        }

                        "Settings" -> {
                            Column(
                                modifier = Modifier.padding(20.dp)
                            ) {
                                Text(
                                    "Settings",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(18.dp))
                                Text("ReelNest version 1.5.0")
                                Spacer(Modifier.height(10.dp))
                                Text("Catalogue provider: Cinemeta")
                                Spacer(Modifier.height(10.dp))
                                Text("Theme: Dark")
                                Spacer(Modifier.height(10.dp))
                                Text("Plugins and repositories")
                                Text("Account integrations: Coming soon")
                            }
                        }
                    }
                }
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
            .clickable { onClick() }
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

        Column(modifier = Modifier.weight(1f)) {
            Text(
                item.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            if (item.year.isNotBlank()) {
                Text(item.year, color = Color.LightGray)
            }
            Text(
                if (item.type == "series") "Series" else "Movie",
                color = Color(0xFFE50935),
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

@Composable
fun DetailScreen(
    item: CatalogItem,
    accent: Color,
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
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }
            Text("Title details", fontWeight = FontWeight.Bold)
        }

        LazyColumn {
            item {
                AsyncImage(
                    model = item.poster,
                    contentDescription = item.name,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(310.dp)
                )

                Spacer(Modifier.height(18.dp))

                Text(
                    item.name,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    listOf(item.year, item.type.replaceFirstChar {
                        it.uppercase()
                    }).filter { it.isNotBlank() }.joinToString(" • "),
                    color = Color.LightGray
                )

                if (item.rating.isNotBlank()) {
                    Text(
                        "★ ${item.rating}",
                        color = Color(0xFFFFC857),
                        fontSize = 17.sp
                    )
                }

                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = onSave,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent
                    )
                ) {
                    Icon(
                        if (saved) Icons.Default.Check else Icons.Default.Add,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (saved) "Remove from My List" else "Add to My List")
                }

                Spacer(Modifier.height(18.dp))

                Text(
                    "Overview",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))

                Text(
                    item.description.ifBlank {
                        "No description is available for this title."
                    },
                    color = Color.LightGray,
                    lineHeight = 23.sp
                )

                if (item.genres.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "Genres",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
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
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            message,
            color = Color.LightGray,
            fontSize = 16.sp
        )
    }
}
