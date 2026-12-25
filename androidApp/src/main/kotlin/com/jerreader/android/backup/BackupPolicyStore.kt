package com.jerreader.android.backup

import androidx.core.content.edit
import android.content.Context
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupProfile
import com.jerreader.shared.library.LibraryBackupScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A missing setting on an upgraded installation is the old three-scope
 * default. Never add book files when a saved choice or install history is ambiguous. */
internal fun initialBackupScopes(
    saved: Set<String>?,
    hasBackupHistory: Boolean,
    installedAt: Long?,
    lastUpdatedAt: Long?
): Set<LibraryBackupScope> {
    val previous = LibraryBackupPolicy().automaticScopes
    if (saved != null) {
        return LibraryBackupScope.entries.filterTo(mutableSetOf()) { it.name in saved }.ifEmpty { previous }
    }
    val fresh = !hasBackupHistory && installedAt != null && installedAt > 0 && installedAt == lastUpdatedAt
    return if (fresh) previous + LibraryBackupScope.LIBRARY else previous
}

/** Device-local backup schedule and retention settings. */
class BackupPolicyStore(context: Context) {

    private val storage = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val mutablePolicy = MutableStateFlow(load(context))
    val policy: StateFlow<LibraryBackupPolicy> = mutablePolicy.asStateFlow()

    private val mutableAutomaticError = MutableStateFlow(storage.getString(KEY_LAST_ERROR, null))
    /** Why the last automatic backup did not happen (iOS `lastAutomaticError`); gone after one that does. */
    val lastAutomaticError: StateFlow<String?> = mutableAutomaticError.asStateFlow()

    fun recordAutomaticFailure(message: String) {
        storage.edit { putString(KEY_LAST_ERROR, message) }
        mutableAutomaticError.value = message
    }

    fun update(transform: (LibraryBackupPolicy) -> LibraryBackupPolicy) {
        val updated = normalize(transform(mutablePolicy.value))
        storage.edit {
            putBoolean(KEY_ENABLED, updated.automaticEnabled)
            putInt(KEY_INTERVAL, updated.intervalDays)
            putInt(KEY_RETENTION, updated.retentionDays)
            putInt(KEY_COUNT, updated.maximumBackupCount)
            putLong(KEY_BYTES, updated.maximumTotalBytes)
            putStringSet(KEY_SCOPES, updated.automaticScopes.map { it.name }.toSet())
        }
        storage.edit {
            val lastRun = updated.lastAutomaticBackupAtEpochMillis
            if (lastRun != null) putLong(KEY_LAST_RUN, lastRun)
            else remove(KEY_LAST_RUN)
        }
        mutablePolicy.value = updated
    }

    /**
     * Adopts the regimen an imported archive carried.
     *
     * The archive's own creation time becomes the last automatic run so the
     * inherited schedule continues from where the previous installation left
     * off instead of firing the moment the restore finishes.
     */
    fun applyInherited(profile: LibraryBackupProfile, archiveCreatedAtEpochMillis: Long) {
        val inherited = profile.normalized().policy
        update {
            inherited.copy(
                lastAutomaticBackupAtEpochMillis = archiveCreatedAtEpochMillis
            )
        }
    }

    fun recordAutomaticRun(atEpochMillis: Long) {
        storage.edit {
            putLong(KEY_LAST_RUN, atEpochMillis)
            remove(KEY_LAST_ERROR)
        }
        mutableAutomaticError.value = null
        mutablePolicy.value = mutablePolicy.value.copy(
            lastAutomaticBackupAtEpochMillis = atEpochMillis
        )
    }

    /**
     * A stored value that is no longer offered — after an upgrade changes the
     * choices, say — would otherwise be impossible to change from the UI,
     * because no row would ever look selected.
     */
    private fun normalize(policy: LibraryBackupPolicy) = policy.copy(
        intervalDays = closest(policy.intervalDays, LibraryBackupPolicy.INTERVAL_CHOICES, 7),
        retentionDays = closest(policy.retentionDays, LibraryBackupPolicy.RETENTION_CHOICES, 30),
        maximumBackupCount = closest(policy.maximumBackupCount, LibraryBackupPolicy.COUNT_CHOICES, 5),
        maximumTotalBytes = closest(
            policy.maximumTotalBytes,
            LibraryBackupPolicy.SIZE_CHOICES,
            2L * 1024 * 1024 * 1024
        ),
        automaticScopes = policy.automaticScopes.ifEmpty {
            setOf(LibraryBackupScope.READING, LibraryBackupScope.LEARNING, LibraryBackupScope.SETTINGS)
        }
    )

    private fun <T : Comparable<T>> closest(value: T, choices: List<T>, fallback: T): T =
        if (value in choices) value else fallback

    private fun load(context: Context): LibraryBackupPolicy {
        val default = LibraryBackupPolicy()
        val saved = storage.getStringSet(KEY_SCOPES, null)
        val hasHistory = storage.all.isNotEmpty()
        @Suppress("DEPRECATION")
        val info = if (saved == null && !hasHistory) runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull() else null
        val scopes = initialBackupScopes(saved, hasHistory, info?.firstInstallTime, info?.lastUpdateTime)
        if (saved == null && LibraryBackupScope.LIBRARY in scopes) {
            // Preserve the new-install default on the next app update too.
            storage.edit { putStringSet(KEY_SCOPES, scopes.map { it.name }.toSet()) }
        }
        return normalize(
            LibraryBackupPolicy(
                automaticEnabled = storage.getBoolean(KEY_ENABLED, default.automaticEnabled),
                intervalDays = storage.getInt(KEY_INTERVAL, default.intervalDays),
                retentionDays = storage.getInt(KEY_RETENTION, default.retentionDays),
                maximumBackupCount = storage.getInt(KEY_COUNT, default.maximumBackupCount),
                maximumTotalBytes = storage.getLong(KEY_BYTES, default.maximumTotalBytes),
                automaticScopes = scopes,
                lastAutomaticBackupAtEpochMillis = storage
                    .getLong(KEY_LAST_RUN, 0L)
                    .takeIf { it > 0L }
            )
        )
    }

    private companion object {
        const val PREFERENCES = "jerreader_backup_policy"
        const val KEY_ENABLED = "automatic_enabled"
        const val KEY_INTERVAL = "interval_days"
        const val KEY_RETENTION = "retention_days"
        const val KEY_COUNT = "maximum_count"
        const val KEY_BYTES = "maximum_bytes"
        const val KEY_SCOPES = "automatic_scopes"
        const val KEY_LAST_RUN = "last_automatic_run"
        const val KEY_LAST_ERROR = "last_automatic_error"
    }
}
