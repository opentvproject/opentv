/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.onboarding

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.opentv.R
import app.opentv.ui.settings.BackupChooserDialogs
import app.opentv.ui.settings.rememberBackupChooser

/**
 * On the first pages: whoever has a backup needn't add a provider by hand. What was chosen is asked about,
 * and put back, over the page (see [app.opentv.backup.Restores]). If it is no good, that is said here.
 */
@Composable
internal fun RestoreBackupButton() {
    val chooser = rememberBackupChooser()
    // It isn't switched off while it reads, because a remote's highlight would be gone afterwards.
    OutlinedButton(onClick = { if (!chooser.busy) chooser.choose() }) {
        Text(stringResource(if (chooser.busy) R.string.backup_working else R.string.restore_backup))
    }
    BackupChooserDialogs(chooser)
    chooser.message?.let { message ->
        AlertDialog(
            onDismissRequest = { chooser.message = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { chooser.message = null }) { Text(stringResource(R.string.common_done)) } },
        )
    }
}
