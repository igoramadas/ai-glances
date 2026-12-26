package net.ramadas.aiglances.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import net.ramadas.aiglances.BuildConfig
import net.ramadas.aiglances.R

const val PRIVACY_POLICY_URL = "https://github.com/igoramadas/ai-glances/blob/master/PRIVACY.md"
const val SOURCE_CODE_URL = "https://github.com/igoramadas/ai-glances"

/** Unobtrusive links and version at the bottom of the settings list. */
@Composable
fun AboutFooter() {
    val context = LocalContext.current
    val privacyDesc = stringResource(R.string.privacy_policy_desc)
    val sourceDesc = stringResource(R.string.source_code_desc)
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { openLink(context, PRIVACY_POLICY_URL) },
                modifier = Modifier.semantics { contentDescription = privacyDesc },
            ) {
                Text(stringResource(R.string.privacy_policy))
            }
            Text(
                "·",
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = { openLink(context, SOURCE_CODE_URL) },
                modifier = Modifier.semantics { contentDescription = sourceDesc },
            ) {
                Text(stringResource(R.string.source_code))
            }
        }
        Text(
            stringResource(R.string.app_version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
