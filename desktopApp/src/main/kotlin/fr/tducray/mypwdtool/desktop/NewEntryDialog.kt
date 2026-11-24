package fr.tducray.mypwdtool.desktop

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.RemoveCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberDialogState
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.favicon.FaviconService
import fr.tducray.mypwdtool.favicon.extractDomain
import fr.tducray.mypwdtool.security.SecurityEventLogger
import fr.tducray.mypwdtool.security.SecurityEventType
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.sync.SyncManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import org.jetbrains.compose.resources.stringResource
import java.time.Instant
import java.util.UUID

/** Port of the Swift app's "New entry" sheet — a modal dialog with Cancel/Save at the bottom,
 * confirmed against a live screenshot (2026-07-24). Deliberately a separate composable from
 * [EntryDetailPane] rather than a shared "isNew" mode: the two now have genuinely different
 * chrome (bottom Cancel/Save vs. top-right Save, modal dialog vs. inline pane), and now that
 * creation no longer flows through EntryDetailPane at all, that composable goes back to being
 * edit-only — simpler than carrying a mode flag through fields it doesn't need. */
@Composable
fun NewEntryDialog(
    db: VaultDatabase,
    dek: ByteArray,
    syncManager: SyncManager,
    securityLogger: SecurityEventLogger,
    faviconService: FaviconService,
    onDismiss: () -> Unit,
    onSaved: (Entry) -> Unit,
) {
    var entryType by remember { mutableStateOf(EntryType.LOGIN) }
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var websites by remember { mutableStateOf(listOf("")) }
    var password by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var cardNumber by remember { mutableStateOf("") }
    var cardExpiry by remember { mutableStateOf("") }
    var cardCvv by remember { mutableStateOf("") }
    var cardPin by remember { mutableStateOf("") }
    var totpSecret by remember { mutableStateOf("") }
    var passkeyRelyingPartyId by remember { mutableStateOf("") }
    var passkeyCredentialId by remember { mutableStateOf("") }
    var passkeyUserHandle by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showPasswordGenerator by remember { mutableStateOf(false) }
    var showCvv by remember { mutableStateOf(false) }
    var showPin by remember { mutableStateOf(false) }
    var cardNumberFocused by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    fun save() {
        val id = UUID.randomUUID()
        val now = Instant.now()
        val vaultId = db.vaultId?.toString() ?: "unknown-vault"
        fun enc(field: String, plain: String): String? =
            plain.takeIf { it.isNotEmpty() }?.let { CryptoManager.encrypt(it, dek, CryptoManager.aad(vaultId, id.toString(), field)) }

        val entry = Entry(
            id = id,
            name = name,
            username = username.takeIf { it.isNotEmpty() },
            websites = websites.map { it.trim() }.filter { it.isNotEmpty() },
            encryptedPassword = enc("password", password),
            encryptedNote = enc("note", note),
            encryptedCardNumber = enc("cardNumber", cardNumber),
            encryptedCardExpiry = enc("cardExpiry", cardExpiry),
            encryptedCardCVV = enc("cardCvv", cardCvv),
            encryptedCardPin = enc("cardPin", cardPin),
            encryptedTOTPSecret = enc("totpSecret", totpSecret),
            passkeyRelyingPartyId = passkeyRelyingPartyId.takeIf { it.isNotEmpty() },
            encryptedPasskeyCredentialId = enc("passkeyCredentialId", passkeyCredentialId),
            encryptedPasskeyUserHandle = enc("passkeyUserHandle", passkeyUserHandle),
            entryType = entryType,
            createdAt = now,
            updatedAt = now,
        )
        db.insertEntry(entry)
        syncManager.enqueueUpsert(entry)
        securityLogger.log(SecurityEventType.ENTRY_CREATED, detail = name)
        onSaved(entry)
    }

    // A real, separate OS window (not the generic multiplatform `Dialog`, which on desktop gets
    // sized/clipped relative to the parent window's own bounds instead of having independent
    // size — confirmed live: the bottom Cancel/Save row was getting clipped, only reachable by
    // manually resizing the whole app window). `DialogWindow` is Compose Desktop's own API for
    // exactly this: an independent, resizable window, centered on the parent.
    DialogWindow(
        onCloseRequest = onDismiss,
        title = stringResource(Res.string.entry_new_title),
        state = rememberDialogState(size = DpSize(560.dp, 720.dp), position = WindowPosition(Alignment.Center)),
    ) {
        Surface(color = androidx.compose.ui.graphics.Color.White) {
            Column(Modifier.fillMaxSize()) {
                val scrollState = rememberScrollState()
                Box(Modifier.weight(1f)) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(scrollState).padding(20.dp).padding(end = 8.dp),
                ) {
                    SectionCard {
                        SegmentedTypePicker(entryType, onChange = { entryType = it })
                        Spacer(Modifier.height(12.dp))
                        SectionLabel(stringResource(Res.string.entry_name_label))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            EntryIcon(entryType, size = 28.dp, domain = websites.firstOrNull()?.let(::extractDomain), faviconService = faviconService)
                            Spacer(Modifier.width(10.dp))
                            CompactTextField(
                                value = name,
                                onValueChange = { name = it },
                                placeholder = stringResource(Res.string.field_name),
                                textStyle = MaterialTheme.typography.titleSmall,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(androidx.compose.ui.graphics.Color.White)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))

                    if (entryType == EntryType.LOGIN) {
                        SectionLabel(stringResource(Res.string.section_general))
                        val removeText = stringResource(Res.string.common_remove)
                        SectionCard {
                            FieldBox(stringResource(Res.string.field_username), username, { username = it }, trailing = { CopyIconButton(clipboard, username) })
                            websites.forEachIndexed { idx, url ->
                                Spacer(Modifier.height(6.dp))
                                FieldBox(stringResource(Res.string.field_website), url, { newVal -> websites = websites.toMutableList().also { it[idx] = newVal } }, trailing = {
                                    if (websites.size > 1) {
                                        SmallIconButton(onClick = { websites = websites.toMutableList().also { it.removeAt(idx) } }) {
                                            Icon(Icons.Filled.RemoveCircle, contentDescription = removeText, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                })
                            }
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { websites = websites + "" }) {
                                Icon(Icons.Filled.AddCircle, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(Res.string.entry_add_url))
                            }
                        }
                        Spacer(Modifier.height(12.dp))

                        SectionLabel(stringResource(Res.string.field_password))
                        val toggleVisibilityText = stringResource(Res.string.common_toggle_visibility_cd)
                        val generateText = stringResource(Res.string.entry_generate_password_cd)
                        SectionCard {
                            FieldBox(
                                stringResource(Res.string.field_password), password, { password = it },
                                isPassword = !showPassword,
                                trailing = {
                                    SmallIconButton(onClick = { showPassword = !showPassword }) {
                                        Icon(if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityText)
                                    }
                                    CopyIconButton(clipboard, password)
                                    SmallIconButton(onClick = { showPasswordGenerator = true }) {
                                        Icon(Icons.Filled.Casino, contentDescription = generateText)
                                    }
                                },
                            )
                        }
                        Spacer(Modifier.height(12.dp))

                        TotpSection("new-entry", totpSecret, { totpSecret = it }, clipboard)
                        Spacer(Modifier.height(12.dp))

                        PasskeySection(
                            "new-entry",
                            passkeyRelyingPartyId, { passkeyRelyingPartyId = it },
                            passkeyCredentialId, { passkeyCredentialId = it },
                            passkeyUserHandle, { passkeyUserHandle = it },
                            clipboard,
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    if (entryType == EntryType.CARD) {
                        SectionLabel(stringResource(Res.string.section_credit_card))
                        val toggleVisibilityCardText = stringResource(Res.string.common_toggle_visibility_cd)
                        SectionCard {
                            FieldBox(
                                stringResource(Res.string.field_card_number),
                                if (cardNumberFocused) cardNumber else formatCardNumber(cardNumber),
                                { cardNumber = it.filter(Char::isDigit).take(19) },
                                onFocusChanged = { cardNumberFocused = it.isFocused },
                                trailing = { CopyIconButton(clipboard, cardNumber) },
                            )
                            Spacer(Modifier.height(6.dp))
                            FieldBox(stringResource(Res.string.field_card_expires), cardExpiry, { cardExpiry = it })
                            Spacer(Modifier.height(6.dp))
                            FieldBox(stringResource(Res.string.field_card_cvv), cardCvv, { cardCvv = it }, isPassword = !showCvv, trailing = {
                                SmallIconButton(onClick = { showCvv = !showCvv }) {
                                    Icon(if (showCvv) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityCardText)
                                }
                            })
                            Spacer(Modifier.height(6.dp))
                            FieldBox(stringResource(Res.string.field_card_pin), cardPin, { cardPin = it }, isPassword = !showPin, trailing = {
                                SmallIconButton(onClick = { showPin = !showPin }) {
                                    Icon(if (showPin) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = toggleVisibilityCardText)
                                }
                            })
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    SectionLabel(stringResource(Res.string.section_note))
                    SectionCard {
                        androidx.compose.foundation.text.BasicTextField(
                            value = note,
                            onValueChange = { note = it },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(8.dp),
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(scrollState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_cancel)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { save() }, enabled = name.isNotBlank()) { Text(stringResource(Res.string.common_save)) }
                }
            }
        }

        // Must stay inside this DialogWindow's content, not after it: a dialog composed outside
        // a DialogWindow's scope parents to the main app window's scene instead of this window's,
        // leaving the generator floating over the main window while the "New entry" window itself
        // stays non-interactive underneath (reported live 2026-11-24).
        if (showPasswordGenerator) {
            PasswordGeneratorDialog(
                onDismiss = { showPasswordGenerator = false },
                onUse = { password = it; showPasswordGenerator = false },
            )
        }
    }
}
