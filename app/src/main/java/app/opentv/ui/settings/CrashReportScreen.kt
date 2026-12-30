/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ProjectInfo
import app.opentv.core.ServiceLocator
import app.opentv.diagnostics.CrashNotes
import app.opentv.diagnostics.CrashReport
import app.opentv.diagnostics.CrashWords
import app.opentv.diagnostics.ownSecrets
import app.opentv.pairing.QrCodes
import app.opentv.ui.ScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The last note that [CrashNotes] has made, for the viewer to read, and to pass on or delete. */
@Composable
fun CrashReportScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val appMode by graph.settings.appMode.collectAsState()
    // Null until it has been read, and empty if there is none.
    val note by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) {
            CrashNotes.of(context).latest()?.let { CrashWords.withoutSecrets(it, graph.ownSecrets()) }.orEmpty()
        }
    }
    val delete: () -> Unit = {
        CrashNotes.of(context).clear()
        onBack()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        ScreenHeader(stringResource(R.string.crash_report_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(20.dp))
        note?.let { text ->
            Column(
                Modifier.verticalScroll(rememberScrollState()).widthIn(max = 860.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    text.isEmpty() -> Text(stringResource(R.string.crash_about_none), style = MaterialTheme.typography.bodyLarge)
                    // It has no browser, and nothing to type with.
                    appMode == AppSettings.AppMode.TV -> ByPhone(text, delete)
                    else -> FromHere(text, delete)
                }
                // In pieces, as a remote can only scroll from one thing to the next.
                text.trimEnd().lines().chunked(LINES_TOGETHER).filter { it.any(String::isNotBlank) }.forEach { lines ->
                    FocusCard {
                        Text(
                            lines.joinToString("\n").trim('\n'),
                            // It is English and code, also where people write from right to left.
                            style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** On a television: a code that opens the report on the viewer's phone. */
@Composable
private fun ByPhone(note: String, onDelete: () -> Unit) {
    // As large as it is shown, so that every dot of it is sharp.
    val side = with(LocalDensity.current) { QR_SIZE.roundToPx() }
    val code by produceState<Bitmap?>(null, note) {
        value = withContext(Dispatchers.Default) { QrCodes.render(CrashReport.shortLink(note), side) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        val shape = RoundedCornerShape(16.dp)
        code?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = stringResource(R.string.crash_report_github),
                filterQuality = FilterQuality.None,
                modifier = Modifier.size(QR_SIZE).clip(shape),
            )
        } ?: Spacer(Modifier.size(QR_SIZE).clip(shape).background(Color.White))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.crash_report_scan), style = MaterialTheme.typography.bodyLarge)
            Hint()
            OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FromHere(note: String, onDelete: () -> Unit) {
    val context = LocalContext.current
    Hint()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { context.report(note) }) { Text(stringResource(R.string.crash_report_github)) }
        OutlinedButton(onClick = { context.share(note) }) { Text(stringResource(R.string.backup_share)) }
        OutlinedButton(onClick = { context.copy(note) }) { Text(stringResource(R.string.copy_confirm_button)) }
        OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
    }
}

@Composable
private fun Hint() = Text(
    stringResource(R.string.crash_report_hint),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun Context.report(note: String) {
    val page = Intent(Intent.ACTION_VIEW, Uri.parse(CrashReport.link(note))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(page) }.onFailure { Toast.makeText(this, ProjectInfo.ISSUES_URL, Toast.LENGTH_LONG).show() }
}

private fun Context.share(note: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, note.lineSequence().first())
        .putExtra(Intent.EXTRA_TEXT, note)
    runCatching { startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun Context.copy(note: String) {
    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val copied = runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("OpenTV", note)) }.isSuccess
    // Later versions of Android say so themselves.
    if (copied && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(this, R.string.copy_done_title, Toast.LENGTH_SHORT).show()
    }
}

/** On a television, three for every dot of the largest code there can be. */
private val QR_SIZE = 320.dp

/** Few enough that a phone has them on its screen at once, however often they wrap. */
private const val LINES_TOGETHER = 8
