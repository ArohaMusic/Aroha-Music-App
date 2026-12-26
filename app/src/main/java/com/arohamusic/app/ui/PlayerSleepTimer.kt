package com.arohamusic.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.arohamusic.app.domain.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class SleepUiState(val remainingSec: Long, val endOfTrack: Boolean, val deadlineEpochMs: Long)

@UnstableApi
@Composable
fun ActiveSleepBadge(vm: MusicViewModel) {
    val sleepFlow = remember(vm) { vm.features.map { it.sleepTimer }.distinctUntilChanged() }
    val sleep by sleepFlow.collectAsStateWithLifecycle(vm.features.value.sleepTimer)
    if (sleep.active) {
        val stateFlow = remember(vm) {
            vm.playback.map { SleepUiState(it.sleepRemainingMs / 1_000L, it.sleepEndOfTrack, it.sleepDeadlineEpochMs) }.distinctUntilChanged()
        }
        val state by stateFlow.collectAsStateWithLifecycle(
            SleepUiState(vm.playback.value.sleepRemainingMs / 1_000L, vm.playback.value.sleepEndOfTrack, vm.playback.value.sleepDeadlineEpochMs)
        )
        AssistChip(onClick = { vm.sleep(0) }, label = { Text(if (sleep.finishTrackId != null) "Sleep after song · Cancel" else "Sleep in ${sleepCountdownLabel(state.remainingSec * 1_000L)} · Cancel") },
            leadingIcon = { MusicIcon(Icons.Rounded.Bedtime, null, Modifier.size(16.dp)) })
    }
}

@UnstableApi
@Composable
fun PlayerSleepTimer(vm: MusicViewModel) {
    val stateFlow = remember(vm) {
        vm.playback.map { SleepUiState(it.sleepRemainingMs / 1_000L, it.sleepEndOfTrack, it.sleepDeadlineEpochMs) }.distinctUntilChanged()
    }
    val state by stateFlow.collectAsStateWithLifecycle(
        SleepUiState(vm.playback.value.sleepRemainingMs / 1_000L, vm.playback.value.sleepEndOfTrack, vm.playback.value.sleepDeadlineEpochMs)
    )
    val sleepFlow = remember(vm) { vm.features.map { it.sleepTimer }.distinctUntilChanged() }
    val sleep by sleepFlow.collectAsStateWithLifecycle(vm.features.value.sleepTimer)
    var timerDialog by remember { mutableStateOf(false) }
    val remainingTimer = if (state.deadlineEpochMs == sleep.deadlineEpochMs) state.remainingSec * 1_000L
        else (sleep.deadlineEpochMs - System.currentTimeMillis()).coerceAtLeast(0)
    val timerLabel = when {
        sleep.finishTrackId != null -> "End of song${if (state.endOfTrack && state.remainingSec > 0) " · ${sleepCountdownLabel(state.remainingSec * 1_000L)}" else ""}"
        sleep.active -> "${sleepCountdownLabel(remainingTimer)} left"
        else -> "Sleep timer"
    }
    MotionTextButton(onClick = { timerDialog = true }, modifier = Modifier.fillMaxWidth()) {
        MusicIcon(Icons.Rounded.Bedtime, null, tint = Lavender)
        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Sleep timer", color = ContentColor)
            Text(if (sleep.active) timerLabel else "Off", color = Muted, style = ArohaType.Metadata)
        }
    }
    if(timerDialog) AlertDialog(onDismissRequest = { timerDialog = false }, title = { Text("Sleep timer") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (sleep.active) Text(timerLabel, color = Lavender, fontWeight = FontWeight.SemiBold)
            Text("Music pauses when the timer ends, even if you leave the app.", color = Muted, style = ArohaType.Metadata)
            listOf(5, 15, 30, 45, 60).forEach { minutes -> MotionTextButton(onClick = { vm.sleep(minutes); timerDialog = false }) { Text("$minutes minutes") } }
            MotionTextButton(onClick = { vm.sleepAtEndOfTrack(); timerDialog = false }) { Text("At the end of this song") }
            if (sleep.active) MotionTextButton(onClick = { vm.sleep(0); timerDialog = false }) { Text("Cancel timer") }
        }
    }, confirmButton = { MotionTextButton(onClick = { timerDialog = false }) { Text("Done") } })
}
