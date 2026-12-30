package app.zenten.vault.ui.onboarding

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.zenten.vault.R
import app.zenten.vault.ui.onboarding.createvaultkey.PassphraseRequirementList
import app.zenten.vault.ui.onboarding.createvaultkey.VaultKeyPassphrasePolicy

/**
 * Passphrase input for the import and recovery steps, with the VaultKey passphrase rules below it.
 *
 * The rules are the ones the **Create VaultKey** wizard enforces. Here the passphrase already
 * exists and cannot be changed in Vault, so breaking a rule refuses the VaultKey on submit
 * instead of asking for a better passphrase.
 *
 * @param rejected shows the fixed refusal message. The caller clears it when the field is edited.
 */
@Composable
internal fun OnboardingPassphraseField(
    value: String,
    onValueChange: (String) -> Unit,
    rejected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    // Resolved here because the default parameter cannot call a composable function.
    val fieldLabel = label ?: stringResource(R.string.ssh_setup_passphrase_placeholder)

    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(fieldLabel) },
            visualTransformation = PasswordVisualTransformation(),
            // Password input semantics stop IMEs from autocorrecting punctuation in the secret.
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            enabled = enabled,
            singleLine = true,
        )

        // Hidden while empty so the step does not open with a list of unmet rules.
        if (value.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            PassphraseRequirementList(VaultKeyPassphrasePolicy.evaluate(value))
        }

        if (rejected) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.onboarding_passphrase_rejected),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
