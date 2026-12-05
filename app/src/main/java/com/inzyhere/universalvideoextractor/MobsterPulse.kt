package com.inzyhere.universalvideoextractor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.Timestamp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

private data class PulseChoice(val code: String, val label: String, val mark: String)

private val pulseChoices = listOf(
    PulseChoice("excited", "Excited", "🔥"),
    PulseChoice("amused", "Funny", "😂"),
    PulseChoice("surprised", "Whoa", "😮"),
    PulseChoice("curious", "Curious", "👀"),
    PulseChoice("confused", "Confused", "🤔"),
    PulseChoice("appreciative", "Appreciate", "🙌"),
    PulseChoice("disagreeing", "Disagree", "✋"),
    PulseChoice("frustrated", "Frustrated", "🤦")
)

private fun pulseChoice(code: String): PulseChoice =
    pulseChoices.firstOrNull { it.code == code } ?: PulseChoice(code, code, "•")

/**
 * Shared audience energy layer for eligible live streams being watched inside Mobster.
 *
 * Aggregate moment documents are read through Firestore's realtime listener;
 * individual participation documents remain server-only. Mount only when the
 * player is displaying a live stream with a stable Mobster stream ID.
 */
@Composable
fun MobsterPulseOverlay(
    streamId: String,
    provider: String,
    providerStreamId: String,
    modifier: Modifier = Modifier
) {
    var moments by remember(streamId) { mutableStateOf(emptyList<MobsterPulseMoment>()) }
    var clockNowMillis by remember(streamId) { mutableStateOf(System.currentTimeMillis()) }
    val visibleMoments = moments.filter { moment ->
        val expiryMillis = runCatching { moment.expiresAt?.let { Instant.parse(it).toEpochMilli() } }.getOrNull()
        expiryMillis != null && expiryMillis > clockNowMillis
    }
    var startPickerVisible by remember(streamId) { mutableStateOf(false) }
    var joinPickerMomentId by remember(streamId) { mutableStateOf<String?>(null) }
    var joinedMomentIds by remember(streamId) { mutableStateOf(emptySet<String>()) }
    var busy by remember(streamId) { mutableStateOf(false) }
    var feedback by remember(streamId) { mutableStateOf<String?>(null) }
    var viewerUid by remember { mutableStateOf(FirebaseAuth.getInstance().currentUser?.uid) }
    val signedIn = viewerUid != null
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        val auth = FirebaseAuth.getInstance()
        val listener = FirebaseAuth.AuthStateListener { viewerUid = it.currentUser?.uid }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    LaunchedEffect(streamId) {
        while (true) {
            clockNowMillis = System.currentTimeMillis()
            delay(1_000)
        }
    }
    LaunchedEffect(streamId, viewerUid) {
        // Participation belongs to an account, not merely to a signed-in session.
        // Clear the previous viewer before restoring the newly active account.
        joinedMomentIds = emptySet()
        if (viewerUid != null) {
            // Local Compose state is lost when the player is recreated. Restore
            // only this viewer's active participation so Leave remains available.
            // A transient startup/network failure should not permanently remove
            // the withdrawal control for this player session.
            var retryDelayMillis = 5_000L
            repeat(4) { attempt ->
                val restored = runCatching { MobsterApi.activePulseParticipation(streamId) }
                if (restored.isSuccess) {
                    joinedMomentIds = joinedMomentIds + restored.getOrDefault(emptySet())
                    return@LaunchedEffect
                }
                if (attempt < 3) {
                    delay(retryDelayMillis)
                    retryDelayMillis = (retryDelayMillis * 2).coerceAtMost(30_000L)
                }
            }
        }
    }
    val audienceSize = visibleMoments.sumOf { it.participantCount }.coerceIn(0, 40)
    val energyAlpha by animateFloatAsState(
        targetValue = if (audienceSize == 0) 0f else (0.035f + audienceSize / 40f * 0.105f),
        animationSpec = tween(durationMillis = 700),
        label = "pulseAudienceEnergy"
    )
    val dominantExpression = visibleMoments.flatMap { it.expressionCounts.entries }
        .groupBy { it.key }
        .mapValues { (_, entries) -> entries.sumOf { it.value } }
        .maxByOrNull { it.value }?.key
    val energyColor = when (dominantExpression) {
        "excited" -> Color(0xFFFF765E)
        "amused" -> Color(0xFFFFD166)
        "surprised" -> Color(0xFF70C7FF)
        "curious" -> Color(0xFFB39DDB)
        "confused" -> Color(0xFF9FA8DA)
        "appreciative" -> Color(0xFF71D6B1)
        "disagreeing" -> Color(0xFF90A4AE)
        "frustrated" -> Color(0xFFFF9A76)
        else -> MaterialTheme.colorScheme.primary
    }

    DisposableEffect(streamId, signedIn) {
        if (!signedIn) {
            onDispose { }
        } else {
        val registration = FirebaseFirestore.getInstance()
            .collection("livePulseMoments")
            .whereEqualTo("streamId", streamId)
            .whereEqualTo("status", "active")
            .whereGreaterThan("expiresAt", Timestamp.now())
            .orderBy("expiresAt", Query.Direction.ASCENDING)
            .limit(8)
            .addSnapshotListener { snapshot, error ->
                if (error == null && snapshot != null) {
                    moments = snapshot.documents.mapNotNull { document ->
                        val counts = document.get("expressionCounts") as? Map<*, *> ?: emptyMap<Any, Any>()
                        val parsedCounts = counts.entries.mapNotNull entryMap@ { entry ->
                            val key = entry.key as? String ?: return@entryMap null
                            val count = (entry.value as? Number)?.toInt() ?: return@entryMap null
                            key to count.coerceAtLeast(0)
                        }.toMap()
                        MobsterPulseMoment(
                            momentId = document.id,
                            streamId = document.getString("streamId").orEmpty(),
                            expressionCounts = parsedCounts,
                            participantCount = (document.getLong("participantCount") ?: 0L).toInt().coerceAtLeast(0),
                            expiresAt = document.getTimestamp("expiresAt")?.toDate()?.toInstant()?.toString(),
                            audienceVisible = document.getBoolean("audienceVisible") == true
                        )
                    }
                } else if (error != null) {
                    // Never keep displaying audience energy from a listener that
                    // has lost its realtime subscription.
                    moments = emptyList()
                }
            }
        onDispose { registration.remove() }
        }
    }

    if (!signedIn) return

    fun sendExpression(expression: String, momentId: String? = null) {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                if (momentId == null) {
                    val created = MobsterApi.startPulse(streamId, provider, providerStreamId, expression)
                    joinedMomentIds = joinedMomentIds + created.momentId
                    startPickerVisible = false
                } else {
                    MobsterApi.joinPulse(streamId, momentId, provider, providerStreamId, expression)
                    joinedMomentIds = joinedMomentIds + momentId
                    joinPickerMomentId = null
                }
            } catch (error: Exception) {
                feedback = error.message?.take(90) ?: "Pulse couldn't be sent."
            } finally {
                busy = false
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Peripheral audience-energy field: the crowd is felt around the frame,
        // while the central action, faces and captions remain unobstructed.
        if (energyAlpha > 0f) {
            Canvas(Modifier.fillMaxSize()) {
                val baseRadius = size.height * 0.30f
                for (layer in 0..2) {
                    val radius = baseRadius + layer * 24.dp.toPx()
                    val alpha = energyAlpha * (0.52f - layer * 0.12f)
                    drawCircle(
                        color = energyColor.copy(alpha = alpha),
                        radius = radius,
                        center = Offset(-size.width * 0.13f, size.height * 0.52f),
                        style = Stroke(width = (2.5f - layer * 0.45f).dp.toPx())
                    )
                    drawCircle(
                        color = energyColor.copy(alpha = alpha),
                        radius = radius,
                        center = Offset(size.width * 1.13f, size.height * 0.52f),
                        style = Stroke(width = (2.5f - layer * 0.45f).dp.toPx())
                    )
                }
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 62.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            visibleMoments.take(4).forEach { moment ->
                val expressions = moment.expressionCounts.entries
                    .filter { it.value > 0 }
                    .sortedByDescending { it.value }
                    .take(4)
                Surface(
                    modifier = Modifier
                        .sizeIn(maxWidth = 300.dp)
                        .clickable { joinPickerMomentId = if (joinPickerMomentId == moment.momentId) null else moment.momentId },
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 5.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        if (moment.audienceVisible) {
                            expressions.forEach { entry ->
                                val choice = pulseChoice(entry.key)
                                Text("${choice.mark} ${entry.value}", style = MaterialTheme.typography.labelLarge)
                            }
                            Text(
                                "${moment.participantCount} in this moment",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                "Add to this moment",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                if (joinPickerMomentId == moment.momentId) {
                    PulseExpressionPicker(
                        busy = busy,
                        onChoose = { sendExpression(it, moment.momentId) },
                        onLeave = if (moment.momentId in joinedMomentIds) {
                            {
                                scope.launch {
                                    busy = true
                                    try {
                                        MobsterApi.leavePulse(streamId, moment.momentId)
                                        joinedMomentIds = joinedMomentIds - moment.momentId
                                        joinPickerMomentId = null
                                    } catch (error: Exception) {
                                        feedback = error.message?.take(90) ?: "Couldn't leave this Pulse."
                                    } finally { busy = false }
                                }
                            }
                        } else null
                    )
                }
            }

            if (startPickerVisible) {
                PulseExpressionPicker(busy = busy, onChoose = { sendExpression(it) })
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    modifier = Modifier.clickable(enabled = !busy) { startPickerVisible = !startPickerVisible },
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.94f),
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 6.dp
                ) {
                    Text(
                        if (busy) "Sending…" else "⚡ Pulse",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                feedback?.let {
                    Surface(color = Color.Black.copy(alpha = 0.72f), shape = RoundedCornerShape(14.dp)) {
                        Text(it, modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseExpressionPicker(
    busy: Boolean,
    onChoose: (String) -> Unit,
    onLeave: (() -> Unit)? = null
) {
    var showMoreFeelings by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 7.dp
    ) {
        Column(modifier = Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("Add your expression", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pulseChoices.take(4).forEach { choice ->
                    PulseChoiceChip(choice, busy, onChoose)
                }
            }
            if (showMoreFeelings) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pulseChoices.drop(4).forEach { choice ->
                        PulseChoiceChip(choice, busy, onChoose)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { showMoreFeelings = !showMoreFeelings }, enabled = !busy) {
                    Text(if (showMoreFeelings) "Fewer feelings" else "More feelings")
                }
                if (onLeave != null) {
                    TextButton(onClick = onLeave, enabled = !busy) {
                        Text("Leave moment", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseChoiceChip(
    choice: PulseChoice,
    busy: Boolean,
    onChoose: (String) -> Unit
) {
    Surface(
        modifier = Modifier.clickable(enabled = !busy) { onChoose(choice.code) },
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(choice.mark, style = MaterialTheme.typography.titleMedium)
            Text(choice.label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
