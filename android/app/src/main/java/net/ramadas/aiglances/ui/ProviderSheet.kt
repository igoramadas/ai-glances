package net.ramadas.aiglances.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.providers.ProviderInfo

/** Shows one provider and how it is read. Its key can be set up here, unless only the server can read it. */
@Composable
fun ProviderSheet(
    app: App,
    info: ProviderInfo,
    state: AppState,
    onOpenServer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val account = state.accounts[info.id]
    val record = state.usage[info.id]
    val fromServer = account?.fromServer == true
    val reason = state.server?.missing?.get(info.id)
    var entersKey by remember {
        mutableStateOf(info.adapter != null && !fromServer && (account == null || record?.error == UsageError.SIGN_IN))
    }
    SetupSheet(secure = entersKey, onDismiss) {
        SheetHeader(
            info.name,
            stringResource(if (state.isDemo(info.id)) R.string.demo_provider else if (fromServer) R.string.route_from_server else routeText(info.route)),
            icon = { Monogram(info, enabled = account != null || info.adapter != null) },
        )
        problem(record, fromServer)?.let { ErrorText(it) }
        record?.report?.meters?.forEach { MeterRow(it) }
        // The notes of a provider with an adapter are about using a key on this device.
        if (info.adapter == null || !fromServer || entersKey) {
            Text(stringResource(info.notes), style = MaterialTheme.typography.bodyMedium)
        }
        if (account == null && reason != null) {
            Text(
                if (state.server.isDemo) reason else stringResource(R.string.missing_on_server, reason),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        when {
            entersKey || (account != null && !fromServer) -> {
                if (state.server?.isDemo == false && entersKey) Text(stringResource(R.string.own_key_wins, info.name), style = MaterialTheme.typography.bodyMedium)
                SetupForm(app, info, account?.takeUnless { fromServer }, entersKey, onReplace = { entersKey = true }, onDismiss)
            }
            else -> Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (info.adapter == null) TextButton({ openLink(app, info.link) }) { Text(stringResource(R.string.open_usage_page)) }
                else TextButton({ entersKey = true }) { Text(stringResource(R.string.use_own_key)) }
                FilledTonalButton(onOpenServer) {
                    Text(stringResource(if (state.server == null) R.string.server_set_up else R.string.server_settings))
                }
            }
        }
    }
}

/** The key field when connecting or replacing a key, otherwise the actions for a connected provider. */
@Composable
private fun SetupForm(
    app: App,
    info: ProviderInfo,
    account: Account?,
    replacing: Boolean,
    onReplace: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    // Deliberately not saved with the instance state, which the system may write to disk.
    var key by remember { mutableStateOf("") }
    var allowance by remember { mutableStateOf(account?.monthlyAllowance?.toString().orEmpty()) }
    var checking by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<UsageError?>(null) }
    val newAllowance = allowance.toIntOrNull()?.takeIf { it > 0 }

    fun submit() {
        if (checking || key.isBlank()) return
        checking = true
        failure = null
        // The app's scope: leaving the sheet doesn't cut the connection halfway.
        app.scope.launch {
            val error = app.usage.connect(info.id, key.trim(), newAllowance)
            if (error == null) app.accountsChanged()
            scope.launch {
                checking = false
                failure = error
                if (error == null) onDismiss()
            }
        }
    }

    if (replacing) {
        Text(stringResource(info.steps!!), style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton({ openLink(app, info.link) }) { Text(stringResource(R.string.get_key)) }
        SecretField(
            stringResource(if (info.id == ProviderId.COPILOT || info.id == ProviderId.DEVIN) R.string.access_token else R.string.api_key),
            key, { key = it }, failure?.let { stringResource(errorText(it)) }, ::submit,
        )
    }
    if (info.asksAllowance) AllowanceField(allowance) { allowance = it }
    if (replacing) {
        Text(
            stringResource(R.string.key_privacy, info.host),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (account != null) {
            TextButton({ confirming = true }) {
                Text(stringResource(R.string.disconnect), color = MaterialTheme.colorScheme.error)
            }
            if (!replacing) TextButton(onReplace) { Text(stringResource(R.string.replace_key)) }
        }
        when {
            replacing -> Button(::submit, enabled = key.isNotBlank() && !checking) {
                if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.connect))
            }
            info.asksAllowance -> Button(
                {
                    app.scope.launch { app.setAllowance(info.id, newAllowance) }
                    onDismiss()
                },
                enabled = newAllowance != account?.monthlyAllowance,
            ) { Text(stringResource(R.string.save)) }
        }
    }

    if (confirming) {
        DisconnectDialog(
            stringResource(R.string.disconnect_title, info.name),
            stringResource(R.string.disconnect_text, info.name),
            onConfirm = {
                app.scope.launch {
                    app.usage.disconnect(info.id)
                    app.accountsChanged()
                }
                onDismiss()
            },
            onDismiss = { confirming = false },
        )
    }
}

/** GitHub's published AI credits per month, December 2026. Only a shortcut: the user can type any number. */
private val COPILOT_PLANS = listOf("Pro" to 1_500, "Pro+" to 7_000, "Max" to 20_000)

@Composable
private fun AllowanceField(value: String, onChange: (String) -> Unit) {
    Column {
        OutlinedTextField(
            value,
            { text -> onChange(text.filter(Char::isDigit).take(9)) },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.allowance)) },
            supportingText = { Text(stringResource(R.string.allowance_help)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            COPILOT_PLANS.forEach { (plan, credits) ->
                SuggestionChip(
                    { onChange(credits.toString()) },
                    { Text(stringResource(R.string.allowance_plan, plan, NumberFormat.getIntegerInstance().format(credits))) },
                )
            }
        }
    }
}
