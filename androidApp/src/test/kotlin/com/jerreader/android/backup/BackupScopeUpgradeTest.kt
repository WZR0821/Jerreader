package com.jerreader.android.backup

import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupScope
import com.jerreader.shared.library.LibraryBackupScope.LEARNING
import com.jerreader.shared.library.LibraryBackupScope.LIBRARY
import com.jerreader.shared.library.LibraryBackupScope.READING
import com.jerreader.shared.library.LibraryBackupScope.SETTINGS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BackupScopeUpgradeTest {
    private val previous = setOf(READING, LEARNING, SETTINGS)

    @Test fun savedChoicesDoNotGrowOrShrinkOnUpgrade() {
        for (choice in listOf(setOf(LEARNING), previous, setOf(LIBRARY, SETTINGS), previous + LIBRARY)) {
            assertEquals(choice, initialBackupScopes(choice.map { it.name }.toSet(), true, 10, 20))
        }
    }

    @Test fun neverOpenedBackupOnAnOlderInstallationKeepsTheOldScope() {
        val scopes = initialBackupScopes(null, false, 10, 20)
        assertEquals(previous, scopes)
        assertFalse(LibraryBackupPolicy(automaticScopes = scopes).automaticEnabled)
    }

    @Test fun enabledLegacySettingsWithoutScopeOrUnknownScopeStayConservative() {
        assertEquals(previous, initialBackupScopes(null, true, 10, 10))
        assertEquals(previous, initialBackupScopes(emptySet(), true, 10, 20))
        assertEquals(previous, initialBackupScopes(setOf("UNKNOWN"), true, 10, 20))
        assertEquals(previous, LibraryBackupPolicy().automaticScopes)
    }

    @Test fun noPackageMetadataIsNotProofOfFreshInstall() {
        assertEquals(previous, initialBackupScopes(null, false, null, null))
        assertEquals(previous, initialBackupScopes(null, false, 0, 0))
    }

    @Test fun onlyFreshInstallIncludesFilesAndAutomaticBackupStaysOff() {
        val scopes = initialBackupScopes(null, false, 10, 10)
        assertEquals(LibraryBackupScope.entries.toSet(), scopes)
        assertFalse(LibraryBackupPolicy(automaticScopes = scopes).automaticEnabled)
        assertEquals(scopes, initialBackupScopes(scopes.map { it.name }.toSet(), true, 10, 20))
    }
}
