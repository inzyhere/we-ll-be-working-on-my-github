package com.inzyhere.universalvideoextractor

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Shared local-time start selector for every Mobster download entry point.
 * null means immediate execution; a positive value is an absolute local-time
 * instant persisted with the WorkManager request for reliable re-queueing.
 */
@Composable
fun DownloadScheduleSelector(
    scheduledAtMillis: Long?,
    onScheduleChanged: (Long?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    fun chooseDateAndTime() {
        val now = Calendar.getInstance()
        DatePickerDialog(
            context,
            { _, year, month, day ->
                val chosen = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, day)
                }
                val defaultTime = Calendar.getInstance()
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        chosen.set(Calendar.HOUR_OF_DAY, hour)
                        chosen.set(Calendar.MINUTE, minute)
                        chosen.set(Calendar.SECOND, 0)
                        chosen.set(Calendar.MILLISECOND, 0)
                        val timestamp = chosen.timeInMillis
                        if (timestamp <= System.currentTimeMillis()) {
                            Toast.makeText(context, "Choose a future time", Toast.LENGTH_SHORT).show()
                        } else {
                            onScheduleChanged(timestamp)
                        }
                    },
                    defaultTime.get(Calendar.HOUR_OF_DAY),
                    defaultTime.get(Calendar.MINUTE),
                    DateFormat.is24HourFormat(context)
                ).show()
            },
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH),
            now.get(Calendar.DAY_OF_MONTH)
        ).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Download start", style = MaterialTheme.typography.titleSmall)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = scheduledAtMillis == null,
                onClick = { onScheduleChanged(null) },
                label = { Text("Start now") }
            )
            FilterChip(
                selected = false,
                onClick = { onScheduleChanged(System.currentTimeMillis() + 60L * 60L * 1000L) },
                label = { Text("In 1 hour") }
            )
            FilterChip(
                selected = false,
                onClick = { onScheduleChanged(System.currentTimeMillis() + 6L * 60L * 60L * 1000L) },
                label = { Text("In 6 hours") }
            )
            FilterChip(
                selected = false,
                onClick = { chooseDateAndTime() },
                label = { Text("Choose date & time") }
            )
        }
        Text(
            scheduledAtMillis?.let {
                "Scheduled · " + SimpleDateFormat("EEE, d MMM · h:mm a", Locale.getDefault()).format(Date(it))
            } ?: "Starts as soon as Android permits the download",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "Background execution may be deferred by Android for network and battery limits.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
