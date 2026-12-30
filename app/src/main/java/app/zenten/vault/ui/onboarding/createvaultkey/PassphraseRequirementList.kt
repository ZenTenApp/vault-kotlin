package app.zenten.vault.ui.onboarding.createvaultkey

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.zenten.vault.R
import app.zenten.vault.ui.theme.LocalExtendedColors

/**
 * One row per passphrase rule, each ticking off as soon as it is met.
 *
 * Shared by the create, import, and recovery steps so the rules read the same everywhere.
 */
@Composable
internal fun PassphraseRequirementList(
    requirements: VaultKeyPassphraseRequirements,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        PassphraseRequirement(
            label = stringResource(
                R.string.create_vault_key_passphrase_rule_min_length,
                VaultKeyPassphrasePolicy.MINIMUM_LENGTH,
            ),
            satisfied = requirements.hasMinimumLength,
        )
        PassphraseRequirement(
            label = stringResource(R.string.create_vault_key_passphrase_rule_number),
            satisfied = requirements.hasNumber,
        )
        PassphraseRequirement(
            label = stringResource(R.string.create_vault_key_passphrase_rule_special),
            satisfied = requirements.hasSpecialCharacter,
        )
    }
}

/** One requirement row: a filled state dot (or check) followed by its label. */
@Composable
private fun PassphraseRequirement(label: String, satisfied: Boolean, modifier: Modifier = Modifier) {
    val success = LocalExtendedColors.current.success
    val stateDescription = stringResource(
        if (satisfied) {
            R.string.create_vault_key_passphrase_rule_satisfied
        } else {
            R.string.create_vault_key_passphrase_rule_pending
        },
        label,
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = stateDescription }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .background(
                    color = if (satisfied) success.color else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (satisfied) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = success.onColor,
                    modifier = Modifier.size(13.dp),
                )
            } else {
                Box(
                    Modifier
                        .size(5.dp)
                        .background(MaterialTheme.colorScheme.background, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (satisfied) success.color else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alpha(if (satisfied) 0.78f else 1f),
        )
    }
}
