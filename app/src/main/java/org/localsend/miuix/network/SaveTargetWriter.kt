package org.localsend.miuix.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import org.localsend.miuix.R
import org.localsend.miuix.model.FileItem
import org.localsend.miuix.model.SaveTarget
import org.localsend.miuix.util.SavePathHelper
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

internal enum class MediaStoreCategory {
    IMAGE,
    VIDEO,
    AUDIO,
    DOWNLOADS,
}

internal fun classifyMediaStoreCategory(
    mimeType: String,
    isCategorized: Boolean,
): MediaStoreCategory {
    if (!isCategorized) return MediaStoreCategory.DOWNLOADS
    return when {
        mimeType.startsWith("image/", ignoreCase = true) -> MediaStoreCategory.IMAGE
        mimeType.startsWith("video/", ignoreCase = true) -> MediaStoreCategory.VIDEO
        mimeType.startsWith("audio/", ignoreCase = true) -> MediaStoreCategory.AUDIO
        else -> MediaStoreCategory.DOWNLOADS
    }
}

/**
 * SaveTarget 落盘：MediaStore 公共目录与 SAF 目录树的写入流获取、
 * 重名规避、IS_PENDING 确认与失败回滚删除。
 */
internal class SaveTargetWriter(
    private val context: Context,
) {
    private val deferredStagingStore = DeferredStagingStore(context.filesDir)

    /**
     * 打开文件写入流。默认走公共 Download（MediaStore），用户自定义时走 SAF 目录树。
     * 返回目标流；MediaStore 路径写入完成后需调用 [confirmMediaStoreWrite] 清除 IS_PENDING 标记。
     *
     * [deferCommit] 为 true 时用于「流式校验待确认」的文件：SAF 目标先写入应用私有持久目录，
     * 校验通过后由 [captureDeferredWrite] 返回的写入句柄确认；MediaStore 本身以 IS_PENDING 隐藏。
     */
    internal fun openSaveStream(
        fileItem: FileItem,
        target: SaveTarget,
        deferCommit: Boolean = false,
        getAutoCategorizeMedia: () -> Boolean,
    ): OutputStream =
        when (target) {
            is SaveTarget.MediaStoreTarget -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    throw IllegalStateException(context.getString(R.string.msg_mediastore_requires_q))
                }
                val pathInfo =
                    org.localsend.miuix.util.SavePathHelper
                        .resolve(fileItem.name)
                val isCategorized = getAutoCategorizeMedia()
                val category = classifyMediaStoreCategory(fileItem.mimeType, isCategorized)
                val (baseDir, collection) =
                    when (category) {
                        MediaStoreCategory.IMAGE ->
                            Environment.DIRECTORY_PICTURES + "/LocalSend" to
                                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        MediaStoreCategory.VIDEO ->
                            Environment.DIRECTORY_MOVIES + "/LocalSend" to
                                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        MediaStoreCategory.AUDIO ->
                            Environment.DIRECTORY_MUSIC + "/LocalSend" to
                                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        MediaStoreCategory.DOWNLOADS ->
                            Environment.DIRECTORY_DOWNLOADS + "/LocalSend" to
                                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    }
                val relativePath =
                    org.localsend.miuix.util.SavePathHelper
                        .buildMediaStoreRelativePath(baseDir, pathInfo.subDirectory)
                val displayName = uniqueMediaName(pathInfo.fileName, relativePath, collection)
                val values =
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                        put(MediaStore.MediaColumns.MIME_TYPE, fileItem.mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                val uri =
                    context.contentResolver.insert(collection, values)
                        ?: throw IllegalStateException(context.getString(R.string.msg_cannot_create_public_download))
                // 记录实际写入的 Uri（文件名可能被系统自动加后缀），完成后用于清除 PENDING
                fileItem.mediaStoreUri = uri
                fileItem.name = if (pathInfo.subDirectory.isNotEmpty()) "${pathInfo.subDirectory}/$displayName" else displayName
                context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException(context.getString(R.string.msg_cannot_open_public_download))
            }
            is SaveTarget.UriTarget -> {
                val root =
                    DocumentFile.fromTreeUri(context, target.treeUri)
                        ?: throw IllegalStateException(context.getString(R.string.msg_cannot_access_custom_dir))
                val pathInfo =
                    org.localsend.miuix.util.SavePathHelper
                        .resolve(fileItem.name)
                val segments =
                    org.localsend.miuix.util.SavePathHelper
                        .splitSegments(pathInfo.subDirectory)
                var currentDir = root
                for (segment in segments) {
                    val found = currentDir.findFile(segment)
                    currentDir =
                        if (found != null && found.isDirectory) {
                            found
                        } else {
                            currentDir.createDirectory(segment)
                                ?: throw IllegalStateException(context.getString(R.string.msg_cannot_create_custom_file))
                        }
                }
                val existing = currentDir.listFiles().mapNotNull { it.name }.toHashSet()
                val uniqueName = uniqueTreeName(pathInfo.fileName, existing)
                fileItem.name = if (pathInfo.subDirectory.isNotEmpty()) "${pathInfo.subDirectory}/$uniqueName" else uniqueName
                if (deferCommit) {
                    val stagedFile = deferredStagingStore.create()
                    fileItem.mediaStoreUri = Uri.fromFile(stagedFile)
                    FileOutputStream(stagedFile)
                } else {
                    val created =
                        currentDir.createFile(fileItem.mimeType, uniqueName)
                            ?: throw IllegalStateException(context.getString(R.string.msg_cannot_create_custom_file))
                    fileItem.mediaStoreUri = created.uri
                    context.contentResolver.openOutputStream(created.uri)
                        ?: throw IllegalStateException(context.getString(R.string.msg_cannot_create_custom_file))
                }
            }
        }

    /** MediaStore 写入完成后清除 IS_PENDING，使文件在文件管理器中立即可见；返回是否确认成功。 */
    internal fun confirmMediaStoreWrite(fileItem: FileItem): Boolean {
        val uri = fileItem.mediaStoreUri ?: return false
        return confirmMediaStoreWrite(uri)
    }

    private fun confirmMediaStoreWrite(uri: Uri): Boolean =
        try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, values, null, null) > 0
        } catch (ignored: Exception) {
            false
        }

    /** 捕获此次上传的 URI。过期或替换回调可以晚于下一次上传执行，不能再读取共享 URI。 */
    internal fun captureDeferredWrite(
        fileItem: FileItem,
        target: SaveTarget,
    ): DeferredWrite<Uri>? {
        val uploadUri = fileItem.mediaStoreUri ?: return null
        val requestedName = fileItem.name
        return DeferredWrite(
            ownedUri = uploadUri,
            commitOwned = commit@{ uri, recordFinal ->
                if (fileItem.mediaStoreUri != uri) return@commit false
                when (target) {
                    is SaveTarget.MediaStoreTarget -> confirmMediaStoreWrite(uri)
                    is SaveTarget.UriTarget -> {
                        val stagedFile = stagedFileFor(uri) ?: return@commit false
                        commitStagedCopy(
                            copyToFinal = copy@{
                                val (savedName, savedUri) =
                                    copyStagedFile(requestedName, fileItem.mimeType, target, stagedFile, recordFinal)
                                        ?: return@copy false
                                fileItem.name = savedName
                                fileItem.mediaStoreUri = savedUri
                                true
                            },
                            deleteStaged = { deferredStagingStore.delete(stagedFile) },
                        )
                    }
                }
            },
            deleteOwned = { deleteSavedUri(it, target) },
        )
    }

    /** 复制前登记新建 URI，确保复制、关闭流失败时都能清理这份目标文件。 */
    private fun copyStagedFile(
        requestedName: String,
        mimeType: String,
        target: SaveTarget.UriTarget,
        stagedFile: File,
        recordFinal: (Uri) -> Unit,
    ): Pair<String, Uri>? {
        val root = DocumentFile.fromTreeUri(context, target.treeUri) ?: return null
        val pathInfo = SavePathHelper.resolve(requestedName)
        var parent = root
        for (segment in SavePathHelper.splitSegments(pathInfo.subDirectory)) {
            val existingDirectory = parent.findFile(segment)
            parent =
                when {
                    existingDirectory == null -> parent.createDirectory(segment) ?: return null
                    existingDirectory.isDirectory -> existingDirectory
                    else -> return null
                }
        }
        val existing =
            parent
                .listFiles()
                .mapNotNull { it.name }
                .toHashSet()
        val uniqueName = uniqueTreeName(pathInfo.fileName, existing)
        val created = parent.createFile(mimeType, uniqueName) ?: return null
        val uri = created.uri
        recordFinal(uri)
        stagedFile.inputStream().use { input ->
            val output = context.contentResolver.openOutputStream(uri) ?: return null
            output.use { input.copyTo(it, 128 * 1024) }
        }
        val name = if (pathInfo.subDirectory.isNotEmpty()) "${pathInfo.subDirectory}/$uniqueName" else uniqueName
        return name to uri
    }

    /** 清理进程被杀遗留的应用私有待确认文件，不扫描用户选择的 SAF 目录。 */
    internal fun sweepOrphanedTempFiles(): Int = deferredStagingStore.sweep()

    private fun stagedFileFor(uri: Uri): File? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        return File(path).takeIf(deferredStagingStore::owns)
    }

    private val allocatedMediaNames = ConcurrentHashMap.newKeySet<String>()

    /** 基于 MediaStore 指定目标集合与子目录列表生成不重复的文件名。 */
    private fun uniqueMediaName(
        name: String,
        relativePath: String = Environment.DIRECTORY_DOWNLOADS + "/LocalSend/",
        collection: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else Uri.EMPTY,
    ): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return name
        val existing = HashSet<String>()
        try {
            val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
            val selectionArgs = arrayOf(relativePath)
            context.contentResolver
                .query(collection, projection, selection, selectionArgs, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        if (index != -1 && !cursor.isNull(index)) {
                            existing.add(cursor.getString(index))
                        }
                    }
                }
        } catch (ignored: Exception) {
        }
        existing.addAll(allocatedMediaNames)
        var result = name
        if (result in existing) {
            val base = name.substringBeforeLast('.', "").ifEmpty { name }
            val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
            var counter = 1
            while ("$base ($counter)$ext" in existing) counter++
            result = "$base ($counter)$ext"
        }
        allocatedMediaNames.add(result)
        return result
    }

    private fun uniqueTreeName(
        name: String,
        existing: Set<String>,
    ): String {
        if (name !in existing) return name
        val base = name.substringBeforeLast('.', "").ifEmpty { name }
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var counter = 1
        while ("$base ($counter)$ext" in existing) counter++
        return "$base ($counter)$ext"
    }

    /** 删除已写入的文件（用于传输取消或 sha256 校验失败后的临时文件清理）。 */
    internal fun deleteSavedFile(
        fileItem: FileItem,
        target: SaveTarget,
    ) {
        val uri = fileItem.mediaStoreUri ?: return
        deleteOwnedUri(uri) { deleteSavedUri(it, target) }
    }

    private fun deleteSavedUri(
        uri: Uri,
        target: SaveTarget,
    ): Boolean =
        when (target) {
            is SaveTarget.MediaStoreTarget -> {
                context.contentResolver.delete(uri, null, null) > 0
            }
            is SaveTarget.UriTarget -> {
                if (uri.scheme == "file") {
                    stagedFileFor(uri)?.let(deferredStagingStore::delete) == true
                } else {
                    DocumentFile.fromSingleUri(context, uri)?.delete() == true
                }
            }
        }

    /** 释放已分配的 MediaStore 文件名占位（服务停止时调用）。 */
    internal fun clearAllocatedNames() {
        allocatedMediaNames.clear()
    }
}

/** One upload owns its staged resource and any output created during a failed commit. */
internal class DeferredWrite<T : Any>(
    ownedUri: T,
    private val commitOwned: (T, (T) -> Unit) -> Boolean,
    private val deleteOwned: (T) -> Boolean,
) {
    private var stagedUri: T? = ownedUri
    private var finalUri: T? = null
    private var settled = false

    @Synchronized
    fun commit(): Boolean {
        val source = stagedUri ?: return false
        if (settled) return false
        settled = true
        val committed = runCatching { commitOwned(source) { finalUri = it } }.getOrDefault(false)
        if (committed) {
            stagedUri = null
            finalUri = null
        } else {
            discardFinal()
        }
        return committed
    }

    @Synchronized
    fun discard() {
        settled = true
        discardFinal()
        if (deleteOwnedUri(stagedUri, deleteOwned)) stagedUri = null
    }

    private fun discardFinal() {
        if (deleteOwnedUri(finalUri, deleteOwned)) finalUri = null
    }
}
