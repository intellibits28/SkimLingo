package ai.voxnexus.mt.demo.epub

import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Android SAF bridge over [EpubWorkspaceImporter].
 * Copies user-selected EPUB URIs into `noBackupFilesDir/epub-workspaces` without modifying the source
 * or introducing Room, WorkManager, Foreground Service, or engine/text-adapter dependencies.
 */
class AndroidEpubIntake(
    private val context: Context,
    config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val workspaceRoot = File(context.noBackupFilesDir, WORKSPACE_DIR_NAME)
    private val importer = EpubWorkspaceImporter(
        workspaceRoot = workspaceRoot,
        freeSpaceProvider = { dir ->
            val storage = context.getSystemService(StorageManager::class.java)
            runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }
                .getOrElse { dir.usableSpace }
        },
        config = config,
    )

    suspend fun importUri(
        uri: Uri,
        onProgress: (Float) -> Unit = {},
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): EpubIntakeResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var displayName = DEFAULT_NAME
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        importer.importStream(
            openStream = {
                resolver.openInputStream(uri)
                    ?: throw IOException("Unable to open input stream for selected EPUB URI")
            },
            displayName = displayName,
            knownSizeBytes = size.takeIf { it > 0L },
            onProgress = onProgress,
            isCancelled = { cancelled.get() },
        )
    }

    fun deleteWorkspace(workspace: ValidatedEpubWorkspace): Boolean =
        importer.deleteWorkspace(workspace)

    companion object {
        private const val WORKSPACE_DIR_NAME = "epub-workspaces"
        private const val DEFAULT_NAME = "book.epub"
    }
}
