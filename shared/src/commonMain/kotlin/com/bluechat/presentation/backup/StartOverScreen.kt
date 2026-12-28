package com.bluechat.presentation.backup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bluechat.domain.identity.IdentityChange
import com.bluechat.domain.identity.IdentityReplaced
import com.bluechat.presentation.components.SectionHeader

/**
 * Shown instead of the whole app, both panes included, once the stored identity is no longer
 * the one this process is running on. It has no way back on purpose: see
 * [com.bluechat.domain.identity.RunningIdentity].
 */
@Composable
fun StartOverScreen(
    replaced: IdentityReplaced,
    /** False on iOS, where the person has to close and reopen the app themselves. */
    canRestart: Boolean,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Column(Modifier.widthIn(max = 600.dp)) {
            SectionHeader(
                when (replaced.change) {
                    IdentityChange.Imported -> "Imported"
                    IdentityChange.Removed -> "Removed"
                },
            )
            Text(
                replaced.notice,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Text(
                if (canRestart) {
                    "Bluechat has to start again to pick up the change. Until it does, it is " +
                        "disconnected and cannot be used."
                } else {
                    "Close Bluechat completely (swipe it away in the app switcher) and open it " +
                        "again. Until you do, it is disconnected and cannot be used."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
            if (canRestart) {
                Button(onClick = onRestart, modifier = Modifier.padding(16.dp)) { Text("Restart Bluechat") }
            }
        }
    }
}
