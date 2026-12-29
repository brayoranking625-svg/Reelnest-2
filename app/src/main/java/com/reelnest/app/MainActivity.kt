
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

private val Ink = Color(0xFF090B14)
private val Panel = Color(0xFF171B2A)
private val Violet = Color(0xFF8B5CF6)
private val Cyan = Color(0xFF27D7D0)

data class MediaTitle(
    val name: String,
    val type: String,
    val year: String,
    val description: String
)

private val sampleTitles = listOf(
    MediaTitle("The Northman", "Movie", "2022", "An epic Viking revenge story."),
    MediaTitle("Avatar", "Movie", "2009", "A journey to another world."),
    MediaTitle("Loki", "Series", "2021", "A mysterious journey through time."),
    MediaTitle("Wednesday", "Series", "2022", "A supernatural mystery."),
    MediaTitle("Interstellar", "Movie", "2014", "A journey beyond the stars."),
    MediaTitle("The Witcher", "Series", "2019", "Monsters, magic and destiny.")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelNestApp() }
    }
}

@Composable
fun ReelNestApp() {
    var selected by remember { mutableStateOf("Home") }
    val saved = remember { mutableStateListOf<MediaTitle>() }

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
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("REEL", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                    Text("NEST", color = Cyan, fontSize = 24.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    Text("v1.3.0", color = Color.LightGray, fontSize = 11.sp)
                }

                Box(Modifier.weight(1f)) {
                    when (selected) {
                        "Home" -> HomePage(saved) { toggleSaved(it, saved) }
                        "Discover" -> DiscoverPage(saved) { toggleSaved(it, saved) }
                        "Search" -> SearchPage(saved) { toggleSaved(it, saved) }
                        "My List" -> MyListPage(saved) { toggleSaved(it, saved) }
                        "Settings" -> SettingsPage()
                    }
                }

                NavigationBar(containerColor = Panel) {
                    listOf("Home", "Discover", "Search", "My List", "Settings").forEach { tab ->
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
                            label = { Text(tab, fontSize = 10.sp) }
                        )
                    }
                }
            }
        }
    }
}

fun toggleSaved(item: MediaTitle, saved: MutableList<MediaTitle>) {
    if (saved.contains(item)) {
        saved.remove(item)
    } else {
        saved.add(item)
    }
}

@Composable
fun HomePage(saved: List<MediaTitle>, onSave: (MediaTitle) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(18.dp)
                    .background(
                        Brush.linearGradient(listOf(Violet, Color(0xFF102A3B))),
                        RoundedCornerShape(24.dp)
                    ).padding(22.dp)
            ) {
                Text("YOUR NEXT STORY STARTS HERE", color = Cyan, fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                Text(
                    "Discover something unforgettable.",
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                Text("Movies, series and your personal watchlist.", color = Color.White)
            }
        }
        item { SectionTitle("Explore ReelNest") }
        items(sampleTitles) { movie ->
            MediaCard(movie, saved.contains(movie)) { onSave(movie) }
        }
    }
}

@Composable
fun DiscoverPage(saved: List<MediaTitle>, onSave: (MediaTitle) -> Unit) {
    var category by remember { mutableStateOf("All") }
    val filtered = sampleTitles.filter {
        category == "All" || it.type == category
    }

    Column {
        SectionTitle("Discover")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("All", "Movie", "Series").forEach { option ->
                FilterChip(
                    selected = category == option,
                    onClick = { category = option },
                    label = { Text(option) }
                )
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            items(filtered) { movie ->
                MediaCard(movie, saved.contains(movie)) { onSave(movie) }
            }
        }
    }
}

@Composable
fun SearchPage(saved: List<MediaTitle>, onSave: (MediaTitle) -> Unit) {
    var query by remember { mutableStateOf("") }
    val results = sampleTitles.filter {
        it.name.contains(query, ignoreCase = true)
    }

    Column {
        SectionTitle("Search movies and series")
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Search titles...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            items(results) { movie ->
                MediaCard(movie, saved.contains(movie)) { onSave(movie) }
            }
        }
    }
}

@Composable
fun MyListPage(saved: List<MediaTitle>, onSave: (MediaTitle) -> Unit) {
    Column {
        SectionTitle("My List")
        if (saved.isEmpty()) {
            Text(
                "Your watchlist is empty. Save a movie or series to see it here.",
                color = Color.LightGray,
                modifier = Modifier.padding(20.dp)
            )
        } else {
            LazyColumn {
                items(saved.toList()) { movie ->
                    MediaCard(movie, true) { onSave(movie) }
                }
            }
        }
    }
}

@Composable
fun MediaCard(
    movie: MediaTitle,
    isSaved: Boolean,
    onSave: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(58.dp, 76.dp)
                    .background(
                        Brush.linearGradient(listOf(Violet, Cyan)),
                        RoundedCornerShape(10.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Movie,
                    null,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(movie.name, color = Color.White, fontWeight = FontWeight.Bold)
                Text("${movie.type} • ${movie.year}", color = Cyan, fontSize = 12.sp)
                Text(movie.description, color = Color.LightGray, fontSize = 12.sp)
            }
            IconButton(onClick = onSave) {
                Icon(
                    if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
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
        SettingItem("Add-ons", "Manage movie catalogue add-ons")
        SettingItem("Plugins and repositories", "Manage extensions")
        SettingItem("Accounts", "Connect your accounts")
        SettingItem("About ReelNest", "Version 1.3.0")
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
        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        color = Color.White,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold
    )
}
