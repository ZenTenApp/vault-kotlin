package app.zenten.vault.ui.onboarding.createvaultkey

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.zenten.vault.R
import app.zenten.vault.ui.VaultDestinations
import app.zenten.vault.ui.components.VaultPillButton

/**
 * Step 2 of the in-app **Create VaultKey** flow: choose the passphrase that
 * will protect the generated VaultKey.
 *
 * Every rule stays listed under the input and ticks off as it is met. **Confirm**
 * stays hidden until all of them are.
 */
@Composable
fun CreateVaultKeyPassphraseScreen(navController: NavHostController) {
    var passphrase by remember { mutableStateOf("") }
    val viewModel = rememberCreateVaultKeyViewModel(navController)
    val requirements = VaultKeyPassphrasePolicy.evaluate(passphrase)

    CreateVaultKeyScaffold(
        title = stringResource(R.string.create_vault_key_passphrase_title),
        heroIcon = R.drawable.hero_icon_passphrase,
        heroIconDescription = stringResource(R.string.create_vault_key_passphrase_icon_description),
        onBack = navController::popBackStack,
        content = {
            Spacer(Modifier.height(28.dp))

            PassphraseField(
                label = null,
                value = passphrase,
                onValueChange = { passphrase = it },
            )

            PassphraseRequirementList(
                requirements = requirements,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
            )
        },
        actions = {
            AnimatedVisibility(
                visible = requirements.allSatisfied,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                VaultPillButton(
                    label = stringResource(R.string.create_vault_key_passphrase_confirm),
                    onClick = {
                        // The ViewModel rechecks the rules, so enforcement does not depend on
                        // UI state: this button is still tappable while it animates away.
                        if (viewModel.choosePassphrase(passphrase)) {
                            navController.navigate(VaultDestinations.CREATE_VAULT_KEY_CONFIRM_PASSPHRASE)
                        }
                    },
                )
            }
        },
    )
}
