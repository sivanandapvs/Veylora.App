package com.tmplayer.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Video players installed on this device that handle `ACTION_VIEW` for video.
 */
object InstalledPlayers {

    private const val TAG = "InstalledPlayers"

    internal const val FILE_ADDRESS = "content://media/external/video/media/1"
    internal const val STREAM_ADDRESS = "http://127.0.0.1/video.mp4"

    class Found(val app: ExternalApp, val icon: Drawable?)

    internal fun probe(address: String): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(address), "video/*")

    suspend fun find(context: Context): List<Found> = withContext(Dispatchers.Default) {
        runCatching { findNow(context) }.onFailure { Log.w(TAG, "Could not list players", it) }.getOrDefault(emptyList())
    }

    private fun findNow(context: Context): List<Found> {
        val pm = context.packageManager
        val files = pm.resolve(probe(FILE_ADDRESS))
        val streams = pm.resolve(probe(STREAM_ADDRESS))
        val icons = HashMap<String, Drawable?>()
        val raw = ArrayList<ExternalApp>()
        fun add(info: ResolveInfo, file: Boolean, stream: Boolean) {
            val activity = info.activityInfo ?: return
            if (!activity.exported || !activity.enabled) return
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault("")
            raw += ExternalApp(activity.packageName, activity.name, label, acceptsFile = file, acceptsStream = stream)
            if (activity.packageName !in icons) icons[activity.packageName] = runCatching { info.loadIcon(pm) }.getOrNull()
        }
        val streamKeys = streams.mapNotNull { it.activityInfo?.let { a -> a.packageName to a.name } }.toSet()
        val fileKeys = files.mapNotNull { it.activityInfo?.let { a -> a.packageName to a.name } }.toSet()
        for (info in files) {
            val a = info.activityInfo ?: continue
            add(info, file = true, stream = (a.packageName to a.name) in streamKeys)
        }
        for (info in streams) {
            val a = info.activityInfo ?: continue
            if ((a.packageName to a.name) !in fileKeys) add(info, file = false, stream = true)
        }
        return ExternalPlay.order(raw, context.packageName).map { Found(it, icons[it.packageName]) }
    }

    private fun PackageManager.resolve(intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            @Suppress("DEPRECATION")
            queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }
}
