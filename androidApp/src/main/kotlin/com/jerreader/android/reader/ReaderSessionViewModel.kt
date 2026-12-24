package com.jerreader.android.reader

import android.annotation.SuppressLint
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.jerreader.shared.library.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The part of a reading session that is not tied to the Readium fragment.
 *
 * It lives through rotation and other configuration changes, so the reading
 * clock keeps running and an unsaved position is not lost while the Activity
 * is rebuilt. The navigator, selection and translation UI stay in
 * [ReaderActivity], since they belong to the views it recreates.
 */
@SuppressLint("LogNotTimber")
class ReaderSessionViewModel(
    repository: LibraryRepository,
    writeScope: CoroutineScope
) : ViewModel() {
    /** iOS `hasReportedPersistenceFailure`: set by a save that fails, cleared by the next one that lands. */
    internal val saveFailed = MutableStateFlow(false)

    internal val recorder = ReadingSessionRecorder(
        repository = repository,
        writeScope = writeScope,
        onPositionSaved = { saveFailed.value = false },
        onWriteFailure = { what, error ->
            Log.w(TAG, "Unable to save $what", error)
            // The reading time is not the place or the settings; iOS says nothing for it.
            if (what == ReadingSessionRecorder.PROGRESS_WRITE) saveFailed.value = true
        }
    )

    override fun onCleared() {
        // The Activity is finishing for good: hand over whatever is left.
        recorder.pause()
    }

    companion object {
        private const val TAG = "JerreaderReader"

        fun factory(
            repository: LibraryRepository,
            writeScope: CoroutineScope
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ReaderSessionViewModel(repository, writeScope) as T
        }
    }
}
