package com.jeremy.browser

import android.net.Uri
import android.os.Bundle
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeremy.browser.data.AppDatabase
import com.jeremy.browser.data.HistoryDao
import com.jeremy.browser.data.HistoryEntity
import com.jeremy.browser.tabs.TabSwitcherBottomSheet
import com.jeremy.browser.tabs.TabViewModel
import com.jeremy.browser.update.UpdateDialog
import com.jeremy.browser.update.UpdateViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : ComponentActivity() {
    private lateinit var geckoRuntime: GeckoRuntime

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        geckoRuntime = (application as BrowserApplication).geckoRuntime
        val historyDao = AppDatabase.getDatabase(applicationContext).historyDao()

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    BrowserScreen(
                        runtime = geckoRuntime,
                        historyDao = historyDao
                    )
                }
            }
        }
    }
}

private data class ExtensionInstallPrompt(
    val name: String,
    val permissions: List<String>,
    val origins: List<String>,
    val onDecision: (Boolean) -> Unit
)

private suspend fun <T> GeckoResult<T>.awaitResult(): T =
    suspendCancellableCoroutine { continuation ->
        then(
            { value ->
                if (continuation.isActive) {
                    continuation.resume(value as T)
                }
                GeckoResult<Void>()
            },
            { error ->
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        error ?: IllegalStateException("GeckoResult completed with error")
                    )
                }
                GeckoResult<Void>()
            }
        )
    }

private fun copyXpiToAppStorage(context: android.content.Context, uri: Uri): File {
    val extensionsDir = File(context.filesDir, "extensions").apply { mkdirs() }
    val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "extension.xpi"
    val cleanName = if (rawName.endsWith(".xpi", ignoreCase = true)) rawName else "$rawName.xpi"
    val targetFile = File(extensionsDir, cleanName)
    context.contentResolver.openInputStream(uri)?.use { input ->
        targetFile.outputStream().use { output ->
            input.copyTo(output)
        }
    } ?: error("Unable to read selected .xpi file")
    return targetFile
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    runtime: GeckoRuntime,
    historyDao: HistoryDao,
    updateViewModel: UpdateViewModel = viewModel(),
    tabViewModel: TabViewModel = viewModel()
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()

    var showTabSwitcher by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showExtensionsDialog by remember { mutableStateOf(false) }

    var installedExtensions by remember { mutableStateOf<List<WebExtension>>(emptyList()) }
    var extensionStatus by remember { mutableStateOf<String?>(null) }
    var loadingExtensions by remember { mutableStateOf(false) }
    var pendingInstallPrompt by remember { mutableStateOf<ExtensionInstallPrompt?>(null) }

    val controller = runtime.webExtensionController

    suspend fun refreshExtensions() {
        loadingExtensions = true
        try {
            installedExtensions = controller.list().awaitResult()
            extensionStatus = null
        } catch (e: Exception) {
            extensionStatus = e.message ?: "Failed to load extensions"
        } finally {
            loadingExtensions = false
        }
    }

    val xpiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { pickedUri: Uri? ->
        if (pickedUri != null) {
            coroutineScope.launch {
                loadingExtensions = true
                try {
                    val xpiFile = withContext(Dispatchers.IO) {
                        copyXpiToAppStorage(context.applicationContext, pickedUri)
                    }
                    controller.install(Uri.fromFile(xpiFile).toString()).awaitResult()
                    refreshExtensions()
                    extensionStatus = "Installed ${xpiFile.name}"
                } catch (e: Exception) {
                    extensionStatus = e.message ?: "Extension install failed"
                } finally {
                    loadingExtensions = false
                }
            }
        }
    }

    LaunchedEffect(controller) {
        controller.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPrompt(
                extension: WebExtension,
                permissions: Array<out String>?,
                origins: Array<out String>?,
                dataCollectionPermissions: Array<out String>?
            ): GeckoResult<AllowOrDeny>? {
                val decisionResult = GeckoResult<AllowOrDeny>()
                pendingInstallPrompt = ExtensionInstallPrompt(
                    name = extension.metaData?.name ?: extension.id,
                    permissions = permissions?.toList().orEmpty(),
                    origins = origins?.toList().orEmpty(),
                    onDecision = { allowed ->
                        decisionResult.complete(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                    }
                )
                return decisionResult
            }
        }
        refreshExtensions()
    }

    // Initialize default tab on startup
    LaunchedEffect(Unit) {
        tabViewModel.initDefaultTab(runtime) { url, title ->
            coroutineScope.launch {
                historyDao.insertHistory(HistoryEntity(url = url, title = title))
            }
        }
    }

    val activeTab = tabViewModel.activeTab
    var urlInput by remember(activeTab?.url) { mutableStateOf(activeTab?.url ?: "https://duckduckgo.com") }

    // Observe room database history list
    val historyList by historyDao.getAllHistory().collectAsState(initial = emptyList())

    // Keep address bar synced with active tab updates
    LaunchedEffect(activeTab?.url) {
        activeTab?.url?.let { urlInput = it }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = if (urlInput.startsWith("http://") || urlInput.startsWith("https://")) {
                                    urlInput
                                } else if (Patterns.WEB_URL.matcher(urlInput).matches()) {
                                    "https://$urlInput"
                                } else {
                                    "https://duckduckgo.com/?q=${Uri.encode(urlInput)}"
                                }
                                activeTab?.session?.loadUri(target)
                                keyboardController?.hide()
                            }
                        )
                    )
                },
                actions = {
                    // Tab Switcher Button with count badge
                    IconButton(onClick = { showTabSwitcher = true }) {
                        BadgedBox(
                            badge = {
                                if (tabViewModel.tabs.isNotEmpty()) {
                                    Badge { Text("${tabViewModel.tabs.size}") }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = "Tabs"
                            )
                        }
                    }
                    // Extensions Button
                    IconButton(
                        onClick = {
                            showExtensionsDialog = true
                            coroutineScope.launch { refreshExtensions() }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Extension,
                            contentDescription = "Extensions"
                        )
                    }
                    // Check for Updates Button
                    IconButton(onClick = { updateViewModel.checkForUpdate() }) {
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = "Check for Updates"
                        )
                    }
                    // History Button
                    IconButton(onClick = { showHistoryDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "Browsing History"
                        )
                    }
                }
            )
        },
        bottomBar = {
            BottomAppBar(modifier = Modifier.height(56.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    IconButton(onClick = { activeTab?.session?.goBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    IconButton(onClick = { activeTab?.session?.goForward() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            activeTab?.let { tab ->
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GeckoView(ctx).apply {
                            setSession(tab.session)
                            isFocusable = true
                            isFocusableInTouchMode = true
                        }
                    },
                    update = { view ->
                        if (view.session != tab.session) {
                            view.setSession(tab.session)
                        }
                    }
                )
            }
        }

        // Extension Install Permission Dialog
        pendingInstallPrompt?.let { prompt ->
            AlertDialog(
                onDismissRequest = {
                    prompt.onDecision(false)
                    pendingInstallPrompt = null
                },
                title = { Text("Install ${prompt.name}?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (prompt.permissions.isNotEmpty()) {
                            Text("Permissions: ${prompt.permissions.joinToString(", ")}")
                        }
                        if (prompt.origins.isNotEmpty()) {
                            Text("Sites: ${prompt.origins.take(4).joinToString(", ")}")
                        }
                        if (prompt.permissions.isEmpty() && prompt.origins.isEmpty()) {
                            Text("No extra permissions requested.")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            prompt.onDecision(true)
                            pendingInstallPrompt = null
                        }
                    ) {
                        Text("Allow")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            prompt.onDecision(false)
                            pendingInstallPrompt = null
                        }
                    ) {
                        Text("Deny")
                    }
                }
            )
        }

        // Extensions Manager Dialog
        if (showExtensionsDialog) {
            AlertDialog(
                onDismissRequest = { showExtensionsDialog = false },
                title = { Text("Extensions") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { xpiPicker.launch("*/*") },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Install .xpi File")
                        }

                        extensionStatus?.let { status ->
                            Text(
                                text = status,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }

                        if (loadingExtensions) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        } else if (installedExtensions.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("No extensions installed.")
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(installedExtensions, key = { it.id }) { ext ->
                                    val extName = ext.metaData?.name ?: ext.id
                                    val extVersion = ext.metaData?.version
                                    val extEnabled = ext.metaData?.enabled ?: true

                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(extName, style = MaterialTheme.typography.bodyMedium)
                                                if (!extVersion.isNullOrBlank()) {
                                                    Text("v$extVersion", style = MaterialTheme.typography.bodySmall)
                                                }
                                            }
                                            Switch(
                                                checked = extEnabled,
                                                onCheckedChange = { enabled ->
                                                    coroutineScope.launch {
                                                        try {
                                                            if (enabled) {
                                                                controller.enable(
                                                                    ext,
                                                                    WebExtensionController.EnableSource.USER
                                                                ).awaitResult()
                                                            } else {
                                                                controller.disable(
                                                                    ext,
                                                                    WebExtensionController.EnableSource.USER
                                                                ).awaitResult()
                                                            }
                                                            refreshExtensions()
                                                        } catch (e: Exception) {
                                                            extensionStatus = e.message ?: "Toggle failed"
                                                        }
                                                    }
                                                }
                                            )
                                            IconButton(
                                                onClick = {
                                                    coroutineScope.launch {
                                                        try {
                                                            controller.uninstall(ext).awaitResult()
                                                            refreshExtensions()
                                                        } catch (e: Exception) {
                                                            extensionStatus = e.message ?: "Uninstall failed"
                                                        }
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Uninstall $extName",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showExtensionsDialog = false }) {
                        Text("Close")
                    }
                }
            )
        }

        // Tab Switcher Bottom Sheet
        if (showTabSwitcher) {
            TabSwitcherBottomSheet(
                viewModel = tabViewModel,
                onNewTab = {
                    tabViewModel.createNewTab(runtime, { url, title ->
                        coroutineScope.launch {
                            historyDao.insertHistory(HistoryEntity(url = url, title = title))
                        }
                    })
                    showTabSwitcher = false
                },
                onDismiss = { showTabSwitcher = false }
            )
        }

        // Mount In-App Update Dialog
        UpdateDialog(
            viewModel = updateViewModel,
            onDismiss = {
                updateViewModel.dismiss()
            }
        )

        // History Dialog
        if (showHistoryDialog) {
            AlertDialog(
                onDismissRequest = { showHistoryDialog = false },
                title = { Text("Browsing History") },
                text = {
                    Box(modifier = Modifier.height(300.dp).fillMaxWidth()) {
                        if (historyList.isEmpty()) {
                            Text("No history recorded yet.", modifier = Modifier.align(Alignment.Center))
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(historyList) { item ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        onClick = {
                                            activeTab?.session?.loadUri(item.url)
                                            showHistoryDialog = false
                                        }
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text(text = item.url, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        coroutineScope.launch {
                            historyDao.clearHistory()
                        }
                    }) {
                        Text("Clear All", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showHistoryDialog = false }) {
                        Text("Close")
                    }
                }
            )
        }
    }
}
