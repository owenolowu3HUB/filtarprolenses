package com.flatcam.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java.io.FileDescriptor
import java.io.IOException

/**
 * A memory card or USB drive plugged into the phone, as somewhere to save video.
 *
 * Android does not let an app write to a removable drive directly. The user picks a folder on it once and the app
 * keeps that permission; files are then created inside that folder.
 */
object ExternalCard {
    class Card(val uuid: String, val name: String, val volume: StorageVolume)

    private const val PREFIX = "cardFolder_"

    /** The first removable drive that is mounted, or null. */
    fun find(context: Context): Card? {
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val volume = manager.storageVolumes.firstOrNull {
            it.isRemovable && !it.isPrimary && it.state == Environment.MEDIA_MOUNTED
        } ?: return null
        val name = try { volume.getDescription(context) } catch (_: Exception) { null } ?: "External card"
        return Card(volume.uuid ?: name, name, volume)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("filtarpro", Context.MODE_PRIVATE)

    /** The folder the user chose on this drive, if the permission is still held. */
    fun folderFor(context: Context, card: Card): Uri? {
        val saved = prefs(context).getString(PREFIX + card.uuid, null) ?: return null
        val uri = Uri.parse(saved)
        val held = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return if (held) uri else null
    }

    /** The screen that lets the user pick a folder on the drive. */
    fun pickerIntent(card: Card): Intent = card.volume.createOpenDocumentTreeIntent()

    /** Keeps the permission the user just gave. Returns false if the choice cannot be used. */
    fun remember(context: Context, card: Card, tree: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs(context).edit().putString(PREFIX + card.uuid, tree.toString()).apply()
            true
        } catch (_: Exception) { false }
    }

    /** A new, empty file in the chosen folder. */
    @Throws(IOException::class)
    fun create(context: Context, folder: Uri, name: String, mime: String): Uri {
        val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        return DocumentsContract.createDocument(context.contentResolver, parent, mime, name)
            ?: throw IOException("The card would not create a file. Is it full or write protected?")
    }

    fun isCardFile(context: Context, uri: Uri): Boolean = try { DocumentsContract.isDocumentUri(context, uri) } catch (_: Exception) { false }

    fun delete(context: Context, uri: Uri) {
        try { DocumentsContract.deleteDocument(context.contentResolver, uri) } catch (_: Exception) {}
    }

    /** (free, total) bytes on the drive, or null if the phone does not let the app ask (before Android 11). */
    fun space(card: Card): Pair<Long, Long>? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return try {
            val dir = card.volume.directory ?: return null
            val st = android.os.StatFs(dir.path)
            Pair(st.availableBytes, st.totalBytes)
        } catch (_: Exception) { null }
    }

    /** Free space on the drive that an open file is on, or null if the phone does not say. */
    fun freeBytes(fd: FileDescriptor): Long? = try {
        val s = android.system.Os.fstatvfs(fd)
        s.f_bavail * s.f_frsize
    } catch (_: Exception) { null }
}
