package net.ramadas.aiglances.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import java.text.NumberFormat
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.providers.ProviderInfo
import net.ramadas.aiglances.providers.Route

/** Sets up one provider, or explains why that isn't possible. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderSheet(app: App, info: ProviderInfo, account: Account?, record: UsageRecord?, onDismiss: () -> Unit) {
    var entersKey by remember { mutableStateOf(account == null || record?.error == UsageError.SIGN_IN) }
    ModalBottomSheet(
        onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // Keeps a key that is being typed out of screenshots and the recent apps list.
        properties = ModalBottomSheetProperties(
            securePolicy = if (entersKey && info.route != Route.NONE) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Monogram(info, enabled = info.route != Route.NONE)
                Column {
                    Text(
                        info.name,
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        stringResource(if (info.route == Route.NONE) R.string.section_unavailable else routeText(info.route)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            record?.error?.let { ErrorText(it) }
            record?.report?.meters?.forEach { MeterRow(it) }
            Text(stringResource(info.notes), style = MaterialTheme.typography.bodyMedium)
            if (info.route == Route.NONE) {
                FilledTonalButton({ openLink(app, info.link) }) { Text(stringResource(R.string.open_usage_page)) }
            } else {
                SetupForm(app, info, account, entersKey, onReplace = { entersKey = true }, onDismiss)
            }
        }
    }
}

@Composable
private fun ErrorText(error: UsageError) {
    Text(
        stringResource(errorText(error)),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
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
        KeyField(info, key, { key = it }, failure, ::submit)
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
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.disconnect_title, info.name)) },
            text = { Text(stringResource(R.string.disconnect_text, info.name)) },
            confirmButton = {
                TextButton({
                    app.scope.launch {
                        app.usage.disconnect(info.id)
                        app.accountsChanged()
                    }
                    onDismiss()
                }) { Text(stringResource(R.string.disconnect), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun KeyField(
    info: ProviderInfo,
    key: String,
    onChange: (String) -> Unit,
    failure: UsageError?,
    onSubmit: () -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        key,
        onChange,
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(if (info.id == ProviderId.COPILOT) R.string.github_token else R.string.api_key)) },
        trailingIcon = {
            if (key.isNotEmpty()) {
                TextButton({ visible = !visible }) {
                    Text(stringResource(if (visible) R.string.hide_key else R.string.show_key))
                }
            }
        },
        supportingText = failure?.let { { ErrorText(it) } },
        isError = failure != null,
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        // The password type keeps the key out of the keyboard's suggestions.
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
        ),
        keyboardActions = KeyboardActions(onGo = { onSubmit() }),
    )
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

private fun openLink(context: Context, url: String) = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, R.string.no_app, Toast.LENGTH_LONG).show()
}
