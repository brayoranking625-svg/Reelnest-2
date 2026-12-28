package com.reelnest.app

import android.os.Bundle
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF090B14)
private val Panel = Color(0xFF171B2A)
private val Violet = Color(0xFF8B5CF6)
private val Cyan = Color(0xFF27D7D0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelNestApp() }
    }
}

@Composable
fun ReelNestApp() {
    var selected by remember { mutableStateOf("Home") }
    var showIntro by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1100)
        showIntro = false
    }
    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Violet, secondary = Cyan
    )) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            if (showIntro) IntroScreen() else MainScreen(selected) { selected = it }
        }
    }
}

@Composable
fun IntroScreen() {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF17112E), Ink))
        ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            "R",
            fontSize = 112.sp,
            fontWeight = FontWeight.Black,
            color = Color.White,
            style = LocalTextStyle.current.copy(
                shadow = androidx.compose.ui.graphics.Shadow(
                    color = Violet, blurRadius = 38f
                )
            )
        )
    }
}

@Composable
fun MainScreen(selected: String, onSelect: (String) -> Unit) {
    val tabs = listOf("Home", "Discover", "Search", "Movies", "Series", "My List", "Add-ons", "Settings")
    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                listOf("Home", "Discover", "Search", "My List", "Settings").forEach { item ->
                    NavigationBarItem(
                        selected = selected == item,
                        onClick = { onSelect(item) },
                        icon = {
                            Icon(
                                when (item) {
                                    "Home" -> Icons.Default.Home
                                    "Discover" -> Icons.Default.Explore
                                    "Search" -> Icons.Default.Search
                                    "My List" -> Icons.Default.Bookmark
                                    else -> Icons.Default.Settings
                                }, contentDescription = item
                            )
                        },
                        label = { Text(item, maxLines = 1) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("REEL", color = Color.White, fontWeight = FontWeight.Black, fontSize = 23.sp)
                Text("NEST", color = Cyan, fontWeight = FontWeight.Black, fontSize = 23.sp)
                Spacer(Modifier.weight(1f))
                Text("v1.2.0", color = Color.LightGray, fontSize = 11.sp)
            }
            when (selected) {
                "Add-ons" -> AddonsScreen()
                "Settings" -> SimplePage("Settings", "Account integrations and app preferences")
                "Search" -> SimplePage("Search", "Search movies and series")
                "My List" -> SimplePage("My List", "Your saved titles will appear here")
                "Movies" -> CataloguePage("Movies")
                "Series" -> CataloguePage("Series")
                "Discover" -> CataloguePage("Discover")
                else -> HomePage()
            }
        }
    }
}

@Composable
fun HomePage() {
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(18.dp)
                    .background(
                        Brush.linearGradient(listOf(Color(0xFF34205F), Color(0xFF102A3B))),
                        RoundedCornerShape(24.dp)
                    ).padding(22.dp)
            ) {
                Text("YOUR NEXT STORY STARTS HERE", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text("Discover something unforgettable.", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text("Movies, series and your personal watchlist — together.", color = Color.LightGray)
            }
        }
        item { SectionTitle("Explore ReelNest") }
        items(listOf("Trending now", "Popular movies", "Popular series", "Continue watching")) { title ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                colors = CardDefaults.cardColors(containerColor = Panel)
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayCircle, null, tint = Cyan)
                    Spacer(Modifier.width(12.dp))
                    Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun CataloguePage(title: String) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Catalogue connection is ready for a metadata provider.", color = Color.LightGray)
    }
}

@Composable
fun SimplePage(title: String, subtitle: String) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, color = Color.LightGray)
    }
}

@Composable
fun AddonsScreen() {
    var url by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Add compatible HTTPS add-on manifests by URL.") }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Add-ons", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Install a compatible add-on using its manifest URL.", color = Color.LightGray)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = url, onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Add-on manifest URL") },
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            message = validateAddonUrl(url)
        }, modifier = Modifier.fillMaxWidth()) {
            Text("Validate URL")
        }
        Spacer(Modifier.height(12.dp))
        Text(message, color = Cyan)
        Spacer(Modifier.height(20.dp))
        Text("Installed add-ons will be listed here after manifest fetching and compatibility checks are implemented.",
            color = Color.LightGray)
    }
}

fun validateAddonUrl(raw: String): String {
    val value = raw.trim()
    if (value.isBlank()) return "Enter an add-on URL first."
    val uri = runCatching { java.net.URI(value) }.getOrNull()
        ?: return "That URL is not valid."
    if (!uri.scheme.equals("https", ignoreCase = true)) {
        return "For security, add-ons must use HTTPS."
    }
    if (uri.host.isNullOrBlank()) return "The URL must include a valid host."
    if (uri.userInfo != null) return "URLs containing embedded credentials are not allowed."
    return "URL format looks safe. Manifest download and compatibility checks are not connected yet."
}
