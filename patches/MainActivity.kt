package com.anton.bomzhiki

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val API_BASE = "https://adultembed.com/api/v1"
private const val PLAYER_BASE = "https://adultembed.com/player/embed/"

data class MediaEntry(
    val id: String,
    val title: String,
    val previewUrl: String,
    val playerUrl: String,
    val duration: String = "",
    val source: String = "AdultEmbed"
)

object AdultEmbedApi {
    private val client = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun search(term: String, page: Int = 1): List<MediaEntry> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", term)
            .addQueryParameter("sort", "popular")
            .addQueryParameter("quality", "complete")
            .addQueryParameter("lang", "ru")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", "30")
            .build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("AdultEmbed: HTTP ${response.code}")
            val root = JSONObject(body)
            val videos = root.optJSONArray("results") ?: root.optJSONArray("videos")
                ?: return@withContext emptyList()
            buildList {
                for (i in 0 until videos.length()) {
                    val item = videos.optJSONObject(i) ?: continue
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val embed = item.optJSONObject("embed")
                    val player = embed?.optString("url").orEmpty()
                        .ifBlank { item.optString("embed_url") }
                        .ifBlank { "$PLAYER_BASE$id/" }
                    val thumb = item.optString("thumbnail").ifBlank {
                        item.optString("thumbnail_url").ifBlank {
                            item.optString("thumb").ifBlank { item.optString("preview") }
                        }
                    }
                    add(MediaEntry(
                        id = id,
                        title = item.optString("title").ifBlank { "Видео #$id" },
                        previewUrl = thumb,
                        playerUrl = player,
                        duration = item.optString("duration")
                    ))
                }
            }
        }
    }

    suspend fun trending(page: Int = 1): List<MediaEntry> = withContext(Dispatchers.IO) {
        val url = "$API_BASE/videos/trending".toHttpUrl().newBuilder()
            .addQueryParameter("period", "week")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", "30")
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("AdultEmbed: HTTP ${response.code}")
            val videos = JSONObject(body).optJSONArray("results") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until videos.length()) {
                    val item = videos.optJSONObject(i) ?: continue
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val embed = item.optJSONObject("embed")
                    add(MediaEntry(
                        id, item.optString("title").ifBlank { "Видео #$id" },
                        item.optString("thumbnail").ifBlank { item.optString("thumbnail_url") },
                        embed?.optString("url").orEmpty().ifBlank { "$PLAYER_BASE$id/" },
                        item.optString("duration")
                    ))
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BomzhikiApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BomzhikiApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("bomzhiki", Context.MODE_PRIVATE) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<MediaEntry>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MediaEntry?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var adultOk by remember { mutableStateOf(prefs.getBoolean("adult_ok", false)) }
    var showAgeDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val favorites = remember { mutableStateListOf<String>().apply {
        addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet())
    } }
    val history = remember { mutableStateListOf<String>().apply {
        addAll(prefs.getStringSet("history", emptySet()) ?: emptySet())
    } }

    MaterialTheme(colorScheme = darkColorScheme()) {
        if (showAgeDialog) {
            AlertDialog(
                onDismissRequest = { showAgeDialog = false },
                title = { Text("Подтверждение возраста") },
                text = { Text("Подтвердите, что вам уже исполнилось 18 лет. После подтверждения каталог и поиск станут доступны.") },
                confirmButton = {
                    TextButton(onClick = {
                        adultOk = true
                        prefs.edit().putBoolean("adult_ok", true).apply()
                        showAgeDialog = false
                        error = null
                    }) { Text("Мне есть 18 лет") }
                },
                dismissButton = {
                    TextButton(onClick = { showAgeDialog = false }) { Text("Отмена") }
                }
            )
        }
        if (selected != null) {
            PlayerScreen(entry = selected!!, onBack = { selected = null })
            return@MaterialTheme
        }
        Scaffold(
            topBar = {
                TopAppBar(title = { Text("Бомжихи") }, actions = {
                    Text(
                        if (adultOk) "18+ ✓" else "18+",
                        modifier = Modifier.padding(end = 16.dp).clickable { showAgeDialog = true }.padding(8.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                })
            },
            bottomBar = {
                NavigationBar {
                    listOf("Поиск", "Избранное", "История", "Настройки").forEachIndexed { i, name ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i },
                            icon = { Text(listOf("⌕", "♡", "◷", "⚙")[i]) },
                            label = { Text(name) })
                    }
                }
            }
        ) { padding ->
            when (tab) {
                0 -> SearchPage(
                    modifier = Modifier.padding(padding), query = query, onQuery = { query = it },
                    results = results, loading = loading, error = error, enabled = adultOk,
                    onSearch = {
                        if (!adultOk) { error = "Подтвердите возраст 18+ в настройках"; return@SearchPage }
                        loading = true; error = null
                        scope.launch {
                            try { results = if (query.isBlank()) AdultEmbedApi.trending()
                                else AdultEmbedApi.search(query.trim()) }
                            catch (t: Throwable) { error = t.message ?: "Ошибка загрузки" }
                            finally { loading = false }
                        }
                    },
                    favorites = favorites,
                    onFavorite = { entry ->
                        if (favorites.contains(entry.id)) favorites.remove(entry.id) else favorites.add(entry.id)
                        prefs.edit().putStringSet("favorites", favorites.toSet()).apply()
                    },
                    onOpen = { entry ->
                        selected = entry
                        history.remove(entry.id); history.add(0, entry.id)
                        prefs.edit().putStringSet("history", history.take(100).toSet()).apply()
                    }
                )
                1 -> SimpleListPage("Избранное", favorites, results, onOpen = { selected = it })
                2 -> SimpleListPage("История", history, results, onOpen = { selected = it })
                else -> SettingsPage(adultOk, onChange = {
                    adultOk = it
                    prefs.edit().putBoolean("adult_ok", it).apply()
                })
            }
        }
    }
}

@Composable
private fun SearchPage(
    modifier: Modifier, query: String, onQuery: (String) -> Unit,
    results: List<MediaEntry>, loading: Boolean, error: String?, enabled: Boolean,
    onSearch: () -> Unit, favorites: List<String>, onFavorite: (MediaEntry) -> Unit,
    onOpen: (MediaEntry) -> Unit
) {
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = query, onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(), label = { Text("Поиск видео") },
            singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) })
        Spacer(Modifier.height(8.dp))
        Button(onClick = onSearch, enabled = enabled && !loading,
            modifier = Modifier.fillMaxWidth()) {
            Text(if (loading) "Загружаем…" else if (query.isBlank()) "Популярное" else "Найти")
        }
        if (!enabled) Text("Для доступа подтвердите, что вам исполнилось 18 лет.",
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
        if (results.isEmpty() && !loading && error == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Введите запрос или нажмите «Популярное»")
            }
        } else {
            LazyVerticalGrid(columns = GridCells.Adaptive(150.dp),
                contentPadding = PaddingValues(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results, key = { it.id }) { entry ->
                    Card(shape = RoundedCornerShape(12.dp)) {
                        Column {
                            AsyncImage(model = entry.previewUrl, contentDescription = entry.title,
                                modifier = Modifier.fillMaxWidth().height(145.dp).clickable { onOpen(entry) })
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(entry.title, modifier = Modifier.weight(1f).padding(8.dp),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { onFavorite(entry) }) {
                                    Icon(if (favorites.contains(entry.id)) Icons.Default.Favorite
                                        else Icons.Default.FavoriteBorder, contentDescription = "Избранное")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimpleListPage(title: String, ids: List<String>, current: List<MediaEntry>,
                           onOpen: (MediaEntry) -> Unit) {
    val entries = ids.mapNotNull { id -> current.find { it.id == id } }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        if (entries.isEmpty()) Text("Здесь пока пусто", modifier = Modifier.padding(top = 20.dp))
        entries.forEach { entry ->
            ListItem(headlineContent = { Text(entry.title) },
                supportingContent = { Text(entry.source) },
                modifier = Modifier.clickable { onOpen(entry) })
        }
    }
}

@Composable
private fun SettingsPage(confirmed: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Мне исполнилось 18 лет")
                Text("Подтверждение требуется для включения каталога",
                    style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = confirmed, onCheckedChange = onChange)
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Источник видео: AdultEmbed API")
        Text("Видео открываются во встроенном плеере источника. Прямые видеофайлы приложение не скачивает.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlayerScreen(entry: MediaEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val playerUrl = remember(entry.id, entry.playerUrl) {
        entry.playerUrl.takeIf { it.startsWith("https://adultembed.com/player/") }
            ?: "$PLAYER_BASE${entry.id}/"
    }
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Назад") }
            },
            actions = {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(playerUrl)
                        ))
                    }
                }) { Text("Открыть в браузере") }
            }
        )
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(
                            view: WebView,
                            request: android.webkit.WebResourceRequest,
                            error: android.webkit.WebResourceError
                        ) {
                            if (request.isForMainFrame) failed = true
                        }
                    }
                    val html = """
                        <!doctype html><html><head>
                        <meta name="viewport" content="width=device-width, initial-scale=1">
                        <style>html,body{margin:0;padding:0;width:100%;height:100%;background:#000}
                        iframe{width:100%;height:100%;border:0;display:block}</style>
                        </head><body>
                        <iframe src="$playerUrl" allow="autoplay; fullscreen; encrypted-media; picture-in-picture"
                        allowfullscreen referrerpolicy="strict-origin-when-cross-origin"></iframe>
                        </body></html>
                    """.trimIndent()
                    loadDataWithBaseURL("https://adultembed.com/", html, "text/html", "UTF-8", null)
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
        if (failed) {
            Text(
                "Не удалось загрузить встроенный плеер. Нажмите «Открыть в браузере».",
                modifier = Modifier.padding(12.dp),
                color = MaterialTheme.colorScheme.error
            )
        }
        Text("Источник: AdultEmbed", modifier = Modifier.padding(12.dp))
    }
}
