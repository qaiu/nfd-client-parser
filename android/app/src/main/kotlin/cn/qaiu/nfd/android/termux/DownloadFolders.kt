package cn.qaiu.nfd.android.termux

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException

/**
 * System-folder-picker helpers: persist a tree grant, probe whether the app can write through
 * SAF, and copy a completed download into the picked folder when the filesystem path is not
 * writable (typical for the embedded runtime under scoped storage).
 */
object DownloadFolders {

    private const val WRITE_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun persist(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(uri, WRITE_FLAGS)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun release(context: Context, uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(uri, WRITE_FLAGS)
        } catch (_: SecurityException) {
            // The grant may already have been dropped.
        }
    }

    fun pathFromTree(uri: Uri, externalRoot: String): String? {
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        return StoragePaths.fromTreeDocument(uri.authority, documentId, externalRoot)
    }

    fun canWrite(context: Context, treeUri: Uri): Boolean {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        if (!tree.canWrite()) return false
        val name = StoragePaths.uniqueDisplayName(
            tree.listFiles().mapNotNull { it.name }.toSet(),
            ".nfd-write-test.tmp",
        )
        val created = tree.createFile("application/octet-stream", name) ?: return false
        return try {
            context.contentResolver.openOutputStream(created.uri, "w")?.use { it.write(1) }
                ?: return false
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            created.delete()
        }
    }

    /**
     * Copies a finished download into the picked folder. [relativeDir] recreates the netdisk folder
     * path below the tree root (for example `a/b`), so folder downloads keep their structure there too.
     */
    fun copyIntoTree(context: Context, treeUri: Uri, file: File, fileName: String, relativeDir: String = ""): Uri {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("无法打开所选文件夹")
        if (!file.isFile) throw IOException("下载文件不存在")
        val folder = openFolder(tree, relativeDir)
        val name = StoragePaths.uniqueDisplayName(folder.listFiles().mapNotNull { it.name }.toSet(), fileName)
        val target = folder.createFile(mimeOf(fileName), name)
            ?: throw IOException("无法在所选文件夹中创建 $name")
        try {
            val output = context.contentResolver.openOutputStream(target.uri, "w")
                ?: throw IOException("无法写入所选文件夹")
            output.use { dest -> file.inputStream().use { src -> src.copyTo(dest) } }
        } catch (ex: Exception) {
            target.delete()
            if (ex is IOException) throw ex
            throw IOException("无法写入所选文件夹", ex)
        }
        return target.uri
    }

    /** Walks or creates the nested folders of [relativeDir] below [tree], reusing existing ones by name. */
    private fun openFolder(tree: DocumentFile, relativeDir: String): DocumentFile {
        if (relativeDir.isBlank()) return tree
        var folder = tree
        for (raw in relativeDir.split('/', '\\')) {
            val name = raw.trim()
            if (name.isEmpty() || name == "." || name == "..") continue
            val existing = folder.findFile(name)
            folder = if (existing != null && existing.isDirectory) {
                existing
            } else {
                folder.createDirectory(name) ?: throw IOException("无法在所选文件夹中创建 $name")
            }
        }
        return folder
    }

    fun openIntent(treeUri: Uri): Intent {
        val document = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        return Intent(Intent.ACTION_VIEW).setDataAndType(document, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun mimeOf(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "zip", "7z", "rar" -> "application/zip"
            "pdf" -> "application/pdf"
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}
