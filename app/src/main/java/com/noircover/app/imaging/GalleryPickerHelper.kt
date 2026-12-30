package com.noircover.app.imaging

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.IntentCompat

data class ExternalGalleryApp(
    val packageName: String,
    val label: String,
    val supportsPick: Boolean,
    val supportsGetContent: Boolean
)

data class BuiltGalleryIntent(
    val intent: Intent,
    val fellBackFromMissingPackage: Boolean
)

object GalleryPickerHelper {

    fun queryExternalGalleryApps(context: Context): List<ExternalGalleryApp> {
        val pm = context.packageManager
        val selfPkg = context.packageName

        val pickIntent = basePickIntent()
        val getContentIntent = baseGetContentIntent()

        val pickInfos = queryActivities(pm, pickIntent)
        val getContentInfos = queryActivities(pm, getContentIntent)

        val map = LinkedHashMap<String, ExternalGalleryApp>()

        for (info in pickInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPkg) continue
            val label = info.loadLabel(pm).toString().ifBlank { pkg }
            val existing = map[pkg]
            map[pkg] = if (existing == null) {
                ExternalGalleryApp(
                    packageName = pkg,
                    label = label,
                    supportsPick = true,
                    supportsGetContent = false
                )
            } else {
                existing.copy(supportsPick = true)
            }
        }

        for (info in getContentInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPkg) continue
            val label = info.loadLabel(pm).toString().ifBlank { pkg }
            val existing = map[pkg]
            map[pkg] = if (existing == null) {
                ExternalGalleryApp(
                    packageName = pkg,
                    label = label,
                    supportsPick = false,
                    supportsGetContent = true
                )
            } else {
                existing.copy(supportsGetContent = true)
            }
        }

        return map.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun buildExternalGalleryIntent(
        context: Context,
        preferredPackage: String?
    ): BuiltGalleryIntent {
        val pm = context.packageManager
        var fellBackFromMissingPackage = false

        if (!preferredPackage.isNullOrBlank()) {
            val targetedPick = basePickIntent().apply {
                setPackage(preferredPackage)
            }
            if (resolveActivity(pm, targetedPick) != null) {
                return BuiltGalleryIntent(targetedPick, fellBackFromMissingPackage = false)
            }

            val targetedGetContent = baseGetContentIntent().apply {
                setPackage(preferredPackage)
            }
            if (resolveActivity(pm, targetedGetContent) != null) {
                return BuiltGalleryIntent(targetedGetContent, fellBackFromMissingPackage = false)
            }

            fellBackFromMissingPackage = true
        }

        val pickBase = basePickIntent()
        val chooserBase = if (queryActivities(pm, pickBase).isNotEmpty()) {
            pickBase
        } else {
            baseGetContentIntent()
        }

        val chooser = Intent.createChooser(chooserBase, "Select Gallery App").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return BuiltGalleryIntent(
            intent = chooser,
            fellBackFromMissingPackage = fellBackFromMissingPackage
        )
    }

    fun extractUrisFromResult(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val result = LinkedHashSet<Uri>()

        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { result.add(it) }
            }
        } else {
            data.data?.let { result.add(it) }
        }

        return result.toList()
    }

    fun extractUrisFromShareIntent(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val type = intent.type ?: ""
        if (type.isNotEmpty() && !type.startsWith("image/") && type != "*/*") {
            return emptyList()
        }
        val result = LinkedHashSet<Uri>()

        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { result.add(it) }
                if (result.isEmpty()) {
                    val clip = intent.clipData
                    if (clip != null && clip.itemCount > 0) {
                        clip.getItemAt(0)?.uri?.let { result.add(it) }
                    }
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.forEach { uri -> if (uri != null) result.add(uri) }
                val clip = intent.clipData
                if (clip != null && clip.itemCount > 0) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { result.add(it) }
                    }
                }
            }
        }

        return result.toList()
    }

    private fun basePickIntent(): Intent {
        return Intent(Intent.ACTION_PICK).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun baseGetContentIntent(): Intent {
        return Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun queryActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
    }

    private fun resolveActivity(pm: PackageManager, intent: Intent): ResolveInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
    }
}
