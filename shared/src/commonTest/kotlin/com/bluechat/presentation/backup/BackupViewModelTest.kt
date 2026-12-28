package com.bluechat.presentation.backup

import app.cash.turbine.test
import com.bluechat.data.backup.BackupFailure
import com.bluechat.data.backup.BackupFile
import com.bluechat.domain.backup.BackupBody
import com.bluechat.domain.backup.BackupIdentity
import com.bluechat.domain.backup.BackupService
import com.bluechat.domain.backup.BundleKind
import com.bluechat.domain.backup.ImportRefusal
import com.bluechat.domain.backup.ImportResult
import com.bluechat.domain.identity.IdentityChange
import com.bluechat.domain.identity.RunningIdentity
import com.bluechat.presentation.conversations.FakePeripheralServer
import com.bluechat.presentation.device.FakeBleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val backups = FakeBackupService()
    private val server = FakePeripheralServer()
    private val controller = FakeBleController()
    private val running = RunningIdentity(server, controller)

    @BeforeTest
    fun setup() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = BackupViewModel(backups, running, worker = dispatcher)

    @Test
    fun `a passphrase shorter than the minimum cannot export`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.setPassphrase("short")
        vm.setConfirmation("short")

        assertTrue(vm.state.value.passphraseTooShort)
        assertFalse(vm.state.value.canExport)
    }

    @Test
    fun `a mismatched confirmation cannot export - a typo here cannot be undone`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.setPassphrase("a-long-enough-passphrase")
        vm.setConfirmation("a-long-enough-passphrasf")

        assertTrue(vm.state.value.confirmationMismatch)
        assertFalse(vm.state.value.canExport)
    }

    @Test
    fun `exporting hands the file to the platform and does not keep the passphrase`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setPassphrase(PASSPHRASE)
        vm.setConfirmation(PASSPHRASE)
        vm.setKind(BundleKind.Identity)
        var handed: Pair<String, ByteArray>? = null

        vm.export { name, bytes -> handed = name to bytes }
        dispatcher.scheduler.advanceUntilIdle()
        vm.exportFinished(saved = true)

        assertEquals(BundleKind.Identity, backups.exportedKind)
        assertEquals("bluechat-export-2026-12-27.bluechat", handed?.first)
        assertEquals("", vm.state.value.passphrase, "the passphrase is not left in the state")
        assertEquals("", vm.state.value.confirmation)
        assertNotNull(vm.state.value.notice)
    }

    @Test
    fun `backing out of saving leaves the form as it was`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setPassphrase(PASSPHRASE)
        vm.setConfirmation(PASSPHRASE)

        vm.export { _, _ -> }
        dispatcher.scheduler.advanceUntilIdle()
        vm.exportFinished(saved = false)

        // Retyping a 12-character passphrase because the file chooser was dismissed is a
        // pointless punishment.
        assertEquals(PASSPHRASE, vm.state.value.passphrase)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `a chosen file is described from its header before a passphrase is asked for`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.fileChosen(someExport(BundleKind.Full))

        val chosen = assertNotNull(vm.state.value.chosen)
        assertEquals(BundleKind.Full, chosen.kind)
        assertEquals(CREATED_AT, chosen.createdAt)
        assertNull(backups.importedWith, "nothing was imported merely by choosing the file")
    }

    @Test
    fun `choosing something that is not a backup says so`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.fileChosen("a holiday photo".encodeToByteArray())

        assertNull(vm.state.value.chosen)
        assertNotNull(vm.state.value.error)
    }

    @Test
    fun `a successful import reports what came across and closes the door behind it`() = runTest(dispatcher) {
        backups.importResult = ImportResult.Restored(BundleKind.Full, contacts = 3, messages = 7)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.fileChosen(someExport(BundleKind.Full))
        vm.setImportPassphrase(PASSPHRASE)

        vm.import()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("Imported: 3 contacts and 7 messages.", running.replaced.value?.notice)
        assertFalse(vm.state.value.canImport, "the phone is no longer empty")
        assertNull(vm.state.value.chosen)
        assertEquals("", vm.state.value.importPassphrase, "the passphrase is not left in the state")
    }

    @Test
    fun `a wrong passphrase is reported without blaming the file`() = runTest(dispatcher) {
        backups.importResult = ImportResult.Unreadable(BackupFailure.CannotOpen)
        val vm = viewModel()
        vm.fileChosen(someExport(BundleKind.Identity))
        vm.setImportPassphrase("wrong-passphrase")

        vm.import()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Wrong passphrase, or the file has been altered since it was written.",
            vm.state.value.error,
        )
        // Still chosen, so the person can simply try again without finding the file afresh.
        assertNotNull(vm.state.value.chosen)
        assertNull(running.replaced.value, "nothing was replaced, so the app goes on")
    }

    @Test
    fun `a phone that already has a history says why it will not import`() = runTest(dispatcher) {
        backups.canImport = false
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.state.value.canImport)
    }

    @Test
    fun `an import is refused rather than merged`() = runTest(dispatcher) {
        backups.importResult = ImportResult.Refused(ImportRefusal.NotEmpty)
        val vm = viewModel()
        vm.fileChosen(someExport(BundleKind.Full))
        vm.setImportPassphrase(PASSPHRASE)

        vm.import()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.value.error.orEmpty().contains("merge"))
    }

    @Test
    fun `an export that fails is reported rather than silently doing nothing`() = runTest(dispatcher) {
        backups.failExport = IllegalStateException("There is no identity on this phone to export.")
        val vm = viewModel()
        vm.setPassphrase(PASSPHRASE)
        vm.setConfirmation(PASSPHRASE)
        var handed = false

        vm.export { _, _ -> handed = true }
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(handed, "nothing was handed to the platform")
        assertEquals("There is no identity on this phone to export.", vm.state.value.error)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `removing the identity is not offered until an export has been written`() = runTest(dispatcher) {
        val vm = viewModel()

        // Offering it sooner is a way to destroy a key of which no copy exists.
        assertFalse(vm.state.value.exported)
        vm.removeIdentity()
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(backups.removed, "nothing was removed")
    }

    @Test
    fun `removing the identity wipes it and asks the app to start over`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setPassphrase(PASSPHRASE)
        vm.setConfirmation(PASSPHRASE)
        vm.export { _, _ -> }
        dispatcher.scheduler.advanceUntilIdle()
        vm.exportFinished(saved = true)

        vm.askToRemoveIdentity()
        assertTrue(vm.state.value.confirmingRemoval, "the person is asked first")
        vm.removeIdentity()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(backups.removed)
        assertFalse(vm.state.value.confirmingRemoval)
        // The running process still signs with the key it started with, so the screen must
        // not let anything else happen.
        assertEquals(IdentityChange.Removed, running.replaced.value?.change)
        assertTrue(server.stopCount > 0, "the server no longer answers as the old identity")
        assertTrue(controller.disconnectCalled, "and neither does the client")
    }

    @Test
    fun `backing out of the confirmation removes nothing`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setPassphrase(PASSPHRASE)
        vm.setConfirmation(PASSPHRASE)
        vm.export { _, _ -> }
        dispatcher.scheduler.advanceUntilIdle()
        vm.exportFinished(saved = true)

        vm.askToRemoveIdentity()
        vm.cancelRemoval()
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(backups.removed)
        assertFalse(vm.state.value.confirmingRemoval)
        assertNull(running.replaced.value)
    }

    @Test
    fun `an import also demands a restart - the loaded key is still the old one`() = runTest(dispatcher) {
        backups.importResult = ImportResult.Restored(BundleKind.Full, contacts = 1, messages = 2)
        val vm = viewModel()
        vm.fileChosen(someExport(BundleKind.Full))
        vm.setImportPassphrase(PASSPHRASE)

        vm.import()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(IdentityChange.Imported, running.replaced.value?.change)
        assertTrue(server.stopCount > 0, "the server no longer answers as the old identity")
        assertTrue(controller.disconnectCalled, "and neither does the client")
    }

    @Test
    fun `an import that throws is reported and leaves the running identity alone`() = runTest(dispatcher) {
        backups.failImport = IllegalStateException("Algorithm not found")
        val vm = viewModel()
        vm.fileChosen(someExport(BundleKind.Full))
        vm.setImportPassphrase(PASSPHRASE)

        vm.import()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("Algorithm not found", vm.state.value.error)
        assertFalse(vm.state.value.busy)
        assertNull(running.replaced.value)
    }

    private fun someExport(kind: BundleKind): ByteArray = BackupFile.write(
        BackupBody(identity = BackupIdentity(privateKey = "a2V5")),
        kind,
        PASSPHRASE,
        createdAt = CREATED_AT,
        iterations = 1_000,
    )

    private class FakeBackupService : BackupService {
        var canImport = true
        var exportedKind: BundleKind? = null
        var importedWith: String? = null
        var importResult: ImportResult = ImportResult.Restored(BundleKind.Full, 0, 0)
        var failExport: Exception? = null
        var failImport: Exception? = null

        override suspend fun export(kind: BundleKind, passphrase: String): ByteArray {
            failExport?.let { throw it }
            exportedKind = kind
            return BackupFile.write(
                BackupBody(identity = BackupIdentity(privateKey = "a2V5")),
                kind,
                passphrase,
                createdAt = CREATED_AT,
                iterations = 1_000,
            )
        }

        override fun suggestedFileName(): String = "bluechat-export-2026-12-27.bluechat"
        override suspend fun canImport(): Boolean = canImport
        override suspend fun import(bytes: ByteArray, passphrase: String): ImportResult {
            failImport?.let { throw it }
            importedWith = passphrase
            return importResult
        }

        override suspend fun removeIdentity() {
            removed = true
        }

        var removed = false
    }

    private companion object {
        const val PASSPHRASE = "a-long-enough-passphrase"
        const val CREATED_AT = 1_798_329_600_000L
    }
}
