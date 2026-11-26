package com.subhashh.lumen.ui.settings

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.ModelDownloadSettings
import com.subhashh.lumen.ai.ModelDownloads
import com.subhashh.lumen.ai.ModelImportProblem
import com.subhashh.lumen.ai.ModelImportResult
import com.subhashh.lumen.ui.icons.LumenIcons
import kotlinx.coroutines.launch

@Composable
internal fun ModelTransferOptions(wifiOnly: Boolean) {
    val context = LocalContext.current
    val settings = remember(context) { ModelDownloadSettings(context) }
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(settings.source) }
    var direct by remember { mutableStateOf(settings.direct) }
    var editBase by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ModelImportResult?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !importing) {
            importing = true
            scope.launch {
                try {
                    report = ModelDownloads.importDocuments(context, uris, wifiOnly)
                } finally {
                    importing = false
                }
            }
        }
    }

    PickerRow(
        title = stringResource(R.string.smart_model_source),
        options = listOf(
            stringResource(R.string.smart_model_source_official),
            stringResource(R.string.smart_model_source_mirror),
            stringResource(R.string.smart_model_source_custom),
        ),
        selected = source.ordinal,
        icon = LumenIcons.Settings,
        iconColor = Blue,
        onSelect = { index ->
            val next = ModelDownloadSettings.Source.entries[index]
            if (next == ModelDownloadSettings.Source.Custom) {
                editBase = true
            } else if (next != source) {
                settings.source = next
                source = next
                ModelDownloads.reconfigure(context, wifiOnly)
            }
        },
    )
    if (source == ModelDownloadSettings.Source.Custom) {
        SettingsRow(
            title = stringResource(R.string.smart_model_custom_base),
            value = settings.customBase,
            onClick = { editBase = true },
        )
    }
    Divider()
    ToggleRow(
        title = stringResource(R.string.smart_model_direct),
        subtitle = stringResource(R.string.smart_model_direct_help),
        checked = direct,
        onCheckedChange = {
            settings.direct = it
            direct = it
            ModelDownloads.reconfigure(context, wifiOnly)
        },
        icon = LumenIcons.Settings,
        iconColor = Blue,
    )
    Divider()
    ActionRow(
        title = stringResource(R.string.smart_model_import),
        subtitle = stringResource(if (importing) R.string.smart_model_import_working else R.string.smart_model_import_help),
        icon = LumenIcons.Import,
        iconColor = Blue,
        action = LumenIcons.Import,
        actionLabel = stringResource(R.string.smart_model_import),
        onAction = { if (!importing) picker.launch(arrayOf("*/*")) },
    )
    Divider()

    if (editBase) {
        var input by remember { mutableStateOf(settings.customBase) }
        val base = ModelDownloadSettings.normalizeBase(input)
        AlertDialog(
            onDismissRequest = { editBase = false },
            title = { Text(stringResource(R.string.smart_model_custom_base)) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.smart_model_base_hint)) },
                    supportingText = { Text(stringResource(R.string.smart_model_base_help)) },
                    isError = input.isNotBlank() && base == null,
                )
            },
            confirmButton = {
                TextButton(enabled = base != null, onClick = {
                    if (base == null) return@TextButton
                    settings.customBase = base
                    settings.source = ModelDownloadSettings.Source.Custom
                    source = settings.source
                    editBase = false
                    ModelDownloads.reconfigure(context, wifiOnly)
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { editBase = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    report?.let { result ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text(stringResource(R.string.smart_model_import_result)) },
            text = { Text(importSummary(context, result)) },
            confirmButton = { TextButton(onClick = { report = null }) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

private fun importSummary(context: Context, result: ModelImportResult): String = buildString {
    append(context.getString(R.string.smart_model_import_counts, result.accepted, result.rejected.size))
    appendLine()
    append(context.getString(
        R.string.smart_model_import_ready,
        result.ready.sortedBy { it.ordinal }.joinToString { context.getString(packLabel(it)) }
            .ifEmpty { context.getString(R.string.smart_model_import_none) },
    ))
    for ((name, problem) in result.rejected.take(5)) {
        val reason = when (problem) {
            ModelImportProblem.UnknownFile -> R.string.smart_model_invalid_name
            ModelImportProblem.Size -> R.string.smart_model_invalid_size
            ModelImportProblem.Checksum -> R.string.smart_model_invalid_hash
            ModelImportProblem.Archive -> R.string.smart_model_invalid_archive
            ModelImportProblem.ReadOrWrite -> R.string.smart_model_invalid_io
        }
        appendLine()
        append(context.getString(R.string.smart_model_import_rejection, name, context.getString(reason)))
    }
}
