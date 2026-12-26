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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.DEMO_ADDRESS
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.SetupLink
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.serverUrl
import net.ramadas.aiglances.providers.Relay

/** Opens [ServerSheet], filled in when it came from a QR code. */
class ServerSetup(val link: SetupLink? = null)

private const val GUIDE = "https://github.com/igoramadas/ai-glances/tree/master/companion#readme"

/** Connects the companion server, or shows the one that is connected. */
@Composable
fun ServerSheet(app: App, setup: ServerSetup, state: AppState, onDismiss: () -> Unit) {
    val server = state.server
    var editing by remember { mutableStateOf(server == null || setup.link != null || server.error == UsageError.SIGN_IN) }
    SetupSheet(secure = editing, onDismiss) {
        SheetHeader(
            stringResource(R.string.server),
            when {
                server == null -> stringResource(R.string.server_summary)
                server.isDemo -> stringResource(R.string.demo_summary)
                else -> server.url
            },
            icon = { ServerGlyph(connected = server != null) },
        )
        if (server?.isDemo == true) {
            Text(stringResource(R.string.demo_text), style = MaterialTheme.typography.bodyMedium)
            state.paused?.let { Text(stringResource(R.string.demo_keeps_server, it.server.url), style = MaterialTheme.typography.bodyMedium) }
        } else if (server != null) {
            val context = LocalContext.current
            if (server.error != null) ErrorText(stringResource(serverErrorText(server.error)))
            else Text(
                if (state.accounts.values.none { it.fromServer }) stringResource(R.string.server_empty) else Formats(context).updated(server.fetchedAt),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Text(stringResource(R.string.server_intro), style = MaterialTheme.typography.bodyMedium)
        }
        when {
            // The demo has no address or token to change, and the server from before it is the one a new address replaces.
            editing -> ServerForm(app, setup.link, state.paused?.server ?: server?.takeUnless { it.isDemo }, onDismiss)
            server?.isDemo == true -> LeaveDemo(app, onDismiss)
            else -> ServerActions(app, onChange = { editing = true }, onDismiss)
        }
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
    var codeFailed by remember { mutableStateOf(false) }
    var relay by remember { mutableStateOf(Relay.isCode(token) || address == Relay.URL) }
    val url = serverUrl(address)
    val isDemo = url == DEMO_ADDRESS
    val isComplete = address.isNotBlank() && (isDemo || token.isNotBlank())

    fun submit() {
        if (checking || !isComplete) return
        addressFailed = url == null
        failure = null
        // Before anything is sent: what was typed may be a code without its beginning.
        codeFailed = relay && !isDemo && !Relay.isValid(token.trim())
        if (url == null || codeFailed) return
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

    fun paste(link: SetupLink) {
        address = link.url
        token = link.token
        relay = Relay.isCode(link.token)
        codeFailed = false
    }

    if (link == null) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(false to R.string.server_direct, true to R.string.server_relay).forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = relay == value,
                    onClick = {
                        if (relay == value) return@SegmentedButton
                        relay = value
                        address = if (value) Relay.URL else ""
                        token = ""
                        addressFailed = false
                        failure = null
                        codeFailed = false
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                ) { Text(stringResource(label)) }
            }
        }
        Text(stringResource(if (relay) R.string.relay_steps else R.string.server_steps), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton({ openLink(app, GUIDE) }) { Text(stringResource(R.string.server_guide)) }
    }
    if (!relay || address != Relay.URL) OutlinedTextField(
        address,
        { text ->
            addressFailed = false
            // Some cameras only copy the text of the code.
            val pasted = SetupLink.parse(text)
            if (pasted != null) paste(pasted) else address = text
        },
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.server_address)) },
        placeholder = { Text(stringResource(R.string.server_address_hint)) },
        supportingText = when {
            addressFailed -> { { ErrorText(stringResource(R.string.server_address_error)) } }
            address.isBlank() -> { { Text(stringResource(R.string.server_demo_hint)) } }
            isDemo -> { { Text(stringResource(R.string.demo_starts)) } }
            // What was typed is completed, so say with what.
            url != null && url != address.trim() -> { { Text(stringResource(R.string.server_connects_to, url)) } }
            else -> null
        },
        isError = addressFailed,
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = if (isDemo) ImeAction.Go else ImeAction.Next),
        keyboardActions = KeyboardActions(onGo = { submit() }),
    )
    if (!isDemo) SecretField(
        stringResource(if (relay) R.string.relay_code else R.string.server_token), token,
        { text ->
            val pasted = SetupLink.parse(text)
            if (pasted != null) {
                paste(pasted)
            } else {
                token = text
                codeFailed = false
            }
        },
        if (codeFailed) stringResource(R.string.relay_code_error) else failure?.let { stringResource(serverErrorText(it)) }, ::submit,
    )
    val notes = if (isDemo) listOfNotNull(
        server?.let { stringResource(R.string.demo_keeps_server, it.url) }, stringResource(R.string.demo_named_server),
    ) else listOfNotNull(
        server?.url?.takeIf { url != null && it != url }?.let { stringResource(R.string.server_replaces, it) },
        stringResource(R.string.server_http_warning).takeIf { url?.startsWith("http:") == true },
        stringResource(if (relay) R.string.relay_privacy else R.string.server_privacy),
    )
    notes.forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
        Button(::submit, enabled = isComplete && !checking) {
            if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text(stringResource(if (isDemo) R.string.demo_start else R.string.connect))
        }
    }
}

@Composable
private fun LeaveDemo(app: App, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.End) {
        Button({
            app.scope.launch { app.leaveDemo() }
            onDismiss()
        }) { Text(stringResource(R.string.demo_leave)) }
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
                app.scope.launch { app.disconnectServer() }
                onDismiss()
            },
            onDismiss = { confirming = false },
        )
    }
}
