package fr.tducray.mypwdtool.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Shown once, before the lock/unlock screen, until the user accepts the Terms and Conditions.
 * Mirrors desktopApp's TermsAcceptanceScreen.kt, plus a Decline path (confirmed, then quits the
 * app) that desktop's own version doesn't have yet — added per explicit direction, since Android
 * has no equivalent of just leaving the window open unaccepted.
 */
@Composable
fun TermsAcceptanceScreen(onAccept: () -> Unit, onQuit: () -> Unit) {
    val context = LocalContext.current
    var showDeclineConfirm by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null)
            Text(stringResource(Res.string.terms_title), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(Res.string.terms_body),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://tducray.fr/mypwdtool/terms-and-conditions/")),
                    )
                }
            }) {
                Text(stringResource(Res.string.terms_read_link))
            }
            Button(onClick = onAccept) {
                Text(stringResource(Res.string.terms_accept))
            }
            OutlinedButton(
                onClick = { showDeclineConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(Res.string.terms_decline))
            }
        }
    }

    if (showDeclineConfirm) {
        AlertDialog(
            onDismissRequest = { showDeclineConfirm = false },
            title = { Text(stringResource(Res.string.terms_decline_confirm_title)) },
            text = { Text(stringResource(Res.string.terms_decline_confirm_body)) },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = onQuit,
                ) { Text(stringResource(Res.string.terms_confirm_quit)) }
            },
            dismissButton = { TextButton(onClick = { showDeclineConfirm = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }
}
