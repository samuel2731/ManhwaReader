package com.manhwareader

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private const val HOW_TO_CONNECT =
    "Use the same Wi-Fi, or one phone's hotspot, or use Direct connection below, which needs no Wi-Fi network at all. " +
        "No internet or mobile data is used."

private fun seriesBytes(s: Series): Long = s.chapters.sumOf { it.sizeBytes }

// ======================================================================= SEND

/** Pick one or more manhwa, then pick the phone to send them to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendScreen(vm: AppViewModel, share: ShareViewModel) {
    val view = LocalView.current
    var step by remember { mutableStateOf(0) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var manual by remember { mutableStateOf("") }
    val status = share.send

    // Manhwa where only some chapters are ticked. A manhwa that isn't listed here is sent whole.
    var partial by remember { mutableStateOf(mapOf<String, Set<Uri>>()) }
    var pickFor by remember { mutableStateOf<Series?>(null) }

    fun effective(s: Series): Series =
        partial[s.name]?.let { ids -> s.copy(chapters = s.chapters.filter { it.uri in ids }) } ?: s

    val chosen = vm.series.filter { it.name in picked }.map { effective(it) }.filter { it.chapters.isNotEmpty() }
    val totalBytes = chosen.sumOf { seriesBytes(it) }
    val busy = status is SendStatus.Connecting ||
        status is SendStatus.WaitingAccept ||
        status is SendStatus.Sending
    val allPicked = vm.series.isNotEmpty() && picked.size == vm.series.size

    pickFor?.let { target ->
        ChapterPickDialog(
            series = target,
            initial = partial[target.name] ?: target.chapters.map { it.uri }.toSet(),
            onDone = { ids ->
                partial = if (ids.size == target.chapters.size) partial - target.name
                else partial + (target.name to ids)
                picked = if (ids.isEmpty()) picked - target.name else picked + target.name
                pickFor = null
            },
            onCancel = { pickFor = null },
        )
    }

    fun leave() {
        share.stopSending()
        vm.closeShare()
    }

    fun back() {
        when {
            busy -> share.cancelSend()
            step == 1 -> {
                share.stopSending()
                step = 0
            }
            else -> leave()
        }
    }

    BackHandler { back() }

    // Keep the screen on while sending, and stop everything when this screen goes away.
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            share.stopSending()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Send manhwa") },
                navigationIcon = { TextButton(onClick = { back() }) { Text("Back") } },
            )
        },
    ) { padding ->
        if (step == 0) {
            Column(Modifier.padding(padding).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Tick the manhwa you want to send",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        picked = if (allPicked) emptySet() else vm.series.map { it.name }.toSet()
                    }) { Text(if (allPicked) "Clear" else "Select all") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(vm.series, key = { it.name }) { s ->
                        val on = s.name in picked
                        val part = effective(s)
                        val info = listOfNotNull(
                            if (part.chapters.size == s.chapters.size) "${s.chapters.size} chapters"
                            else "${part.chapters.size} of ${s.chapters.size} chapters",
                            formatSize(seriesBytes(part)).ifEmpty { null },
                        ).joinToString(" · ")
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { picked = if (on) picked - s.name else picked + s.name }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = on,
                                onCheckedChange = { picked = if (it) picked + s.name else picked - s.name },
                            )
                            CoverImage(
                                s,
                                vm.engine,
                                Modifier.width(44.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    info,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { pickFor = s }) { Text("Chapters") }
                        }
                    }
                }
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = {
                            step = 1
                            share.startLooking()
                        },
                        enabled = picked.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(16.dp),
                    ) {
                        val size = formatSize(totalBytes)
                        Text(
                            if (picked.isEmpty()) "Pick at least one manhwa"
                            else if (size.isEmpty()) "Next: choose a phone"
                            else "Next: choose a phone ($size)"
                        )
                    }
                }
            }
        } else {
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                when (status) {
                    is SendStatus.Connecting -> StatusBlock("Connecting to ${status.name}…", null) {
                        OutlinedButton(onClick = { share.cancelSend() }) { Text("Cancel") }
                    }
                    is SendStatus.WaitingAccept -> StatusBlock(
                        "Waiting for ${status.name} to press Accept…",
                        null,
                    ) {
                        OutlinedButton(onClick = { share.cancelSend() }) { Text("Cancel") }
                    }
                    is SendStatus.Sending -> {
                        val frac = if (status.total > 0) (status.sent.toFloat() / status.total).coerceIn(0f, 1f) else 0f
                        StatusBlock("Sending to ${status.name}…", frac) {
                            Text(
                                "${formatSize(status.sent).ifEmpty { "0 KB" }} of ${formatSize(status.total)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(onClick = { share.cancelSend() }) { Text("Cancel") }
                        }
                    }
                    is SendStatus.Done -> {
                        Text("Sent to ${status.name} ✓", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { leave() }) { Text("Done") }
                    }
                    is SendStatus.Declined -> {
                        Text("${status.name} declined.", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { share.startLooking() }) { Text("Try again") }
                    }
                    is SendStatus.Failed -> {
                        Text(status.message, style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { share.startLooking() }) { Text("Try again") }
                    }
                    else -> {
                        Text(
                            "Sending ${chosen.size} manhwa" +
                                (formatSize(totalBytes).ifEmpty { null }?.let { " ($it)" } ?: ""),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "On the other phone, open NUX READER and tap Receive.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            HOW_TO_CONNECT,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(20.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (share.peers.isEmpty()) "Looking for phones…" else "Tap a phone to send:",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        share.peers.forEach { p ->
                            Button(
                                onClick = { share.sendTo(p, chosen) },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            ) { Text("Send to ${p.name}") }
                        }
                        Spacer(Modifier.height(24.dp))
                        DirectSendSection(share, chosen)
                        Spacer(Modifier.height(24.dp))
                        Text(
                            "Phone doesn't show up? Type the address shown on its Receive screen:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = manual,
                            onValueChange = { manual = it },
                            singleLine = true,
                            label = { Text("Address, e.g. 192.168.1.5") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { share.sendManual(manual, chosen) },
                            enabled = manual.isNotBlank(),
                        ) { Text("Send to this address") }
                    }
                }
            }
        }
    }
}

/** A message, an optional progress bar, and whatever buttons go underneath. */
@Composable
private fun StatusBlock(title: String, progress: Float?, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(12.dp))
    if (progress == null) {
        CircularProgressIndicator()
    } else {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(12.dp))
    content()
}

// ===================================================================== RECEIVE

/** Waits for another phone. When it offers manhwa, you press Accept to collect them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiveScreen(vm: AppViewModel, share: ShareViewModel) {
    val view = LocalView.current
    val status = share.recv
    val offer = share.incoming

    fun leave() {
        share.stopReceiving()
        vm.closeShare()
    }

    BackHandler { leave() }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        share.startReceiving()
        onDispose {
            view.keepScreenOn = false
            share.stopReceiving()
        }
    }

    // New manhwa arrived: show them in the library.
    LaunchedEffect(status) {
        if (status is RecvStatus.Finished || status is RecvStatus.Failed) vm.rescan()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Receive manhwa") },
                navigationIcon = { TextButton(onClick = { leave() }) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (status) {
                is RecvStatus.Waiting -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(20.dp))
                    Text("Ready to receive", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This phone shows up as \"${status.name}\".\n" +
                            "On the other phone: open NUX READER, tap Send, tick the manhwa and choose this phone.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        HOW_TO_CONNECT,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (status.addresses.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        val port = if (status.port == Share.PORT) "" else ":${status.port}"
                        Text(
                            "If this phone doesn't appear on their screen, they can type this address: " +
                                status.addresses.joinToString(" or ") { it + port },
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(28.dp))
                    DirectHostSection(share)
                }
                is RecvStatus.Receiving -> {
                    Text("Receiving from ${status.sender}…", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(16.dp))
                    if (status.total > 0) {
                        val frac = (status.done.toFloat() / status.total).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${formatSize(status.done).ifEmpty { "0 KB" }} of ${formatSize(status.total)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Keep this screen open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is RecvStatus.Finished -> {
                    Text("Received ✓", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        status.manhwa.joinToString(", ") + "\n${status.files} files saved to your library.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { leave() }) { Text("Open my library") }
                }
                is RecvStatus.Failed -> {
                    Text(
                        status.message,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { leave() }) { Text("Back") }
                }
                is RecvStatus.Idle -> CircularProgressIndicator()
            }
        }
    }

    if (offer != null) {
        val size = formatSize(offer.totalBytes)
        AlertDialog(
            onDismissRequest = {},
            title = { Text("${offer.sender} wants to send you manhwa") },
            text = {
                Column {
                    offer.manhwa.take(8).forEach { Text("• $it", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (offer.manhwa.size > 8) Text("• and ${offer.manhwa.size - 8} more")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${offer.fileCount} files" + if (size.isEmpty()) "" else " · $size",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    share.spaceWarning?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { Button(onClick = { share.answer(true) }) { Text("Accept") } },
            dismissButton = { TextButton(onClick = { share.answer(false) }) { Text("Decline") } },
        )
    }
}


/** Receiving phone: start a private network so the other phone can join, no shared Wi-Fi needed. */
@Composable
private fun DirectHostSection(share: ShareViewModel) {
    val context = LocalContext.current
    var fast by remember { mutableStateOf(true) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) share.startDirectHost(fast) else share.directPermissionDenied()
    }

    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No shared Wi-Fi? Connect directly", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            if (share.directHosting) {
                Text(
                    "Direct connection is on" +
                        (share.directName?.let { " as \"$it\"" } ?: "") + ".\n" +
                        "On the other phone: Send, then Find phone directly, then pick this phone. " +
                        "Then tap Accept in the box that appears here.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { share.stopDirect() }) { Text("Turn off direct connection") }
            } else {
                Text(
                    "This phone makes its own private network and the other phone joins it. " +
                        "No router, hotspot or internet needed.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = fast, onCheckedChange = { fast = it })
                    Spacer(Modifier.width(10.dp))
                    Text("Fast 5 GHz (turn off if the other phone can't connect)", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    if (WifiDirect.hasPermission(context)) share.startDirectHost(fast)
                    else ask.launch(WifiDirect.permissions())
                }) { Text("Start direct connection") }
            }
            share.directNote?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Sending phone: find the hosting phone and join it. */
@Composable
private fun DirectSendSection(share: ShareViewModel, chosen: List<Series>) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) share.startDirectSearch() else share.directPermissionDenied()
    }
    val askJoin = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) share.joinDirect(chosen) else share.directPermissionDenied()
    }

    Text("No shared Wi-Fi? Connect directly", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        "On the other phone: Receive, then Start direct connection. Then tap here:",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    if (WifiDirect.canJoinAutomatically()) {
        Button(
            onClick = {
                if (WifiDirect.hasPermission(context)) share.joinDirect(chosen)
                else askJoin.launch(WifiDirect.permissions())
            },
            enabled = !share.directConnecting,
        ) { Text("Connect and send") }
        Spacer(Modifier.height(4.dp))
        Text(
            "Doesn't work? Pick the phone from a list instead:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
    }
    OutlinedButton(
        onClick = {
            if (WifiDirect.hasPermission(context)) share.startDirectSearch()
            else ask.launch(WifiDirect.permissions())
        },
        enabled = !share.directConnecting,
    ) { Text(if (share.directSearching) "Search again" else "Find phone directly") }
    share.directNote?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium)
    }
    share.directDevices.forEach { d ->
        Button(
            onClick = { share.connectDirect(d, chosen) },
            enabled = !share.directConnecting,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        ) { Text("Connect to ${d.name}") }
    }
}


/** Choose which chapters of one manhwa to send. */
@Composable
private fun ChapterPickDialog(
    series: Series,
    initial: Set<Uri>,
    onDone: (Set<Uri>) -> Unit,
    onCancel: () -> Unit,
) {
    var ticked by remember { mutableStateOf(initial) }
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    val total = series.chapters.size

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(series.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(
                    "${ticked.size} of $total chapters ticked",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row {
                    TextButton(onClick = { ticked = series.chapters.map { it.uri }.toSet() }) { Text("All") }
                    TextButton(onClick = { ticked = emptySet() }) { Text("None") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = from,
                        onValueChange = { from = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("From no.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = to,
                        onValueChange = { to = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("To no.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                TextButton(
                    enabled = from.isNotEmpty() || to.isNotEmpty(),
                    onClick = {
                        // The numbers are positions in the list below (1 is the first chapter).
                        val a = (from.toIntOrNull() ?: 1).coerceIn(1, total)
                        val b = (to.toIntOrNull() ?: total).coerceIn(1, total)
                        val lo = minOf(a, b)
                        val hi = maxOf(a, b)
                        ticked = series.chapters.subList(lo - 1, hi).map { it.uri }.toSet()
                    },
                ) { Text("Tick this range only") }
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    itemsIndexed(series.chapters, key = { _, ch -> ch.uri.toString() }) { i, ch ->
                        val on = ch.uri in ticked
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { ticked = if (on) ticked - ch.uri else ticked + ch.uri },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = on,
                                onCheckedChange = { ticked = if (it) ticked + ch.uri else ticked - ch.uri },
                            )
                            Text(
                                "${i + 1}. ${ch.title}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onDone(ticked) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
