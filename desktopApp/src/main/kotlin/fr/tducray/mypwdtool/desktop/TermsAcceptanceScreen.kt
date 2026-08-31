package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shown once, before the lock/unlock screen, until the user accepts the Terms and Conditions.
 * Placeholder body text — final legal text lives at the linked website URL and will replace
 * this once available; the acceptance flag/gate itself doesn't change when that happens.
 * Mirrors the Swift app's TermsAcceptanceView.
 */
@Composable
fun TermsAcceptanceScreen(onAccept: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier)
            Text("Terms and Conditions", fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(
                "Before using MyPwdTool, please review and accept our Terms and Conditions. " +
                    "MyPwdTool encrypts your data on your device, but no security system is " +
                    "infallible — the Terms explain what MyPwdTool does and does not guarantee.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                runCatching {
                    java.awt.Desktop.getDesktop().browse(java.net.URI("https://tducray.fr/mypwdtool/terms-and-conditions/"))
                }
            }) {
                Text("Read the Terms and Conditions")
            }
            Button(onClick = onAccept) {
                Text("I Accept")
            }
        }
    }
}
