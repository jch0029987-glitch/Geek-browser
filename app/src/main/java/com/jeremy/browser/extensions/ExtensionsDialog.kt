package com.jeremy.browser.extensions

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

@Composable
fun ExtensionsDialog(
    extensionManager: WebExtensionManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var extensions by remember { mutableStateOf<List<WebExtension>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var pendingPrompt by remember { mutableStateOf<PendingInstallPrompt?>(null) }

    fun refreshList() {
        scope.launch {
            isLoading = true
            try {
                extensions = extensionManager.listExtensions()
            } catch (e: Exception) {
                statusMessage = "Failed to load extensions: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    fun installFromPickedUri(pickedUri: Uri) {
        scope.launch {
            isLoading = true
            statusMessage = null
            try {
                val localFile = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(pickedUri)
                        ?: throw IllegalStateException("Unable to open selected file")
                    extensionManager.copyXpiToInternalStorage(stream, pickedUri.lastPathSegment ?: "addon.xpi")
                }
                extensionManager.installFromUri(extensionManager.toFileUriString(localFile))
                extensions = extensionManager.listExtensions()
                statusMessage = "Extension installed."
            } catch (e: Exception) {
                statusMessage = "Install failed: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    val xpiPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            installFromPickedUri(uri)
        }
    }

    LaunchedEffect(extensionManager) {
        extensionManager.setInstallPromptDelegate { ext, permissions, origins, _ ->
            val result = GeckoResult<WebExtensionControllerAllowOrDeny>()
            pendingPrompt = PendingInstallPrompt(
                extensionName = ext.metaData?.name ?: ext.id,
                permissions = permissions.toList(),
                origins = origins.toList(),
                onDecision = { allow ->
                    result.complete(
                        if (allow) WebExtensionControllerAllowOrDeny.ALLOW
                        else WebExtensionControllerAllowOrDeny.DENY
                    )
                }
            )
            result
        }
        refreshList()
    }

    pendingPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = {
                prompt.onDecision(false)
                pendingPrompt = null
            },
            title = { Text("Install ${prompt.extensionName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (prompt.permissions.isNotEmpty()) {
                        Text("Permissions:", style = MaterialTheme.typography.labelMedium)
                        prompt.permissions.forEach { perm ->
                            Text("• $perm", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (prompt.origins.isNotEmpty()) {
                        Text("Site access:", style = MaterialTheme.typography.labelMedium)
                        prompt.origins.take(5).forEach { origin ->
                            Text("• $origin", style = MaterialTheme.typography.bodySmall)
                        }
                        if (prompt.origins.size > 5) {
                            Text("• +${prompt.origins.size - 5} more", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (prompt.permissions.isEmpty() && prompt.origins.isEmpty()) {
                        Text("No special permissions requested.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt.onDecision(true)
                    pendingPrompt = null
                }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    prompt.onDecision(false)
                    pendingPrompt = null
                }) {
                    Text("Deny")
                }
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Extension, contentDescription = null)
                Text("WebExtensions")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { xpiPickerLauncher.launch("*/*") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Install .xpi File")
                }

                statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (isLoading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (extensions.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No extensions installed.")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(extensions, key = { it.id }) { ext ->
                            val title = ext.metaData?.name ?: ext.id
                            val version = ext.metaData?.version
                            val isEnabled = ext.metaData?.enabled ?: true

                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(title, style = MaterialTheme.typography.bodyLarge)
                                        if (!version.isNullOrBlank()) {
                                            Text("v$version", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    Switch(
                                        checked = isEnabled,
                                        onCheckedChange = { checked ->
                                            scope.launch {
                                                try {
                                                    extensionManager.setEnabled(ext, checked)
                                                    extensions = extensionManager.listExtensions()
                                                    statusMessage = null
                                                } catch (e: Exception) {
                                                    statusMessage = "Failed to update state: ${e.message}"
                                                }
                                            }
                                        }
                                    )
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    extensionManager.uninstall(ext)
                                                    extensions = extensionManager.listExtensions()
                                                    statusMessage = "Removed $title."
                                                } catch (e: Exception) {
                                                    statusMessage = "Uninstall failed: ${e.message}"
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Uninstall $title",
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
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

private typealias WebExtensionControllerAllowOrDeny = org.mozilla.geckoview.AllowOrDeny

private data class PendingInstallPrompt(
    val extensionName: String,
    val permissions: List<String>,
    val origins: List<String>,
    val onDecision: (Boolean) -> Unit
)
