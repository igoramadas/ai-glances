package net.ramadas.aiglances.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.SetupLink
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.serverUrl

/** Opens [ServerSheet], filled in when it came from a QR code. */
class ServerSetup(val link: SetupLink? = null)

private const val GUIDE = "https://github.com/igoramadas/ai-glances/tree/master/companion#readme"

/** Connects the companion server, or shows the one that is connected. */
@Composable
fun ServerSheet(app: App, setup: ServerSetup, server: Server?, providerCount: Int, onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf(server == null || setup.link != null || server.error == UsageError.SIGN_IN) }
    SetupSheet(secure = editing, onDismiss) {
        SheetHeader(
            stringResource(R.string.server),
            server?.url ?: stringResource(R.string.server_summary),
            icon = { ServerGlyph(connected = server != null) },
        )
        if (server != null) {
            val context = LocalContext.current
            if (server.error != null) ErrorText(stringResource(serverErrorText(server.error)))
            else Text(
                if (providerCount == 0) stringResource(R.string.server_empty) else Formats(context).updated(server.fetchedAt),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Text(stringResource(R.string.server_intro), style = MaterialTheme.typography.bodyMedium)
        }
        if (editing) ServerForm(app, setup.link, server, onDismiss) else ServerActions(app, onChange = { editing = true }, onDismiss)
    }
}

@Composable
private fun ServerForm(app: App, link: SetupLink?, server: Server?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(link?.url ?: server?.url.orEmpty()) }
    // Deliberately not saved with the instance state, which the system may write to disk.
    var token by remember { mutableStateOf(link?.token.orEmpty()) }
    var checking by remember { mutableStateOf(false) }
    var addressFailed by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<UsageError?>(null) }
    val url = serverUrl(address)

    fun submit() {
        if (checking || address.isBlank() || token.isBlank()) return
        addressFailed = url == null
        failure = null
        if (url == null) return
        checking = true
        // The app's scope: leaving the sheet doesn't cut the connection halfway.
        app.scope.launch {
            val error = app.usage.connectServer(url, token.trim())
            if (error == null) app.accountsChanged()
            scope.launch {
                checking = false
                failure = error
                if (error == null) onDismiss()
            }
        }
    }

    if (link == null) {
        Text(stringResource(R.string.server_steps), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton({ openLink(app, GUIDE) }) { Text(stringResource(R.string.server_guide)) }
    }
    OutlinedTextField(
        address,
        { text ->
            addressFailed = false
            // Some cameras only copy the text of the code.
            val pasted = SetupLink.parse(text)
            address = pasted?.url ?: text
            if (pasted != null) token = pasted.token
        },
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.server_address)) },
        placeholder = { Text(stringResource(R.string.server_address_hint)) },
        supportingText = when {
            addressFailed -> { { ErrorText(stringResource(R.string.server_address_error)) } }
            // What was typed is completed, so say with what.
            url != null && url != address.trim() -> { { Text(stringResource(R.string.server_connects_to, url)) } }
            else -> null
        },
        isError = addressFailed,
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
    )
    SecretField(
        stringResource(R.string.server_token), token, { token = it },
        failure?.let { stringResource(serverErrorText(it)) }, ::submit,
    )
    val notes = listOfNotNull(
        server?.url?.takeIf { url != null && it != url }?.let { stringResource(R.string.server_replaces, it) },
        stringResource(R.string.server_http_warning).takeIf { url?.startsWith("http:") == true },
        stringResource(R.string.server_privacy),
    )
    notes.forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
        Button(::submit, enabled = address.isNotBlank() && token.isNotBlank() && !checking) {
            if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.connect))
        }
    }
}

@Composable
private fun ServerActions(app: App, onChange: () -> Unit, onDismiss: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton({ confirming = true }) {
            Text(stringResource(R.string.disconnect), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onChange) { Text(stringResource(R.string.server_change)) }
    }
    if (confirming) {
        DisconnectDialog(
            stringResource(R.string.server_disconnect_title),
            stringResource(R.string.server_disconnect_text),
            onConfirm = {
                app.scope.launch {
                    app.usage.disconnectServer()
                    app.accountsChanged()
                }
                onDismiss()
            },
            onDismiss = { confirming = false },
        )
    }
}
