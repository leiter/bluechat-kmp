package com.bluechat.presentation.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bluechat.domain.repository.ThemePreference

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onDisplayNameChanged: (String) -> Unit,
    onThemeChanged: (ThemePreference) -> Unit,
    onDemoModeChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
        ) {
            Text(
                text = "Display Name",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.displayName,
                onValueChange = onDisplayNameChanged,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Name shown to other devices") },
            )

            Spacer(Modifier.height(24.dp))

            Text(
                text = "Theme",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))

            ThemePreference.entries.forEach { theme ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onThemeChanged(theme) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = state.themePreference == theme,
                        onClick = { onThemeChanged(theme) },
                    )
                    Text(
                        text = theme.name,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }

            if (state.demoModeAvailable) {
                Spacer(Modifier.height(24.dp))
                DemoModeSection(state, onDemoModeChanged)
            }
        }
    }
}

/** Debug builds only. */
@Composable
private fun DemoModeSection(state: SettingsUiState, onDemoModeChanged: (Boolean) -> Unit) {
    Text(
        text = "Developer",
        style = MaterialTheme.typography.titleMedium,
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onDemoModeChanged(!state.demoModeEnabled) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Demo mode")
            Text(
                text = "Simulated Bluetooth with a scripted \"Demo Contact\", for simulators and " +
                    "emulators. Send it \"long\" or \"later\" to test long messages and notifications.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = state.demoModeEnabled,
            onCheckedChange = onDemoModeChanged,
            modifier = Modifier.padding(start = 8.dp),
        )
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
        )
    }
}
