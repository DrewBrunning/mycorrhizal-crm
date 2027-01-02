package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.BackgroundJobStatus
import com.mycorrhizal.crm.model.network.ImageUsage
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.SystemStatusStorage
import com.mycorrhizal.crm.model.network.SystemStatusUpdate
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.formatInstant
import com.mycorrhizal.crm.ui.util.formatFileSize
import java.text.NumberFormat
import kotlin.math.roundToInt

private const val PERCENT = 100.0
private const val LABEL_SHARE = 0.42f
private const val STATUS_HEALTHY = "healthy"
private const val STATUS_DEGRADED = "degraded"
private const val STATUS_UNHEALTHY = "unhealthy"
private const val STATUS_OK = "ok"
private const val STATUS_NOT_CONFIGURED = "not_configured"
private const val THRESHOLD_WARNING = "warning"
private const val THRESHOLD_CRITICAL = "critical"

/**
 * Issue #3903: Settings > Administration > System status (web's `/system-status`). Admin-only,
 * read-only snapshot of the instance: overall health, the per-facet checks, version and uptime,
 * database/migrations, storage, configuration and the opt-in update check. Missing optional
 * values are left out rather than shown as zero or raw nulls, and a refresh failure keeps the
 * last snapshot on screen with a translated Retry.
 */
@Composable
fun SystemStatusScreen(onBack: () -> Unit, viewModel: SystemStatusViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SystemStatusScreenContent(
        state = state,
        onBack = onBack,
        onRefresh = viewModel::load
    )
}

@Composable
fun SystemStatusScreenContent(
    state: SystemStatusUiState,
    onBack: () -> Unit = {},
    onRefresh: () -> Unit = {}
) {
    val error = state.error
    val status = state.status

    SettingsScaffold(
        title = stringResource(R.string.settings_system_status_title),
        onBack = onBack
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && status != null,
            onRefresh = onRefresh,
            modifier = padding.fillMaxSize()
        ) {
            when {
                status != null -> SystemStatusContent(
                    status = status,
                    error = error,
                    isLoading = state.isLoading,
                    onRefresh = onRefresh,
                    onRetry = onRefresh
                )

                error != null -> ErrorState(
                    error = error,
                    onRetry = onRefresh,
                    modifier = Modifier.fillMaxSize()
                )

                else -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        }
    }
}

@Composable
private fun SystemStatusContent(
    status: SystemStatusResponse,
    error: ApiError?,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onRetry: () -> Unit
) {
    SettingsColumn {
        OverallStatus(status.overall, isLoading, onRefresh)
        if (error != null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = error.localizedMessage(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
                TextButton(onClick = onRetry, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.action_retry))
                }
            }
        }
        HealthSection(status)
        VersionSection(status)
        DatabaseSection(status)
        StorageSection(status)
        ConfigurationSection(status)
        UpdateSection(status.update)
    }
}

@Composable
private fun OverallStatus(overall: String, isLoading: Boolean, onRefresh: () -> Unit) {
    val title = stringResource(R.string.settings_system_status_overall)
    val label = statusLabel(overall)
    // At a large font size Refresh moves below, so the status keeps the full width.
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .padding(end = 8.dp)
                // One stop for a screen reader; a refresh that changes the status is read out.
                .clearAndSetSemantics {
                    contentDescription = "$title, $label"
                    liveRegion = LiveRegionMode.Polite
                }
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            val (container, content) = overallColors(overall)
            Surface(
                color = container,
                contentColor = content,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.testTag("system-status-overall")
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
        OutlinedButton(
            onClick = onRefresh,
            enabled = !isLoading,
            modifier = Modifier.buttonFocusRing()
        ) {
            Text(stringResource(R.string.settings_system_status_refresh))
        }
    }
}

@Composable
private fun overallColors(status: String): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (status) {
        STATUS_HEALTHY -> scheme.primaryContainer to scheme.onPrimaryContainer
        STATUS_DEGRADED -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        STATUS_UNHEALTHY -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
}

@Composable
private fun StatusSection(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().testTag("system-status-$tag")) {
        SettingsSectionHeader(title)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content
        )
    }
}

/** A label and its value, read by a screen reader as one stop. */
@Composable
private fun DetailRow(label: String, value: String) {
    LabelValue(label, value, Modifier.semantics(mergeDescendants = true) {})
}

/**
 * The label beside its value, or above it when a word of the label is too long for its column, so
 * that no word is broken in two.
 */
@Composable
private fun LabelValue(label: String, value: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val labelStyle = LocalTextStyle.current.merge(MaterialTheme.typography.bodyMedium)
    Layout(
        content = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value.orDash(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                overflow = TextOverflow.Visible
            )
        },
        modifier = modifier.fillMaxWidth()
    ) { (labelText, valueText), constraints ->
        val width = constraints.maxWidth
        val gap = 8.dp.roundToPx()
        val column = ((width - gap) * LABEL_SHARE).roundToInt()
        // The line breaker itself is asked: it does not break at every hyphen, so the label's
        // minimum intrinsic width understates what a word such as "SQLite-Version" needs.
        val stacked = measurer
            .measure(label, labelStyle, constraints = Constraints(maxWidth = column))
            .breaksInsideWord()
        val labelPlaced = labelText.measure(Constraints.fixedWidth(if (stacked) width else column))
        val valuePlaced = valueText.measure(
            Constraints.fixedWidth(if (stacked) width else width - gap - column)
        )
        val height = if (stacked) {
            labelPlaced.height + valuePlaced.height
        } else {
            maxOf(labelPlaced.height, valuePlaced.height)
        }
        layout(width, height) {
            labelPlaced.placeRelative(0, 0)
            if (stacked) {
                valuePlaced.placeRelative(0, labelPlaced.height)
            } else {
                valuePlaced.placeRelative(column + gap, 0)
            }
        }
    }
}

private fun TextLayoutResult.breaksInsideWord(): Boolean {
    val text = layoutInput.text.text
    return (0 until lineCount - 1)
        .map { getLineEnd(it) }
        .any { end -> !text[end - 1].isWhitespace() && text[end - 1] != '-' }
}

@Composable
private fun HealthSection(status: SystemStatusResponse) {
    val health = status.health
    StatusSection(
        title = stringResource(R.string.settings_system_status_health_title),
        tag = "health"
    ) {
        HealthRow(
            stringResource(R.string.settings_system_status_health_facets_database),
            health.database.status,
            health.database.reason
        )
        HealthRow(
            stringResource(R.string.settings_system_status_health_facets_migrations),
            health.migrations.status,
            health.migrations.reason
        )
        HealthRow(
            stringResource(R.string.settings_system_status_health_facets_integrity_check),
            health.integrityCheck.status,
            health.integrityCheck.reason
        )
        health.dataIntegrity?.let { integrity ->
            HealthRow(
                stringResource(R.string.settings_system_status_health_facets_data_integrity),
                integrity.status,
                integrity.reason
            )
        }
        HealthRow(
            stringResource(R.string.settings_system_status_health_facets_restore_drill),
            health.restoreDrill.status,
            health.restoreDrill.reason
        )
        val jobs = health.backgroundJobs
        HealthRow(
            stringResource(R.string.settings_system_status_health_facets_background_jobs),
            jobs.status,
            jobs.reason
        )
        jobs.jobs.forEach { job -> BackgroundJobRow(job) }
        health.integrations.forEach { (name, detail) ->
            HealthRow(name, detail.status, detail.reason)
        }
    }
}

@Composable
private fun HealthRow(label: String, status: String, reason: String?) {
    // The reason belongs to the same stop as the check it explains.
    Column(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        LabelValue(label, statusLabel(status))
        reason?.takeIf { it.isNotBlank() }?.let { ReasonText(it) }
    }
}

@Composable
private fun BackgroundJobRow(job: BackgroundJobStatus) {
    val state = when {
        job.stuck -> stringResource(R.string.settings_system_status_health_job_stuck)
        job.locked -> stringResource(R.string.settings_system_status_health_job_running)
        else -> return
    }
    // No time: `last_run_at` is the last successful run (the start, on a job's first one), so
    // next to the state it would read as "running since".
    Text(
        text = "${job.name}: $state",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun ReasonText(reason: String) {
    Text(
        text = reason,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun VersionSection(status: SystemStatusResponse) {
    val version = status.version
    val startedAt = formatInstant(status.uptime.startedAt)
    val buildDate = formatInstant(version.buildDate)
    StatusSection(
        title = stringResource(R.string.settings_system_status_version_title),
        tag = "version"
    ) {
        DetailRow(
            stringResource(R.string.settings_system_status_version_version),
            version.version
        )
        version.commit?.takeIf { it.isNotBlank() }?.let { commit ->
            DetailRow(stringResource(R.string.settings_system_status_version_commit), commit)
        }
        if (buildDate.isNotBlank()) {
            DetailRow(stringResource(R.string.settings_system_status_version_build_date), buildDate)
        }
        if (startedAt.isNotBlank()) {
            DetailRow(stringResource(R.string.settings_system_status_version_started_at), startedAt)
        }
        DetailRow(
            stringResource(R.string.settings_system_status_version_uptime),
            formatUptime(status.uptime.uptimeSeconds)
        )
    }
}

@Composable
private fun DatabaseSection(status: SystemStatusResponse) {
    val database = status.database
    val migration = status.migration
    StatusSection(
        title = stringResource(R.string.settings_system_status_database_migrations_title),
        tag = "database"
    ) {
        DetailRow(
            stringResource(R.string.settings_system_status_database_sqlite_version),
            database.sqliteVersion
        )
        DetailRow(
            stringResource(R.string.settings_system_status_database_journal_mode),
            database.journalMode
        )
        DetailRow(
            stringResource(R.string.settings_system_status_database_wal_bytes),
            formatFileSize(database.walBytes)
        )
        DetailRow(
            stringResource(R.string.settings_system_status_migration_applied),
            migration.applied.toString()
        )
        DetailRow(
            stringResource(R.string.settings_system_status_migration_latest),
            migration.latest.toString()
        )
        DetailRow(
            stringResource(R.string.settings_system_status_migration_pending),
            migration.pending.toString()
        )
        DetailRow(
            stringResource(R.string.settings_system_status_migration_dirty),
            stringResource(
                if (migration.dirty) {
                    R.string.settings_system_status_migration_dirty_yes
                } else {
                    R.string.settings_system_status_migration_dirty_no
                }
            )
        )
    }
}

@Composable
private fun StorageSection(status: SystemStatusResponse) {
    val storage = status.storage
    val dateFormat = LocalDateFormat.current
    val projectedFullAt = storage.projectedFullAt
        ?.let { DateFormat.formatTimestamp(it, dateFormat) }
        .orEmpty()
    StatusSection(
        title = stringResource(R.string.settings_system_status_storage_title),
        tag = "storage"
    ) {
        DetailRow(
            stringResource(R.string.settings_system_status_storage_database_size),
            formatFileSize(storage.databaseBytes)
        )
        val filesystem = storage.filesystem
        if (filesystem.totalBytes > 0) {
            val used = filesystem.totalBytes - filesystem.freeBytes
            val usedOf = stringResource(
                R.string.settings_system_status_storage_used_of,
                formatFileSize(used),
                formatFileSize(filesystem.totalBytes)
            )
            val percent = storage.usagePercent?.let { formatPercent(it) }
            DetailRow(
                stringResource(R.string.settings_system_status_storage_filesystem),
                if (percent == null) {
                    usedOf
                } else {
                    stringResource(
                        R.string.settings_system_status_storage_used_percent,
                        usedOf,
                        percent
                    )
                }
            )
            DetailRow(
                stringResource(R.string.settings_system_status_storage_free),
                formatFileSize(filesystem.freeBytes)
            )
        }
        storage.growth7dBytes?.let { bytes ->
            DetailRow(
                stringResource(R.string.settings_system_status_storage_growth7d),
                signedFileSize(bytes)
            )
        }
        storage.growth30dBytes?.let { bytes ->
            DetailRow(
                stringResource(R.string.settings_system_status_storage_growth30d),
                signedFileSize(bytes)
            )
        }
        storage.growth90dBytes?.let { bytes ->
            DetailRow(
                stringResource(R.string.settings_system_status_storage_growth90d),
                signedFileSize(bytes)
            )
        }
        if (projectedFullAt.isNotBlank()) {
            DetailRow(
                stringResource(R.string.settings_system_status_storage_projected_full),
                projectedFullAt
            )
        }
        storage.usagePercent?.let { percent ->
            when (storage.threshold) {
                THRESHOLD_WARNING -> StorageThresholdChip(
                    stringResource(
                        R.string.settings_system_status_storage_threshold_warning,
                        percent
                    ),
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer
                )

                THRESHOLD_CRITICAL -> StorageThresholdChip(
                    stringResource(
                        R.string.settings_system_status_storage_threshold_critical,
                        percent
                    ),
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
        storage.images?.let { ImageStorage(it) }
        if (storage.directories.isNotEmpty()) {
            StorageDirectories(storage)
        }
    }
}

@Composable
private fun StorageThresholdChip(text: String, container: Color, content: Color) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

/** Gallery image storage (ADR 0040): the total, then each owner kind. */
@Composable
private fun ImageStorage(images: ImageUsage) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_system_status_storage_images),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ImageUsageRow(
            stringResource(R.string.settings_system_status_storage_images_total),
            images.count,
            images.bytes
        )
        listOf(
            R.string.settings_system_status_storage_images_activity to images.byKind.activity,
            R.string.settings_system_status_storage_images_note to images.byKind.note,
            R.string.settings_system_status_storage_images_contact to images.byKind.contact
        ).forEach { (label, usage) ->
            ImageUsageRow(stringResource(label), usage.count, usage.bytes)
        }
    }
}

@Composable
private fun ImageUsageRow(label: String, count: Long, bytes: Long) {
    DetailRow(label, "$count · ${formatFileSize(bytes)}")
}

@Composable
private fun StorageDirectories(storage: SystemStatusStorage) {
    val approx = stringResource(R.string.settings_system_status_storage_approx)
    Text(
        text = stringResource(R.string.settings_system_status_storage_directories),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    storage.directories.forEach { directory ->
        val size = buildString {
            append(formatFileSize(directory.bytes))
            if (directory.truncated) {
                append(' ')
                append(approx)
            }
        }
        val files = pluralStringResource(
            R.plurals.settings_system_status_storage_file_count,
            directory.fileCount,
            directory.fileCount
        )
        Text(
            text = "${directory.path} · $size · $files",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ConfigurationSection(status: SystemStatusResponse) {
    val validation = status.config.validation
    val features = status.config.features
    StatusSection(
        title = stringResource(R.string.settings_system_status_config_title),
        tag = "config"
    ) {
        Text(
            text = stringResource(R.string.settings_system_status_config_validation_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (validation.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_system_status_config_validation_pass),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        } else {
            validation.forEach { entry ->
                Text(
                    text = "${entry.field}: ${entry.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (features.isNotEmpty()) {
            Text(
                text = stringResource(R.string.settings_system_status_config_features),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            features.forEach { (key, enabled) ->
                DetailRow(
                    featureLabel(key),
                    stringResource(
                        if (enabled) {
                            R.string.settings_system_status_feature_on
                        } else {
                            R.string.settings_system_status_feature_off
                        }
                    )
                )
            }
        }
    }
}

@Composable
private fun UpdateSection(update: SystemStatusUpdate) {
    val latest = update.latest
    if (!update.enabled || latest.isNullOrBlank()) return
    val checkedAt = formatInstant(update.checkedAt)
    StatusSection(
        title = stringResource(R.string.settings_system_status_update_title),
        tag = "update"
    ) {
        if (update.updateAvailable == true) {
            Text(
                text = stringResource(R.string.settings_system_status_update_available, latest),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Text(
                text = stringResource(R.string.settings_system_status_update_up_to_date),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        update.current?.takeIf { it.isNotBlank() }?.let { current ->
            DetailRow(
                stringResource(R.string.settings_system_status_update_current),
                current
            )
        }
        DetailRow(
            stringResource(R.string.settings_system_status_update_latest),
            latest
        )
        if (checkedAt.isNotBlank()) {
            DetailRow(
                stringResource(R.string.settings_system_status_update_checked_at),
                checkedAt
            )
        }
    }
}

@Composable
private fun statusLabel(status: String): String = when (status) {
    STATUS_HEALTHY -> stringResource(R.string.settings_system_status_status_healthy)
    STATUS_DEGRADED -> stringResource(R.string.settings_system_status_status_degraded)
    STATUS_UNHEALTHY -> stringResource(R.string.settings_system_status_status_unhealthy)
    STATUS_OK -> stringResource(R.string.settings_system_status_status_ok)
    STATUS_NOT_CONFIGURED -> stringResource(R.string.settings_system_status_status_not_configured)
    else -> status.orDash()
}

@Composable
private fun featureLabel(key: String): String = when (key) {
    "carddav" -> stringResource(R.string.settings_system_status_features_carddav)

    "caldav" -> stringResource(R.string.settings_system_status_features_caldav)

    "oidc" -> stringResource(R.string.settings_system_status_features_oidc)

    "email" -> stringResource(R.string.settings_system_status_features_email)

    "metrics" -> stringResource(R.string.settings_system_status_features_metrics)

    "db_integrity_check" -> stringResource(
        R.string.settings_system_status_features_db_integrity_check
    )

    "db_restore_drill" -> stringResource(
        R.string.settings_system_status_features_db_restore_drill
    )

    else -> key
}

/** Web's `dash`: a value the server sent empty (a failed read) is shown as such. */
private fun String.orDash() = ifBlank { "—" }

/** A whole percentage, written as the app's language writes it. */
@Composable
private fun formatPercent(percent: Int): String = NumberFormat
    .getPercentInstance(LocalConfiguration.current.locales[0])
    .format(percent / PERCENT)

/** A negative growth delta reads as a negative size, not as zero. */
private fun signedFileSize(bytes: Long): String =
    if (bytes < 0) "-${formatFileSize(-bytes)}" else formatFileSize(bytes)

/** Web's `formatUptime`: "1d 1h 1m 1s", keeping the elapsed larger units zero-filled. */
internal fun formatUptime(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0)
    val days = safe / 86_400
    val hours = (safe % 86_400) / 3_600
    val minutes = (safe % 3_600) / 60
    val secs = safe % 60
    val parts = mutableListOf<String>()
    if (days > 0) parts += "${days}d"
    if (hours > 0 || days > 0) parts += "${hours}h"
    if (minutes > 0 || days > 0) parts += "${minutes}m"
    parts += "${secs}s"
    return parts.joinToString(" ")
}
