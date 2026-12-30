package app.zenten.vault.ui.onboarding.recovervaultkey

import app.zenten.vault.domain.VaultKeyRecoveryService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecoverVaultKeyViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private class Fixture {
        val recoveryService = mockk<VaultKeyRecoveryService> {
            coEvery { recover(any(), any()) } returns Result.success(Unit)
        }
        val viewModel = RecoverVaultKeyViewModel(recoveryService)
    }

    @Test
    fun a_passphrase_breaking_the_rules_is_rejected_before_any_source_is_queried() = runTest {
        val fixture = Fixture()

        fixture.viewModel.recover("correct horse battery staple")
        advanceUntilIdle()

        assertTrue(fixture.viewModel.passphraseRejected.value)
        assertFalse(fixture.viewModel.state.value.inProgress)
        assertFalse(fixture.viewModel.state.value.completed)
        coVerify(exactly = 0) { fixture.recoveryService.recover(any(), any()) }

        fixture.viewModel.clearPassphraseRejection()
        assertFalse(fixture.viewModel.passphraseRejected.value)
    }

    @Test
    fun a_passphrase_meeting_the_policy_proceeds_to_recovery() = runTest {
        val fixture = Fixture()
        // Recovery parses the 24 combination entries, so they have to hold numbers.
        fixture.viewModel.entries.indices.forEach { fixture.viewModel.updateEntry(it, "1") }

        fixture.viewModel.recover("valid passphrase 1!")
        advanceUntilIdle()

        assertFalse(fixture.viewModel.passphraseRejected.value)
        assertTrue(fixture.viewModel.state.value.completed)
        coVerify(exactly = 1) { fixture.recoveryService.recover(any(), "valid passphrase 1!") }
    }
}
