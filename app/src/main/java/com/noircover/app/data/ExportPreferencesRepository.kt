package com.noircover.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.exportDataStore: DataStore<Preferences> by preferencesDataStore(name = "noircover_prefs")

class ExportPreferencesRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_PRESET = stringPreferencesKey("default_resolution_preset")
        val DEFAULT_CUSTOM_SIZE = intPreferencesKey("default_custom_size")
        val DEFAULT_FORMAT = stringPreferencesKey("default_export_format")
        val PRIMARY_PICKER_MODE = stringPreferencesKey("primary_picker_mode")
        val PREFERRED_GALLERY_PACKAGE = stringPreferencesKey("preferred_gallery_package")
        val PREFERRED_GALLERY_LABEL = stringPreferencesKey("preferred_gallery_label")
        val SUBJECT_ENABLED_DEFAULT = booleanPreferencesKey("subject_enabled_default")
        val SUBJECT_DEFAULT_ANCHOR = stringPreferencesKey("subject_default_anchor")
    }

    val defaultExportConfig: Flow<ExportConfig> = context.exportDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val presetName = prefs[Keys.DEFAULT_PRESET]
            val preset = ResolutionPreset.entries.firstOrNull { it.name == presetName }
                ?: ResolutionPreset.NATIVE
            val customSize = (prefs[Keys.DEFAULT_CUSTOM_SIZE] ?: DEFAULT_CUSTOM_SIZE)
                .coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)
            val formatName = prefs[Keys.DEFAULT_FORMAT]
            val format = ExportFormat.entries.firstOrNull { it.name == formatName }
                ?: ExportFormat.PNG
            ExportConfig(
                preset = preset,
                customSize = customSize,
                format = format
            )
        }

    val pickerPreferences: Flow<PickerPreferences> = context.exportDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val modeName = prefs[Keys.PRIMARY_PICKER_MODE]
            val mode = PrimaryPickerMode.entries.firstOrNull { it.name == modeName }
                ?: PrimaryPickerMode.EXTERNAL_GALLERY
            PickerPreferences(
                primaryMode = mode,
                preferredGalleryPackage = prefs[Keys.PREFERRED_GALLERY_PACKAGE],
                preferredGalleryLabel = prefs[Keys.PREFERRED_GALLERY_LABEL]
            )
        }

    val subjectPreferences: Flow<SubjectPreferences> = context.exportDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val enabled = prefs[Keys.SUBJECT_ENABLED_DEFAULT] ?: true
            val anchorName = prefs[Keys.SUBJECT_DEFAULT_ANCHOR]
            val anchor = SubjectCenterAnchor.entries.firstOrNull { it.name == anchorName }
                ?: SubjectCenterAnchor.BOUNDING_BOX
            SubjectPreferences(
                enabledByDefault = enabled,
                defaultAnchor = anchor
            )
        }

    suspend fun saveDefaults(config: ExportConfig) {
        val safeCustom = config.customSize.coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)
        context.exportDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_PRESET] = config.preset.name
            prefs[Keys.DEFAULT_CUSTOM_SIZE] = safeCustom
            prefs[Keys.DEFAULT_FORMAT] = config.format.name
        }
    }

    suspend fun saveSubjectPreferences(subject: SubjectPreferences) {
        context.exportDataStore.edit { prefs ->
            prefs[Keys.SUBJECT_ENABLED_DEFAULT] = subject.enabledByDefault
            prefs[Keys.SUBJECT_DEFAULT_ANCHOR] = subject.defaultAnchor.name
        }
    }

    suspend fun saveSubjectEnabled(enabled: Boolean) {
        context.exportDataStore.edit { prefs ->
            prefs[Keys.SUBJECT_ENABLED_DEFAULT] = enabled
        }
    }

    suspend fun saveSettings(
        config: ExportConfig,
        picker: PickerPreferences,
        subject: SubjectPreferences? = null
    ) {
        val safeCustom = config.customSize.coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)
        context.exportDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_PRESET] = config.preset.name
            prefs[Keys.DEFAULT_CUSTOM_SIZE] = safeCustom
            prefs[Keys.DEFAULT_FORMAT] = config.format.name
            prefs[Keys.PRIMARY_PICKER_MODE] = picker.primaryMode.name
            if (picker.preferredGalleryPackage != null) {
                prefs[Keys.PREFERRED_GALLERY_PACKAGE] = picker.preferredGalleryPackage
            } else {
                prefs.remove(Keys.PREFERRED_GALLERY_PACKAGE)
            }
            if (picker.preferredGalleryLabel != null) {
                prefs[Keys.PREFERRED_GALLERY_LABEL] = picker.preferredGalleryLabel
            } else {
                prefs.remove(Keys.PREFERRED_GALLERY_LABEL)
            }
            if (subject != null) {
                prefs[Keys.SUBJECT_ENABLED_DEFAULT] = subject.enabledByDefault
                prefs[Keys.SUBJECT_DEFAULT_ANCHOR] = subject.defaultAnchor.name
            }
        }
    }
}
