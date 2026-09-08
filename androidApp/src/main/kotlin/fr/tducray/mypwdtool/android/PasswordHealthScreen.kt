package fr.tducray.mypwdtool.android

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.health.AuditEngine
import fr.tducray.mypwdtool.health.AuditRecord
import fr.tducray.mypwdtool.health.HIBPService
import fr.tducray.mypwdtool.health.PasswordIssue
import fr.tducray.mypwdtool.health.PasswordStrength
import fr.tducray.mypwdtool.shared.resources.*
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.time.Instant
import java.util.UUID

private enum class HealthFilter(val labelRes: StringResource, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ALL(Res.string.health_filter_all, Icons.Filled.Shield),
    WEAK(Res.string.health_filter_weak, Icons.Filled.GppMaybe),
    REUSED(Res.string.health_filter_reused, Icons.Filled.Repeat),
    OUTDATED(Res.string.health_filter_outdated, Icons.Filled.Schedule),
    BREACHED(Res.string.health_filter_breached, Icons.Filled.Shield),
}

/**
 * Port of `Views/PasswordHealthView.swift` — same as desktopApp's PasswordHealthDialog.kt (score
 * gauge, filter chips, weak/reused/outdated/breached sections, Refresh + Check all breaches), as
 * a pushed full-screen destination instead of a dialog, matching this app's own navigation
 * pattern. Same simplification as desktop: audits on open/Refresh rather than a debounced
 * background re-audit after every mutation.
 */
@Composable
fun PasswordHealthScreen(db: VaultDatabase, dek: ByteArray, controller: PasswordHealthController, onSelectEntry: (UUID) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var issues by remember { mutableStateOf<List<PasswordIssue>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var activeFilter by remember { mutableStateOf(HealthFilter.ALL) }

    fun loadFromDb() {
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
                    AuditRecord(
                        entryId = issue.entryId, isWeak = issue.isWeak, isReused = issue.isReused, isOutdated = issue.isOutdated,
                        strengthRaw = issue.strength?.rawValue, daysSinceRotation = issue.daysSinceRotation,
                        reuseCount = issue.reusedWith.size, reusedEntryIds = issue.reusedWith.map { it.first },
                        reusedEntryNames = issue.reusedWith.map { it.second }, auditedAt = Instant.now(),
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

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.health_title), fontWeight = FontWeight.Bold) },
            )
        },
    ) { padding ->
        if (isLoading && issues.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(Res.string.health_analysing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { refresh() }, enabled = !isLoading, modifier = Modifier.weight(1f)) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Autorenew, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.health_refresh))
                    }
                    OutlinedButton(
                        onClick = { controller.checkAllBreaches(issues) { loadFromDb() } },
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(if (controller.isChecking) Icons.Filled.Stop else Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (controller.isChecking) stringResource(Res.string.health_stop_check) else stringResource(Res.string.health_check_breaches))
                    }
                }
                Spacer(Modifier.height(12.dp))

                ScoreHeader(healthScore, issues.size, weakEntries.size, reusedEntries.size, outdatedEntries.size, breachedEntries.size, activeFilter) {
                    activeFilter = if (activeFilter == it) HealthFilter.ALL else it
                }
                Spacer(Modifier.height(12.dp))
                FilterChipsRow(activeFilter) { activeFilter = it }
                Spacer(Modifier.height(12.dp))

                if (controller.isChecking) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            progress = { if (controller.total == 0) 0f else controller.progress.toFloat() / controller.total },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("${controller.progress}/${controller.total}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.WEAK) {
                    IssueSection(stringResource(Res.string.health_section_weak), weakEntries, onSelectEntry) { issue ->
                        issue.strength?.let { StrengthPill(it) }
                    }
                }
                if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.REUSED) {
                    IssueSection(stringResource(Res.string.health_section_reused), reusedEntries, onSelectEntry) { issue ->
                        Text(stringResource(Res.string.health_reused_count, issue.reusedWith.size + 1), style = MaterialTheme.typography.labelSmall, color = Color(0xFFFF9800))
                    }
                }
                if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.OUTDATED) {
                    IssueSection(stringResource(Res.string.health_section_outdated), outdatedEntries, onSelectEntry) { issue ->
                        val days = issue.daysSinceRotation ?: 0
                        Text(stringResource(Res.string.health_rotated_ago, days / 365, days % 365 / 30), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (activeFilter == HealthFilter.ALL || activeFilter == HealthFilter.BREACHED) {
                    IssueSection(stringResource(Res.string.health_section_breached), breachedEntries, onSelectEntry) { issue ->
                        Text(stringResource(Res.string.health_breach_count, issue.hibpBreachCount ?: 0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }

                if (issues.isEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(Res.string.health_no_entries), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (affectedCount == 0) {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color(0xFF34A853), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(Res.string.health_all_good), color = Color(0xFF34A853))
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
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
    FormSection {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val animatedScore by animateFloatAsState(score / 100f, animationSpec = tween(600, easing = LinearEasing), label = "score")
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
                Text("$score", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = scoreColor)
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
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    StatBadge(weak, stringResource(Res.string.health_filter_weak), Color(0xFFEA4335), HealthFilter.WEAK, activeFilter, onTapStat)
                    StatBadge(reused, stringResource(Res.string.health_filter_reused), Color(0xFFFF9800), HealthFilter.REUSED, activeFilter, onTapStat)
                    StatBadge(outdated, stringResource(Res.string.health_filter_outdated), Color(0xFFFBC02D), HealthFilter.OUTDATED, activeFilter, onTapStat)
                    StatBadge(breached, stringResource(Res.string.health_filter_breached), Color(0xFFEA4335), HealthFilter.BREACHED, activeFilter, onTapStat)
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.health_entries_analysed, total), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
        Text("$count", fontWeight = FontWeight.Bold, color = if (count > 0) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(filter.icon, contentDescription = null, tint = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(filter.labelRes), style = MaterialTheme.typography.labelMedium, color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface)
            }
            if (index != HealthFilter.entries.lastIndex) Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
private fun IssueSection(title: String, issues: List<PasswordIssue>, onSelectEntry: (UUID) -> Unit, badge: @Composable (PasswordIssue) -> Unit) {
    if (issues.isEmpty()) return
    Spacer(Modifier.height(8.dp))
    FormSectionLabel("$title (${issues.size})")
    FormSection {
        issues.forEachIndexed { index, issue ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelectEntry(issue.entryId) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(0.33f, 0.34f, 0.98f, 0.15f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Shield, contentDescription = null, tint = Color(0.33f, 0.34f, 0.98f), modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(issue.entryName, fontWeight = FontWeight.Medium)
                    issue.username?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                badge(issue)
            }
            if (index != issues.lastIndex) HorizontalDivider()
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
    Text(stringResource(strength.labelRes), style = MaterialTheme.typography.labelSmall, color = color)
}
