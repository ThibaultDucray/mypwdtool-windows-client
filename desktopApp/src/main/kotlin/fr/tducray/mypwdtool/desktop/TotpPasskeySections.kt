package fr.tducray.mypwdtool.desktop

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.totp.TOTPGenerator
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/**
 * Port of `Views/EntryDetailView.swift`'s `totpSection` — collapsible "Two-Factor Auth" section,
 * countdown ring + live 6-digit code when a secret is present, a plain base32-seed entry field
 * otherwise. No QR-scan (desktop has no camera-scan flow in Swift either outside iOS).
 */
@Composable
internal fun TotpSection(
    key: Any,
    secret: String,
    onSecretChange: (String) -> Unit,
    clipboard: ClipboardManager,
) {
    // Keyed by the entry, not just remembered bare — EntryDetailPane's caller doesn't wrap it in
    // a Compose key() block, so this composable's slot-table identity is reused across different
    // entries. An unkeyed `expanded` latched onto whichever entry was viewed first and silently
    // applied to every entry after that (a real TOTP/passkey hidden behind "Add …", or an empty
    // one shown expanded) until the app was restarted. Reported live (2026-07-30) — no data was
    // ever actually lost, purely a stale UI toggle.
    var expanded by remember(key) { mutableStateOf(secret.isNotBlank()) }
    var showClearConfirm by remember(key) { mutableStateOf(false) }

    SectionLabel(stringResource(Res.string.section_two_factor_auth))
    if (!expanded) {
        TextButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(Res.string.totp_add_authenticator), fontSize = 13.sp)
        }
        return
    }

    SectionCard {
        if (secret.isNotBlank()) {
            var code by remember(secret) { mutableStateOf(TOTPGenerator.generate(secret)) }
            var secondsRemaining by remember { mutableStateOf(TOTPGenerator.secondsRemaining()) }
            var progress by remember { mutableStateOf(TOTPGenerator.progress()) }
            LaunchedEffect(secret) {
                while (true) {
                    code = TOTPGenerator.generate(secret)
                    secondsRemaining = TOTPGenerator.secondsRemaining()
                    progress = TOTPGenerator.progress()
                    delay(1000)
                }
            }
            val animatedProgress by animateFloatAsState(progress.toFloat(), animationSpec = tween(900, easing = LinearEasing))
            val ringColor = MaterialTheme.colorScheme.primary
            val currentCode = code

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.foundation.Canvas(Modifier.size(28.dp)) {
                        drawArc(
                            color = Color(0xFFE0E0E0),
                            startAngle = -90f, sweepAngle = 360f, useCenter = false,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                            size = Size(size.width, size.height),
                        )
                        drawArc(
                            color = ringColor,
                            startAngle = -90f, sweepAngle = 360f * (1f - animatedProgress), useCenter = false,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                            size = Size(size.width, size.height),
                        )
                    }
                    Text(
                        "$secondsRemaining",
                        fontSize = 9.sp,
                        lineHeight = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = LocalTextStyle.current.copy(
                            lineHeightStyle = LineHeightStyle(
                                alignment = LineHeightStyle.Alignment.Center,
                                trim = LineHeightStyle.Trim.Both,
                            ),
                        ),
                    )
                }
                Spacer(Modifier.width(10.dp))
                val invalidSecretText = stringResource(Res.string.totp_invalid_secret)
                Text(
                    currentCode?.let { it.take(3) + " " + it.drop(3) } ?: invalidSecretText,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (currentCode != null) CopyIconButton(clipboard, currentCode)
            }
            Spacer(Modifier.height(8.dp))
        }
        val clearCdText = stringResource(Res.string.common_clear_cd)
        FieldBox(
            stringResource(Res.string.field_totp_secret),
            secret,
            onSecretChange,
            isPassword = true,
            trailing = {
                if (secret.isNotBlank()) {
                    SmallIconButton(onClick = { showClearConfirm = true }) {
                        Icon(Icons.Filled.Close, contentDescription = clearCdText, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    }
                }
            },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(Res.string.totp_remove_confirm_title)) },
            confirmButton = {
                TextButton(onClick = { onSecretChange(""); expanded = false; showClearConfirm = false }) { Text(stringResource(Res.string.common_remove)) }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }
}

/**
 * Port of `Views/EntryDetailView.swift`'s `passkeySection` — plain metadata storage, not a real
 * WebAuthn ceremony (Swift's version isn't one either): relying-party ID, credential ID, user
 * handle, each just copy-able text.
 */
@Composable
internal fun PasskeySection(
    key: Any,
    relyingPartyId: String,
    onRelyingPartyIdChange: (String) -> Unit,
    credentialId: String,
    onCredentialIdChange: (String) -> Unit,
    userHandle: String,
    onUserHandleChange: (String) -> Unit,
    clipboard: ClipboardManager,
) {
    // See TotpSection's identical fix — same unkeyed-remember-reused-across-entries bug.
    var expanded by remember(key) { mutableStateOf(relyingPartyId.isNotBlank() || credentialId.isNotBlank() || userHandle.isNotBlank()) }

    SectionLabel(stringResource(Res.string.section_passkey))
    if (!expanded) {
        TextButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(Res.string.passkey_add_info), fontSize = 13.sp)
        }
        return
    }

    SectionCard {
        FieldBox(stringResource(Res.string.field_relying_party), relyingPartyId, onRelyingPartyIdChange)
        Spacer(Modifier.height(6.dp))
        FieldBox(stringResource(Res.string.field_credential_id), credentialId, onCredentialIdChange, isPassword = true, trailing = {
            CopyIconButton(clipboard, credentialId)
        })
        Spacer(Modifier.height(6.dp))
        FieldBox(stringResource(Res.string.field_user_handle), userHandle, onUserHandleChange, isPassword = true, trailing = {
            CopyIconButton(clipboard, userHandle)
        })
    }
}
