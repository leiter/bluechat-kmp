package com.bluechat.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bluechat.domain.repository.ThemePreference
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.Fingerprint
import com.bluechat.presentation.components.SectionHeader

/**
 * Profile (the name others see), appearance, and in debug builds the developer section.
 *
 * Each choice is one row that is the touch target and the accessible element at once: the
 * radio buttons and the switch only draw the state, so a screen reader reads "Dark, radio
 * button, selected, 3 of 3" instead of a label and an unlabelled control.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onDisplayNameChanged: (String) -> Unit,
    onThemeChanged: (ThemePreference) -> Unit,
    onDemoModeChanged: (Boolean) -> Unit,
    onMoveToNewPhone: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // A form does not need the width of an iPad in landscape.
            Column(Modifier.widthIn(max = 600.dp)) {
                SectionHeader("Profile")
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = onDisplayNameChanged,
                    label = { Text("Display name") },
                    supportingText = { Text("Shown to the people you chat with.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )

                SectionHeader("Your key")
                Fingerprint(
                    label = "Fingerprint",
                    fingerprint = state.ownFingerprint,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Text(
                    "Others see this under Contacts → Compare keys. If it matches what their " +
                        "phone shows for you, they are talking to this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )

                SectionHeader("This phone")
                ListItem(
                    headlineContent = { Text("Move to a new phone") },
                    supportingContent = {
                        Text("Export your identity, and your history if you want it, to an encrypted file.")
                    },
                    modifier = Modifier.clickable(onClick = onMoveToNewPhone),
                )

                SectionHeader("Appearance")
                ThemeSelector(selected = state.themePreference, onSelected = onThemeChanged)

                if (state.demoModeAvailable) {
                    SectionHeader("Developer")
                    DemoModeSetting(state, onDemoModeChanged)
                }
            }
        }
    }
}

private fun ThemePreference.label(): String = when (this) {
    ThemePreference.System -> "System default"
    ThemePreference.Light -> "Light"
    ThemePreference.Dark -> "Dark"
}

/** Three radio rows in one group: announced as a set, one of them selected. */
@Composable
private fun ThemeSelector(selected: ThemePreference, onSelected: (ThemePreference) -> Unit) {
    Column(Modifier.selectableGroup()) {
        ThemePreference.entries.forEach { theme ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = selected == theme,
                        onClick = { onSelected(theme) },
                        role = Role.RadioButton,
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == theme, onClick = null)
                Spacer(Modifier.width(16.dp))
                Text(theme.label(), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Debug builds only. */
@Composable
private fun DemoModeSetting(state: SettingsUiState, onDemoModeChanged: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = state.demoModeEnabled,
                onValueChange = onDemoModeChanged,
                role = Role.Switch,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Demo mode", style = MaterialTheme.typography.bodyLarge)
            Text(
                text = "Simulated Bluetooth with a scripted \"Demo Contact\", for simulators and " +
                    "emulators. Send it \"long\" or \"later\" to test long messages and notifications.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = state.demoModeEnabled, onCheckedChange = null)
    }
    val status = when {
        state.demoModeEnabled != state.demoModeActive -> "Restart the app to apply."
        state.demoModeActive -> "Demo mode is on: no real Bluetooth is used."
        else -> null
    }
    if (status != null) {
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}
