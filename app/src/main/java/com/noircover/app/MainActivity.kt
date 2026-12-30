package com.noircover.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.noircover.app.data.ExportResult
import com.noircover.app.data.PrimaryPickerMode
import com.noircover.app.imaging.GalleryPickerHelper
import com.noircover.app.ui.EditorViewModel
import com.noircover.app.ui.MainScreen
import com.noircover.app.ui.theme.NoirCoverTheme

class MainActivity : ComponentActivity() {

    private enum class PendingExportAction {
        CURRENT,
        ALL_REMAINING
    }

    private val viewModel: EditorViewModel by viewModels()
    private var pendingAppendToQueue: Boolean = false
    private var pendingExportAction: PendingExportAction = PendingExportAction.CURRENT

    private val externalGalleryLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val append = pendingAppendToQueue
        pendingAppendToQueue = false
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uris = GalleryPickerHelper.extractUrisFromResult(result.data)
        if (uris.isNotEmpty()) {
            viewModel.openImages(uris, appendToQueue = append)
        }
    }

    private val systemPhotoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris: List<Uri> ->
        val append = pendingAppendToQueue
        pendingAppendToQueue = false
        if (uris.isNotEmpty()) {
            viewModel.openImages(uris, appendToQueue = append)
        }
    }

    private val openDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val append = pendingAppendToQueue
        pendingAppendToQueue = false
        if (uris.isEmpty()) return@registerForActivityResult
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Non-persistable provider; URI remains valid for current session.
            }
        }
        viewModel.openImages(uris, appendToQueue = append)
    }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            runPendingExportAction()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#0E0E10")),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#0E0E10"))
        )
        super.onCreate(savedInstanceState)

        handleIncomingIntent(intent)

        setContent {
            NoirCoverTheme {
                MainScreen(
                    viewModel = viewModel,
                    installedGalleriesProvider = { GalleryPickerHelper.queryExternalGalleryApps(this) },
                    onPickPrimary = ::launchPrimaryPicker,
                    onPickDocument = ::launchDocumentPicker,
                    onRequestExportCurrent = { triggerExportWithLegacyPermissionCheck(PendingExportAction.CURRENT) },
                    onRequestExportAll = { triggerExportWithLegacyPermissionCheck(PendingExportAction.ALL_REMAINING) },
                    onShareSingle = { result -> shareExportedCovers(listOf(result)) },
                    onShareBatch = ::shareExportedCovers
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun launchPrimaryPicker(appendToQueue: Boolean) {
        pendingAppendToQueue = appendToQueue
        val prefs = viewModel.uiState.value.pickerPreferences
        try {
            when (prefs.primaryMode) {
                PrimaryPickerMode.EXTERNAL_GALLERY -> {
                    val built = GalleryPickerHelper.buildExternalGalleryIntent(
                        context = this,
                        preferredPackage = prefs.preferredGalleryPackage
                    )
                    if (built.fellBackFromMissingPackage) {
                        val name = prefs.preferredGalleryLabel ?: "saved gallery app"
                        viewModel.showMessage("$name is unavailable — choose another gallery app.")
                    }
                    externalGalleryLauncher.launch(built.intent)
                }

                PrimaryPickerMode.SYSTEM_PHOTO_PICKER -> {
                    systemPhotoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            }
        } catch (_: ActivityNotFoundException) {
            viewModel.showMessage("No gallery app available — opening file browser.")
            launchDocumentPicker(appendToQueue)
        }
    }

    private fun launchDocumentPicker(appendToQueue: Boolean) {
        pendingAppendToQueue = appendToQueue
        try {
            openDocumentsLauncher.launch(arrayOf("image/*"))
        } catch (_: ActivityNotFoundException) {
            pendingAppendToQueue = false
            viewModel.showMessage("No file browser available on this device.")
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uris = GalleryPickerHelper.extractUrisFromShareIntent(intent)
        if (uris.isNotEmpty()) {
            viewModel.openImages(uris, appendToQueue = false)
        }
    }

    private fun triggerExportWithLegacyPermissionCheck(action: PendingExportAction) {
        pendingExportAction = action
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        runPendingExportAction()
    }

    private fun runPendingExportAction() {
        when (pendingExportAction) {
            PendingExportAction.CURRENT -> viewModel.exportCurrentCover()
            PendingExportAction.ALL_REMAINING -> viewModel.exportAllRemaining()
        }
    }

    private fun shareExportedCovers(results: List<ExportResult>) {
        if (results.isEmpty()) return
        if (results.size == 1) {
            val single = results.first()
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = single.format.mimeType
                putExtra(Intent.EXTRA_STREAM, single.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share Album Cover"))
            return
        }

        val mimeTypes = results.map { it.format.mimeType }.distinct()
        val combinedMime = if (mimeTypes.size == 1) mimeTypes.first() else "image/*"
        val uris = ArrayList(results.map { it.uri })
        val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = combinedMime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share ${results.size} Album Covers"))
    }
}
