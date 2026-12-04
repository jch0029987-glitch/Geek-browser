package com.jeremy.browser.extensions

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.suspendCancellableCoroutine
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WebExtensionManager(
    private val context: Context,
    private val controller: WebExtensionController
) {
    fun setInstallPromptDelegate(
        onInstallPrompt: (
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>
        ) -> GeckoResult<AllowOrDeny>
    ) {
        controller.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPrompt(
                extension: WebExtension,
                permissions: Array<out String>?,
                origins: Array<out String>?,
                dataCollectionPermissions: Array<out String>?
            ): GeckoResult<AllowOrDeny>? {
                return onInstallPrompt(
                    extension,
                    permissions?.map { it }?.toTypedArray() ?: emptyArray(),
                    origins?.map { it }?.toTypedArray() ?: emptyArray(),
                    dataCollectionPermissions?.map { it }?.toTypedArray() ?: emptyArray()
                )
            }
        }
    }

    suspend fun listExtensions(): List<WebExtension> =
        controller.list().await()

    suspend fun installFromUri(uri: String): WebExtension =
        controller.install(uri).await()

    suspend fun copyXpiToInternalStorage(inputStream: InputStream, fileName: String = "extension.xpi"): File {
        val extDir = File(context.filesDir, "extensions").apply { mkdirs() }
        val safeName = fileName.substringAfterLast('/').ifBlank { "extension.xpi" }
        val outFile = File(extDir, safeName)
        inputStream.use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return outFile
    }

    fun toFileUriString(file: File): String = Uri.fromFile(file).toString()

    suspend fun setEnabled(extension: WebExtension, enabled: Boolean): WebExtension {
        return if (enabled) {
            controller.enable(extension, WebExtensionController.EnableSource.USER).await()
        } else {
            controller.disable(extension, WebExtensionController.EnableSource.USER).await()
        }
    }

    suspend fun uninstall(extension: WebExtension) {
        controller.uninstall(extension).await()
    }
}

private suspend fun <T> GeckoResult<T>.await(): T =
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
                        error ?: IllegalStateException("GeckoResult failed without exception")
                    )
                }
                GeckoResult<Void>()
            }
        )
    }
