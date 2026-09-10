package fr.tducray.mypwdtool.desktop

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tducray.mypwdtool.health.AuditEngine
import fr.tducray.mypwdtool.health.HIBPService
import fr.tducray.mypwdtool.health.PasswordIssue
import fr.tducray.mypwdtool.health.PasswordStrength
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.util.UUID

private enum class HealthFilter(val labelRes: StringResource, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ALL(Res.string.health_filter_all, Icons.Filled.Shield),
    WEAK(Res.string.health_filter_weak, Icons.Filled.GppMaybe),
    REUSED(Res.string.health_filter_reused, Icons.Filled.Repeat),
    OUTDATED(Res.string.health_filter_outdated, Icons.Filled.Schedule),
    BREACHED(Res.string.health_filter_breached, Icons.Filled.Shield),
}

/**
 * Port of `Views/PasswordHealthView.swift` — score gauge, filter chips, weak/reused/outdated/
 * breached sections, "Refresh" and "Check all breaches" (HaveIBeenPwned, k-anonymity). Simplified
 * relative to Swift: audits on open/refresh rather than a debounced background re-audit after
 * every vault mutation (that needs an app-wide mutation-observer hook Swift already has via
 * `PasswordHealthViewModel.runInBackground()`, not worth wiring for a first pass here) — a stale
 * result is only ever one manual Refresh away, and HIBP results/weak/reused flags are still
 * persisted to `password_audit` exactly like Swift, so the per-entry health badge stays accurate
 * between full audits.
 */
@Composable
fun PasswordHealthDialog(db: VaultDatabase, dek: ByteArray, controller: PasswordHealthController, onSelectEntry: (UUID) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var issues by remember { mutableStateOf<List<PasswordIssue>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var activeFilter by remember { mutableStateOf(HealthFilter.ALL) }

    fun loadFromDb() {
        val vaultId = db.vaultId?.toString() ?: return
        val records = db.fetchAllAuditRecords().associateBy { it.entryId }
        val entries = db.fetchAllEntries().filter { it.deletedAt == null && it.entryType == EntryType.LOGIN }
        issues = entries.mapNotNull { entry ->
            val r = records[entry.id] ?: return@mapNotNull null
            PasswordIssue(
                entryId = entry.id, entryName = entry.name, username = entry.username,
                strength = r.strength, isWeak = r.isWeak, isReused = r.isReused, isOutdated = r.isOutdated,
                daysSinceRotation = r.daysSinceRotation, reusedWith = r.reusedWith,
                hibpBreachCount = r.hibpBreachCount, hibpCheckedAt = r.hibpCheckedAt,
            )
        }.sortedWith(compareByDescending<PasswordIssue> { it.hasAnyIssue }.thenBy { it.entryName.lowercase() })
    }

    fun refresh() {
        val vaultId = db.vaultId?.toString() ?: return
        isLoading = true
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                db.purgeOrphanedAuditRecords()
                val entries = db.fetchAllEntries().filter { it.deletedAt == null && it.entryType == EntryType.LOGIN }
                val rotationDates = db.fetchLatestPasswordChangeDates()
                AuditEngine.buildPasswordIssues(entries, dek, vaultId, rotationDates)
            }
            db.upsertAuditRecords(
                result.map { issue ->
                    fr.tducray.mypwdtool.health.AuditRecord(
                        entryId = issue.entryId, isWeak = issue.isWeak, isReused = issue.isReused, isOutdated = issue.isOutdated,
                        strengthRaw = issue.strength?.rawValue, daysSinceRotation = issue.daysSinceRotation,
                        reuseCount = issue.reusedWith.size, reusedEntryIds = issue.reusedWith.map { it.first },
                        reusedEntryNames = issue.reusedWith.map { it.second }, auditedAt = java.time.Instant.now(),
                    )
                }
            )
            loadFromDb()
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { loadFromDb(); refresh() }

    val weakEntries = issues.filter { it.isWeak }
    val reusedEntries = issues.filter { it.isReused }
    val outdatedEntries = issues.filter { it.isOutdated }
    val breachedEntries = issues.filter { it.isBreached }
    val affectedCount = issues.count { it.hasAnyIssue }
    val healthScore = if (issues.isEmpty()) 100 else maxOf(0, ((1.0 - affectedCount.toDouble() / issues.size) * 100).toInt())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.health_title), modifier = Modifier.weight(1f))
                if (isLoading) CircularProgressIndicator(modifier = Modifier.size(16.dp))
            }
        },
        text = {
            if (isLoading && issues.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(Res.string.health_analysing), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                val scrollState = rememberScrollState()
                Column(Modifier.width(520.dp)) {
                Box(Modifier.heightIn(max = 480.dp)) {
                    Column(Modifier.verticalScroll(scrollState).padding(end = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { refresh() }, enabled = !isLoading, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.Autorenew, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.health_refresh), fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = { controller.checkAllBreaches(issues) { loadFromDb() } },
                                enabled = !isLoading,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(if (controller.isChecking) Icons.Filled.Stop else Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (controller.isChecking) stringResource(Res.string.health_stop_check) else stringResource(Res.string.health_check_breaches), fontSize = 13.sp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))

                        ScoreHeader(healthScore, issues.size, weakEntries.size, reusedEntries.size, outdatedEntries.size, breachedEntries.size, activeFilter) {
                            activeFilter = if (activeFilter == it) HealthFilter.ALL else it
                        }
                        Spacer(Modifier.height(8.dp))
                        FilterChipsRow(activeFilter) { activeFilter = it }
                        Spacer(Modifier.height(8.dp))

                        if (controller.isChecking) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                LinearProgressIndicator(
                                    progress = { if (controller.total == 0) 0f else controller.progress.toFloat() / controller.total },
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("${controller.progress}/${controller.total}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.WEAK) {
                            IssueSection(stringResource(Res.string.health_section_weak), weakEntries, onSelectEntry) { issue ->
                                issue.strength?.let { StrengthPill(it) }
                            }
                        }
                        if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.REUSED) {
                            IssueSection(stringResource(Res.string.health_section_reused), reusedEntries, onSelectEntry) { issue ->
                                Text(stringResource(Res.string.health_reused_count, issue.reusedWith.size + 1), fontSize = 11.sp, color = Color(0xFFFF9800))
                            }
                        }
                        if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.OUTDATED) {
                            IssueSection(stringResource(Res.string.health_section_outdated), outdatedEntries, onSelectEntry) { issue ->
                                val days = issue.daysSinceRotation ?: 0
                                Text(stringResource(Res.string.health_rotated_ago, days / 365, days % 365 / 30), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.BREACHED) {
                            IssueSection(stringResource(Res.string.health_section_breached), breachedEntries, onSelectEntry) { issue ->
                                Text(stringResource(Res.string.health_breach_count, issue.hibpBreachCount ?: 0), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }

                        if (issues.isEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            Text(stringResource(Res.string.health_no_entries), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (affectedCount == 0) {
                            Spacer(Modifier.height(16.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color(0xFF34A853), modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(Res.string.health_all_good), fontSize = 12.sp, color = Color(0xFF34A853))
                            }
                        }
                    }
                    VerticalScrollbar(adapter = rememberScrollbarAdapter(scrollState), modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
                androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_close)) } },
    )
}

@Composable
private fun ScoreHeader(
    score: Int, total: Int, weak: Int, reused: Int, outdated: Int, breached: Int,
    activeFilter: HealthFilter, onTapStat: (HealthFilter) -> Unit,
) {
    val scoreColor = when {
        score >= 90 -> Color(0xFF34A853)
        score >= 70 -> Color(0xFFFBC02D)
        score >= 50 -> Color(0xFFFF9800)
        else -> Color(0xFFEA4335)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val animatedScore by animateFloatAsState((score / 100f), animationSpec = tween(600, easing = LinearEasing), label = "score")
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(64.dp)) {
                drawArc(
                    color = Color(0xFFE0E0E0), startAngle = -90f, sweepAngle = 360f, useCenter = false,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round), size = Size(size.width, size.height),
                )
                drawArc(
                    color = scoreColor, startAngle = -90f, sweepAngle = 360f * animatedScore, useCenter = false,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round), size = Size(size.width, size.height),
                )
            }
            Text("$score", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = scoreColor)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(
                when {
                    score >= 90 -> stringResource(Res.string.health_score_excellent)
                    score >= 70 -> stringResource(Res.string.health_score_good)
                    score >= 50 -> stringResource(Res.string.health_score_fair)
                    else -> stringResource(Res.string.health_score_needs_attention)
                },
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                StatBadge(weak, stringResource(Res.string.health_filter_weak), Color(0xFFEA4335), HealthFilter.WEAK, activeFilter, onTapStat)
                StatBadge(reused, stringResource(Res.string.health_filter_reused), Color(0xFFFF9800), HealthFilter.REUSED, activeFilter, onTapStat)
                StatBadge(outdated, stringResource(Res.string.health_filter_outdated), Color(0xFFFBC02D), HealthFilter.OUTDATED, activeFilter, onTapStat)
                StatBadge(breached, stringResource(Res.string.health_filter_breached), Color(0xFFEA4335), HealthFilter.BREACHED, activeFilter, onTapStat)
            }
            Spacer(Modifier.height(4.dp))
            Text(stringResource(Res.string.health_entries_analysed, total), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatBadge(count: Int, label: String, color: Color, filter: HealthFilter, activeFilter: HealthFilter, onTap: (HealthFilter) -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (activeFilter == filter) color.copy(alpha = 0.12f) else Color.Transparent)
            .clickable { onTap(filter) }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("$count", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (count > 0) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FilterChipsRow(active: HealthFilter, onChange: (HealthFilter) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        HealthFilter.entries.forEachIndexed { index, filter ->
            val isSelected = filter == active
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onChange(filter) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(filter.icon, contentDescription = null, tint = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(filter.labelRes), fontSize = 12.sp, color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface)
            }
            if (index != HealthFilter.entries.lastIndex) Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
private fun IssueSection(title: String, issues: List<PasswordIssue>, onSelectEntry: (UUID) -> Unit, badge: @Composable (PasswordIssue) -> Unit) {
    if (issues.isEmpty()) return
    Spacer(Modifier.height(12.dp))
    Text("$title (${issues.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(4.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        issues.forEachIndexed { index, issue ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelectEntry(issue.entryId) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0.33f, 0.34f, 0.98f, 0.15f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Shield, contentDescription = null, tint = Color(0.33f, 0.34f, 0.98f), modifier = Modifier.size(13.dp))
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(issue.entryName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    issue.username?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                badge(issue)
            }
            if (index != issues.lastIndex) androidx.compose.material3.HorizontalDivider()
        }
    }
}

@Composable
private fun StrengthPill(strength: PasswordStrength) {
    val color = when (strength) {
        PasswordStrength.VERY_WEAK, PasswordStrength.WEAK -> Color(0xFFEA4335)
        PasswordStrength.FAIR -> Color(0xFFFF9800)
        PasswordStrength.STRONG, PasswordStrength.VERY_STRONG -> Color(0xFF34A853)
    }
    Text(stringResource(strength.labelRes), fontSize = 11.sp, color = color)
}
