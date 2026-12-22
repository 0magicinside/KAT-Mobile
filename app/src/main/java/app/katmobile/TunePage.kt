package app.katmobile

import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.*

@Composable private fun TuneMeter(sample: TuneSample, best: Double?, initial: Double?) {
    val ink = if (sample.usable) Green else MaterialTheme.colorScheme.error
    Text(if (sample.clipped) "CLIPPED" else "${sample.level.labDb()} dBFS", fontFamily = MeterFont,
        color = ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    LinearProgressIndicator(progress = { ((sample.level + 80) / 80).toFloat().coerceIn(0f, 1f) },
        color = ink, trackColor = ink.copy(alpha = .15f), modifier = Modifier.fillMaxWidth().height(8.dp))
    Text("Nearby ${sample.floor.labDb()} dBFS · Margin ${sample.margin.labDb()} dB", color = Dim, fontSize = 13.sp)
    if (!sample.safe) Text("Reduce gain or increase distance", color = ink)
    else if (!sample.usable) Text("No clear signal", color = Dim)
    if (best != null && initial != null) {
        Text("Best   ${best.labDb()} dBFS", fontFamily = MeterFont, color = Cyan)
        if (sample.usable) {
            val diff = sample.level - initial
            Text("${if (diff > 0) "+" else ""}${diff.labDb()} dB from start · ${(best - sample.level).labDb()} dB below best", fontSize = 13.sp)
        }
    }
}

@Composable internal fun TunePage(back: () -> Unit, startRx: (UsbDevice) -> Unit) {
    val context = LocalContext.current
    val usb = remember { context.getSystemService(UsbManager::class.java) }
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val prefs = remember { context.getSharedPreferences("fine_controls", 0) }
    var plan by remember { mutableStateOf(runCatching {
        StateFormat.gson.fromJson(prefs.getString("plan", ""), SweepPlan::class.java)?.takeIf { it.valid() }
    }.getOrNull() ?: SweepPlan()) }
    var managerOpen by remember { mutableStateOf(false) }
    var live by rememberSaveable { mutableStateOf(prefs.getBoolean("fixed", false)) }
    var frequency by rememberSaveable { mutableStateOf(prefs.getString("mhz", null) ?: Hub.settings.value.frequency.labMHz()) }
    val hz = remember(frequency) { runCatching { labBands(frequency).single() }.getOrNull() }
    var mode by rememberSaveable { mutableStateOf(SignalMode.entries.find { it.name == prefs.getString("mode", null) } ?: SignalMode.AUTO) }
    var targetProtocol by rememberSaveable { mutableStateOf(prefs.getString("protocol", null)) }
    var allProtocols by rememberSaveable { mutableStateOf(prefs.getBoolean("all", false)) }
    val useProtocols = allProtocols || targetProtocol != null
    var includeAmp by rememberSaveable { mutableStateOf(prefs.getBoolean("amp", false)) }
    var sound by rememberSaveable { mutableStateOf(prefs.getBoolean("sound", false)) }
    var decision by remember { mutableStateOf(false) }
    var lock by remember { mutableStateOf(LabGain(prefs.getInt("lna", Hub.settings.value.lna), prefs.getInt("vga", Hub.settings.value.vga), prefs.getBoolean("fixedAmp",false))) }
    var task by remember { mutableStateOf<Job?>(null) }
    val busy = task != null
    val automatic = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    val segment = remember { java.util.concurrent.atomic.AtomicInteger() }
    var sessionBest by remember { mutableStateOf<FinePoint?>(null) }
    var leaders by remember { mutableStateOf(emptyList<FinePoint>()) }
    var strongest by remember { mutableStateOf<FinePoint?>(null) }
    var loadingProfile by remember { mutableStateOf(false) }
    var loadingSession by remember { mutableStateOf(false) }
    var profileReady by remember { mutableStateOf(false) }
    val history = remember { FineHistory(context) }
    var trend by remember { mutableStateOf(emptyList<FinePoint>()) }
    var spectrum by remember { mutableStateOf<IntArray?>(null) }
    var picked by remember { mutableStateOf<FinePoint?>(null) }
    var mark by remember { mutableStateOf<FinePoint?>(null) }
    var session by remember { mutableLongStateOf(0L) }
    DisposableEffect(history) { onDispose { history.flush() } }
    LaunchedEffect(busy) {
        // `task`, not the captured `busy`: Android stops recomposing in the background, so a
        // captured flag kept this loop writing after the run had ended.
        while (isActive && task != null) { delay(3000); history.flush() }
    }
    var progress by remember { mutableStateOf<TuneProgress?>(null) }
    var trials by remember { mutableStateOf(emptyList<TuneTrial>()) }
    var best by remember { mutableStateOf<Double?>(null) }
    var initial by remember { mutableStateOf<Double?>(null) }
    var last by remember { mutableStateOf<TuneSample?>(null) }
    var message by remember { mutableStateOf("") }
    var save by remember { mutableStateOf(false) }
    var apply by remember { mutableStateOf(false) }
    var confirmRx by remember { mutableStateOf<FinePoint?>(null) }
    var name by remember { mutableStateOf("") }
    var previous by remember { mutableStateOf<TuneTrial?>(null) }
    val recent = trials.filter { it.valid }.maxByOrNull { it.score }
    val winner = sessionBest?.trial() ?: recent ?: previous
    val chosen = picked?.gain ?: if (live) lock.takeIf { profileReady || (last?.usable == true && best != null) } else winner?.gain
    val view = LocalView.current
    if (busy) DisposableEffect(view) {
        val old = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = old }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        task?.cancel()
        // Save before the vault seals `rf_lab` (this can run before AppLock.lock); when the lock
        // came first, FineHistory.flush() skips the write.
        history.flush()
    }
    fun reset() {
        sessionBest = null; leaders = emptyList(); strongest = null
        profileReady = false; decision = false
        trend = emptyList(); spectrum = null; picked = null; mark = null
        previous = null; last = null; best = null; initial = null; progress = null; message = ""; trials = emptyList()
    }
    LaunchedEffect(live, frequency, mode, targetProtocol, allProtocols, includeAmp, sound, plan, busy, if (busy) null else lock) {
        if (!busy && !AppLock.locked) prefs.edit().apply {
            if (hz != null) putString("mhz", frequency)
            putBoolean("fixed", live).putString("mode", mode.name)
            putString("protocol", targetProtocol).putBoolean("all", allProtocols)
            putBoolean("amp", includeAmp).putBoolean("sound", sound)
            putInt("lna", lock.lna).putInt("vga", lock.vga).putBoolean("fixedAmp", lock.amp)
            putString("plan", StateFormat.gson.toJson(plan))
        }.apply()
    }
    if (managerOpen) GainManager(plan, { managerOpen = false }) {
        plan = it
        managerOpen = false
        reset()
    }
    fun device(): UsbDevice? {
        val d = HackRfUsb.devices(usb).singleOrNull()
        if (d == null) { message = "Connect one HackRF via USB OTG"; return null }
        if (!usb.hasPermission(d)) {
            usb.requestPermission(d, PendingIntent.getBroadcast(context, 17,
                Intent("app.katmobile.LAB_USB").setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            message = "Allow USB access and try again"
            return null
        }
        return d
    }
    val tone = remember(sound) {
        if (sound) runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 35) }.getOrNull() else null
    }
    DisposableEffect(tone) { onDispose { tone?.release() } }
    LaunchedEffect(busy, live, sound, last?.usable, progress?.burst, progress?.text == "Waiting for signal") {
        if (busy && sound && live && last?.usable == true && progress?.burst == false && progress?.text != "Waiting for signal") {
            while (isActive && task != null) {
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 65)
                delay((140 - (last?.level ?: -80.0) * 12).toLong().coerceIn(150, 1150))
            }
        }
    }
    fun start() {
        // The live state, not `busy` (computed at composition): two taps in one frame would
        // otherwise both start a run, and the second's cleanup would orphan the first.
        if (task != null) return
        val target = hz ?: return
        val d = device() ?: return
        reset()
        automatic.set(!live)
        session = System.currentTimeMillis()
        task = scope.launch {
            try {
                scroll.scrollTo(0)
                message = ""
                TuneEngine.run(usb, d, target, if (useProtocols) SignalMode.BURST else mode, lock, useProtocols, targetProtocol, plan, includeAmp, automatic, segment) { event ->
                    launch(Dispatchers.Main.immediate) update@ {
                        if (task == null) return@update
                        if (event.automatic == live || event.segment != segment.get()) return@update
                        spectrum = event.spectrum
                        if (live) lock = event.gain
                        val fresh = event.count > (progress?.count ?: 0)
                        progress = event
                        previous = event.previous
                        trials = event.trials
                        val sample = event.sample
                        if (sample != null && fresh) {
                            last = sample
                            val measured = event.trials.firstOrNull { it.measuredAt == event.measuredAt }
                            val point = FinePoint(event.measuredAt, session, target, event.gain, sample,
                                event.burst, event.automatic, trace = event.spectrum.packTrace(), protocol = event.protocol, spread = measured?.range)
                            val scored = measured?.takeIf { it.valid }
                            if (scored != null) {
                                val trialPoint = point.copy(sample = scored.sample, recommended = true, resultType = "RECENT")
                                leaders = rankedFinePoints(leaders + trialPoint)
                                sessionBest = leaders.first().copy(resultType = "SESSION BEST")
                            }
                            val prior = trend.lastOrNull()
                            trend = (trend + point).takeLast(60)
                            if (event.burst || prior?.gain != point.gain || event.count % 8 == 0 ||
                                prior.sample.clipped != sample.clipped) history.add(if (measured != null) point.copy(sample = measured.sample) else point)
                            if (live && sample.usable) {
                                if (initial == null) initial = sample.level
                                if (best == null || sample.level > best!!) strongest = point
                                best = maxOf(best ?: sample.level, sample.level)
                            }
                            if (event.burst) tone?.startTone(ToneGenerator.TONE_PROP_ACK, 180)
                        }
                    }
                }
            } catch (e: CancellationException) {
                val results = podium(leaders)
                val result = results.firstOrNull()
                if (result != null && !live) {
                    spectrum = result.bins()
                    lock = result.gain
                }
                results.asReversed().forEach(history::add)
                if (live) strongest?.let { history.add(it.copy(recommended = true, resultType = "FIXED PEAK")) }
                message = when {
                    live -> "Live paused"
                    result != null -> "Best tested · ${result.gain}"
                    trend.size == 1 -> "One reading saved · repeat to compare gain settings"
                    else -> "No reliable result yet. Keep the antenna still for a few readings."
                }
                decision = !live && result != null
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Check HackRF connection"
                last = null
                trials = emptyList()
                previous = null
            } finally { task = null; progress = null; history.flush() }
        }
    }
    fun showTop() { scope.launch { scroll.scrollTo(0) } }
    fun selectPoint(point: FinePoint) {
        decision = false
        session = point.session
        frequency = point.hz.labMHz()
        targetProtocol = protocolFamily(point.protocol)
        allProtocols = false
        picked = point
        lock = point.gain
        spectrum = point.bins()
        last = point.sample
        live = true
        trend = history.points.filter { it.session == point.session && it.time <= point.time &&
            !it.recommended && it.matchesProtocol(targetProtocol) }.take(60).asReversed()
        message = "Loaded · " + point.stamp()
        showTop()
    }
    fun beginSave() {
        name = "RF Lab $frequency MHz"
        save = true
    }
    if (decision && leaders.isNotEmpty()) FineResults(
        remember(leaders) { podium(leaders) }, picked, dismiss = { decision = false }, select = ::selectPoint,
        save = { selectPoint(it); beginSave() }, load = { loadingProfile = true },
        // Confirmed like "Use & start RX" below: this rewrites the RX settings (AMP included).
        rx = { point -> decision = false; confirmRx = point })
    if (loadingProfile) LoadFineProfile({ loadingProfile = false }) { preset ->
        val radio = preset.radio
        loadingProfile = false
        reset()
        targetProtocol = protocolFamily(preset.selection.protocol)
        allProtocols = targetProtocol == null && preset.selection.all
        mode = SignalMode.valueOf(preset.selection.rawMode)
        frequency = radio.frequency.labMHz()
        lock = LabGain(radio.lna, radio.vga, radio.amp)
        live = true
        profileReady = true
        message = "Loaded fixed gain · ${lock.summary()}"
        showTop()
    }
    if (loadingSession) LoadFineSession(history.points, { loadingSession = false }) { entries ->
        loadingSession = false
        reset()
        session = entries.first().session
        frequency = entries.first().hz.labMHz()
        leaders = rankedFinePoints(entries)
        sessionBest = leaders.firstOrNull()
        val fallback = entries.firstOrNull { it.sample.usable }
        if (leaders.isNotEmpty()) {
            trend = entries.filterNot { it.recommended }.take(60).asReversed()
            spectrum = leaders.first().bins()
            decision = true
        } else if (fallback != null) selectPoint(fallback)
        else {
            trend = entries.take(60).asReversed()
            spectrum = entries.first().bins()
            message = "No usable reading in this session"
        }
        showTop()
    }
    if (save && chosen != null && hz != null) AlertDialog(onDismissRequest = { save = false },
        title = { Text("Save RX profile") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(name, { name = it.take(60) }, label = { Text("Profile name") }, singleLine = true)
            Text("Available in Settings profiles. Includes current alerts and other portable settings.", color = Dim)
        } },
        confirmButton = { TextButton({
            saveTunedProfile(context, name, tunedSettings(Hub.settings.value, hz, chosen), look,
                FineSelection(allProtocols, targetProtocol, mode.name))
            save = false; message = "Profile saved · $name"; showTop()
        }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton({ save = false }) { Text("Cancel") } })
    if (apply && chosen != null && hz != null) AlertDialog(onDismissRequest = { apply = false },
        title = { Text("Use & start RX?") },
        text = { Text("${hz.labMHz()} MHz · $chosen\n8 MS/s · 3.5 MHz filter · AMP ${if (chosen.amp) "ON" else "OFF"} · hopping off. This updates your RX settings.") },
        confirmButton = { TextButton({
            val d = device()
            apply = false
            if (d != null) runCatching {
                check(!LabReceiver.active.get()) { "Wait for RF Lab to stop" }
                Hub.configure(tunedSettings(Hub.settings.value, hz, chosen))
                startRx(d)
            }.onFailure { message = it.message.orEmpty() }
        }) { Text("Start RX") } },
        dismissButton = { TextButton({ apply = false }) { Text("Cancel") } })
    confirmRx?.let { point ->
        AlertDialog(onDismissRequest = { confirmRx = null },
            title = { Text("Use & start RX?") },
            text = { Text("${point.hz.labMHz()} MHz · ${point.gain}\n8 MS/s · 3.5 MHz filter · AMP ${if (point.gain.amp) "ON" else "OFF"} · hopping off. This updates your RX settings.") },
            confirmButton = { TextButton({
                val d = device()
                confirmRx = null
                if (d != null) runCatching {
                    check(!LabReceiver.active.get()) { "Wait for RF Lab to stop" }
                    Hub.configure(tunedSettings(Hub.settings.value, point.hz, point.gain))
                    startRx(d)
                }.onFailure { message = it.message.orEmpty() }
            }) { Text("Start RX") } },
            dismissButton = { TextButton({ confirmRx = null }) { Text("Cancel") } })
    }
    Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("RF Fine Tune", color = Green, fontWeight = FontWeight.Bold,
                fontSize = 22.sp, modifier = Modifier.weight(1f))
            if (!busy) LabButton(back = true, click = back)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom = if (busy) 12.dp else labScrollEnd),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (message.isNotEmpty()) Text(message, color = Cyan)
            if (!busy && leaders.isNotEmpty()) {
                val peak = picked ?: sessionBest!!
                Frame(if (picked != null) "LOADED   /   ${peak.resultType ?: "READING"}" else "SESSION BEST") {
                    peak.protocol?.let { Text(it, color = Green) }
                    Text(peak.stamp(), color = Cyan)
                    Text("${peak.gain} · ${peak.sample.level.labDb()} dBFS · ${peak.sample.margin.labDb()} dB margin")
                    Text("Check that the antenna is still in the same position.", color = Dim, fontSize = 12.sp)
                    OutlinedButton({ decision = true }, Modifier.fillMaxWidth()) { Text("Review results") }
                }
            }
            if (busy || chosen != null || trend.isNotEmpty()) Frame("$frequency MHz   /   ${if (useProtocols) "PROTOCOLS" else mode.title.uppercase()}") {
                val p = progress
                if (p != null) {
                    if (!live) Text("${plan.mode} · ${plan.speed} · ${plan.ticks * 125} ms" +
                        if (plan.refine) " · Smart Sweep" else "", color = Dim, fontSize = 12.sp)
                    if (useProtocols) trend.lastOrNull()?.protocol?.let { Text("Last match · $it", color = Cyan) }
                    Text(p.text, color = Green, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("${p.count} ${if (p.count == 1) "reading" else "readings"} · ${p.changes} turns · +${(p.measuredAt - session).coerceAtLeast(0L) / 1000} s", color = Dim, fontSize = 13.sp)
                    if (!live && recent != null) Text("Recent best · " + recent.gain, color = Cyan)
                }
                if (busy) {
                    (if (live) strongest else sessionBest)?.let {
                        Text("${if (live) "Peak" else "Session best"} · ${it.gain}\n${it.protocol?.let { name -> "$name · " }.orEmpty()}${it.stamp()}", color = Cyan, fontSize = 13.sp)
                    }
                } else if (trend.isNotEmpty()) {
                    val shown = picked ?: sessionBest ?: trend.last()
                    Text(shown.stamp(), color = Cyan)
                }
                if (!busy && spectrum != null) Text("Recorded signal at selected gain", color = Dim, fontSize = 12.sp)
                if (spectrum != null || trend.isNotEmpty() || busy) FinePlots(spectrum, trend)
                (p?.gain ?: chosen)?.let { Text(if (it.amp) it.toString() else "$it · AMP OFF", color = Dim) }
                (picked?.sample ?: if (live) last else if (busy) p?.sample else winner?.sample ?: last)?.let {
                    TuneMeter(it, best, initial)
                }
                if (busy) {
                    Toggle("Auto gain", !live, true) { enabled ->
                        live = !enabled
                        automatic.set(enabled)
                        trials = emptyList(); previous = null; best = null; initial = null; last = null
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({
                            trend.lastOrNull()?.let {
                                val saved = it.copy(marked = true)
                                mark = saved
                                history.add(saved)
                                trend = trend.dropLast(1) + saved
                            }
                        }, enabled = trend.isNotEmpty()) { Text("Mark") }
                        mark?.let { ref ->
                            val current = trend.last()
                            val change = if (ref.gain != current.gain || ref.gain != p?.gain) "Gain changed" else
                                "Δ " + (current.sample.level - ref.sample.level).labDb() + " dB"
                            Text("  ${ref.sample.level.labDb()} · $change", color = Cyan, fontSize = 13.sp)
                        }
                    }
                }
                if (busy && live) {
                    OutlinedButton({ strongest = null; best = null; initial = null; last = null }, Modifier.fillMaxWidth()) { Text("Reset Best") }
                    Text("Gain locked. Stop to save or start RX.", color = Dim)
                }
                if (!busy && chosen != null) {
                    Button({ apply = true }, Modifier.fillMaxWidth()) { Text("Use & start RX") }
                    ProfileActions(::beginSave) { loadingProfile = true }
                    OutlinedButton({ live = !live; reset(); showTop() }, Modifier.fillMaxWidth()) {
                        Text(if (live) "Auto gain" else "Lock gain")
                    }
                }
            }
            val rows = (progress?.trials ?: trials).filterNot { it.valid }
            if (leaders.isNotEmpty() || rows.isNotEmpty()) Frame("GAIN TESTS   /   MARGIN") {
                var rankingFilter by remember(picked) { mutableStateOf(protocolFamily(picked?.protocol)) }
                val families = leaders.mapNotNull { protocolFamily(it.protocol) }.distinct()
                if (families.size > 1) ProtocolTabs(families, rankingFilter) { rankingFilter = it }
                var limit by remember(rankingFilter) { mutableIntStateOf(12) }
                val ranked = leaders.filter { it.matchesProtocol(rankingFilter) }
                ranked.take(limit).forEachIndexed { i, point ->
                    Text("${if (i == 0) "BEST" else "#${i + 1}"} · ${point.gain} · ${point.sample.margin.labDb()} dB",
                        color = if (i == 0) Green else Dim, fontFamily = MeterFont, fontSize = 13.sp)
                    point.protocol?.let { Text(it, color = Cyan, fontSize = 12.sp) }
                }
                if (ranked.size > limit) OutlinedButton({ limit += 12 }, Modifier.fillMaxWidth()) {
                    Text("More gains · $limit / ${ranked.size}")
                }
                if (rankingFilter == null) rows.take(6).forEach { r ->
                    Text("${r.gain}   ·   " + when {
                        r.sample.clipped -> "Clipped"
                        !r.sample.safe -> "Near overload"
                        !r.valid -> "Weak or unstable"
                        else -> "${r.sample.margin.labDb()} dB"
                    }, color = if (r == winner) Green else Dim, fontFamily = MeterFont, fontSize = 13.sp)
                }
                Text("Scored by separation from nearby energy, stability and input headroom.", color = Dim, fontSize = 12.sp)
            }
            if (!busy) Frame("HACKRF   /   RECEIVE ONLY") {
                OutlinedTextField(frequency, { if (acceptsMHz(it)) { frequency = it; reset() } }, Modifier.fillMaxWidth(),
                    label = { Text("Frequency (MHz)") }, singleLine = true, isError = hz == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                if (hz == null) Text("Enter one frequency from 1 to 6000 MHz")
                if (hz != null) {
                    val wave = 29979245800.0 / hz
                    Text("Free space · ¼λ ${(wave/4).labDb()} cm · ½λ ${(wave/2).labDb()} cm · ⅝λ ${(wave*5/8).labDb()} cm", fontSize = 12.sp, color = Dim)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (chosen == null) OutlinedButton({ loadingProfile = true }, Modifier.weight(1f),
                        contentPadding = PaddingValues(6.dp)) { Text("Load profile") }
                    OutlinedButton({ loadingSession = true }, Modifier.weight(1f), enabled = history.points.isNotEmpty(),
                        contentPadding = PaddingValues(6.dp)) { Text("Load session") }
                }
                LabPresets(fine = true) { frequency = it; reset() }
                ProtocolSelect(allProtocols, targetProtocol, history.points.mapNotNull { protocolFamily(it.protocol) }) { all, target ->
                    targetProtocol = target
                    allProtocols = all
                    reset()
                }
                if (!useProtocols) Choice("Signal", mode.title, SignalMode.entries.map { it.title }, true) { title ->
                    mode = SignalMode.entries.first { it.title == title }
                    reset()
                }
                Button(::start, Modifier.fillMaxWidth(), shape = labControlShape(), enabled = hz != null) {
                    Text(if (live) "Start fixed" else if (trials.isEmpty()) "Start Auto Fine Tune" else "Retune")
                }
                Toggle("Auto gain", !live, true) { live = !it; reset() }
                if (!live) OutlinedButton({ managerOpen = true }, Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("Gain Manager", fontWeight = FontWeight.Bold)
                        Text("${plan.mode} · ${plan.pairs().size} pairs · ${plan.speed}" + if (plan.refine) " · Smart" else "", color = Dim, fontSize = 12.sp)
                    }
                    Text("›", fontSize = 21.sp)
                }
                if (!live) Toggle("Compare AMP ON / OFF", includeAmp, true) { includeAmp = it; reset() }
                if (!live && plan.mode == GainMode.Extreme) {
                    Text(if (includeAmp) "192 pairs · AMP off first, then on when safe" else "192 pairs · AMP off only", color = Cyan, fontSize = 13.sp)
                }
                if ((live && lock.amp) || (!live && includeAmp)) {
                    Text("AMP enabled · Keep input below −5 dBm. Avoid nearby transmitters.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
                Toggle("Sound", sound, true) { sound = it }
                if (!useProtocols && mode != SignalMode.STEADY) Text("Hold a repeating button or press at your pace. Keep distance and orientation steady while tuning. Other signals can trigger readings.", color = Dim, fontSize = 13.sp)
                if (live) {
                    Text("Fixed · $lock", color = Cyan)
                    Text("Move slowly. The meter stores the strongest valid level, not your physical position. Use Auto Tune first if the input clips.", color = Dim)

                } else Text("Sweeps down and back up until you press Stop. The best stable result is kept across all passes.", color = Dim)

            }
            if (history.points.isNotEmpty()) FineLog(history, busy, onClear = {
                reset()
                segment.incrementAndGet()
                message = "History cleared"
            }, onDelete = { deleted ->
                if (session == deleted || picked?.session == deleted) reset()
                message = "Session deleted"
            }) { point ->
                reset()
                selectPoint(point)
            }
        }
        if (busy) LabStop { task?.cancel() }
    }
}
