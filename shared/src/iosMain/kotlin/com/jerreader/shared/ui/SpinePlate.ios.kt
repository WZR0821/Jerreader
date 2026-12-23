package com.jerreader.shared.ui

import androidx.compose.runtime.Composable

// Jerreader on iOS uses the native SwiftUI shelf. The shared preview
// still supports the original vector binding.
@Composable
internal actual fun SpinePlate(slot: ShelfSlot, column: HomeColumnContent) = VectorSpine(slot, column)
