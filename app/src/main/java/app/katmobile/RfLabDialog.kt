package app.katmobile

import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbDevice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.gson.Gson
import kotlinx.coroutines.*

@Composable internal fun LabHelp() {
    @Composable fun heading(label: String) {
        Text(label, color = Green, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp), fontSize = 16.sp, lineHeight = 21.sp)
    }
    @Composable fun paragraph(body: String) {
        Text(body, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, lineHeight = 20.sp)
    }

    heading("01   /   Start here")
    paragraph("Stop RX, connect a HackRF One and open RF Lab on the radio card. Grant USB access if Android asks. Only one receiver task can use the radio at a time.")
    paragraph("Comparing antennas? Stay on New test. Looking for receiver settings for a remote or sensor? Open RF Fine Tune. Adjusting an antenna while watching the level? Find a stable gain first, then use Start fixed.")
    paragraph("Keep the HackRF One input below −5 dBm. Avoid nearby transmitters. The on-screen dBFS meter shows digital level and cannot verify safe input power. Wait for RX to stop before changing antennas.")
    heading("02   /   Antenna test • set up A and B")
    paragraph("Use a steady local signal. For example, try 97.5 MHz only if a station is active there. A remote that sends a brief packet when pressed is better suited to Fine Tune.")
    paragraph("Enter 1–6 different frequencies from 1 to 6000 MHz. Use a dot or comma and up to six decimal places. Leave unused boxes blank. Add pair creates two more fields. Clear both last fields to remove that pair.")
    paragraph("Name A and B so you can recognize them in History. Choose 6 s per frequency for a quick check, 12 s for a first comparison or 30 s to observe variation. Two frequencies at 12 s across three passes need 72 s of measurement plus setup and swaps.")
    heading("03   /   Measure A → Measure B → Recheck A")
    paragraph("AUTO gain calibrates LNA and VGA on A for each frequency. Start with the stronger antenna if known. For a manual comparison, switch AUTO gain off and choose LNA and VGA. A/B uses 8 MS/s, a 3.5 MHz filter and AMP off.")
    paragraph("1. Press Measure A. Keep the receiver, antenna orientation and cable still. Stand back. Wait for the stopped status before touching the setup.")
    paragraph("2. Fit B in the same place and orientation. Press Measure B. The gains from A stay locked for each frequency. If either antenna clips, use Set up lower gain and repeat both.")
    paragraph("3. Restore A and press Recheck A. This repeat checks whether conditions changed during the swap. Compare each frequency separately. An antenna can win on one band and lose on another.")
    heading("04   /   Read the antenna report")
    paragraph("Margin compares power in a 180 kHz channel with nearby windows centered 400 kHz to either side. A margin below 6 dB, a range over 2 dB or a peak near overload lowers confidence.")
    paragraph("If A changes by more than 2 dB on return, repeat the test. Differences within 1 dB or the observed spread are inconclusive. For example, a 0.7 dB lead is too small to call. Confidence describes this comparison. It cannot tell you antenna gain in dBi, SWR or distance.")
    paragraph("History keeps 30 antenna sessions. Open session to review a test. PNG saves a visual report and CSV saves data for a spreadsheet. Exports stay outside KAT Vault and survive Delete test. Use gains & frequency in RX applies the chosen frequency and gains with AMP and hopping off. Your normal RX sample rate and filter stay unchanged.")
    heading("05   /   Fine Tune • choose what counts")
    paragraph("Enter the signal frequency in MHz or use a shortcut. The ¼, ½ and ⅝ wavelength values are free-space references. The app cannot sense the physical length or position of an antenna.")
    paragraph("Raw signal includes unknown energy. Under Signal choose Auto for mixed activity, Continuous for a steady carrier or Burst for brief transmissions separated by quiet gaps. A burst can be one short transmission from a single button press.")
    paragraph("Use all protocols scores recognized packets and groups results by protocol. To isolate one format, open Select protocol, search and tap a name. This turns All off. Choose Raw signal to return to energy measurements. Other signals can still appear in the spectrum.")
    paragraph("Princeton and EV1527 share a group. Two remotes using that format can contribute to the same result. A decoded packet can supply two groups of peaks, so reading counts need not match button presses.")
    heading("06   /   Gain Manager • choose a plan")
    paragraph("Turn Auto gain on, open Gain Manager and choose Plan. LNA is the first variable gain stage. VGA adjusts gain farther along the receiver chain. AMP switches an additional RF gain stage. A pair means one LNA and one VGA value. A setting also includes AMP on or off.")
    paragraph("Quick • 14 pairs, up to 28 states. Start here to find a working range quickly. Standard • 28 pairs, up to 56 states. Use it to fill gaps between Quick settings.")
    paragraph("Precision • 56 pairs, up to 112 states. Try this when a repeatable signal gives several close results. Extreme • 192 pairs, up to 384 states. Use it when the signal repeats reliably and you have time to keep the setup still.")
    paragraph("Custom • 1–192 distinct pairs. With N pairs and AMP allowed on M of them, the base plan has at most N + M states when comparison is on. These counts describe unique base settings before Smart Sweep. Repeated passes revisit settings.")
    heading("07   /   Extreme • 192 pairs, up to 384 states")
    paragraph("Select Extreme → Apply. The six LNA values are 0, 8, 16, 24, 32 and 40 dB. VGA runs from 0 through 62 dB in 2 dB steps, including both ends. That gives 6 × 32 = 192 pairs. The sweep starts at 40/62 and orders pairs by combined LNA + VGA gain down to 0/0.")
    paragraph("Leave Compare AMP ON / OFF disabled for 192 AMP-off states. Enable it for up to 192 additional AMP-on trials. Extreme always checks AMP off first. If the peak is too high, it skips AMP on for that pair. For example, if 60 pairs qualify on a complete pass, you get 192 + 60 = 252 trials.")
    paragraph("At the bottom the sweep climbs back up. Overload can shorten a step or turn the upward pass around early. Down and Up show the direction and pair position. They do not count successful decodes. The sweep continues until Stop. Extreme already includes every adjacent pair, so Smart Sweep is hidden.")
    heading("08   /   Speed • how long to wait")
    paragraph("Speed controls time at each setting. Turbo 0.5 s, Fast 1 s, Normal 2 s, Slow 5 s. Custom accepts 0.5–60 s. The receiver rounds up to whole 125 ms windows and normally skips two more windows after changing gain. For example, 1.1 s becomes 1.125 s plus settling.")
    paragraph("Approximate Extreme time in one direction, allowing 0.25 s settling per step. The first value assumes 192 states and the second assumes all 384. Turbo 2:24 / 4:48 • Fast 4:00 / 8:00 • Normal 7:12 / 14:24 • Slow 16:48 / 33:36 (minutes:seconds). USB timing, overload and skipped AMP trials change the actual time.")
    paragraph("A fast sweep can move on before a sensor transmits. If the sensor sends every 30 s, start with fixed gain or a Custom dwell longer than 30 s and a short list of pairs. Wait for several transmissions before comparing.")
    heading("09   /   Custom, Smart Sweep and AMP")
    paragraph("Custom starts with the 14 Quick pairs. Tap Add gain or Edit, choose LNA and VGA, set Allow AMP comparison and press Save pair. Duplicate pairs are rejected. Edit → Remove pair deletes one entry. Keep at least one. Apply saves the plan locally. Cancel discards pending changes. Reset defaults → Reset → Apply restores Quick, Normal and the original custom list.")
    paragraph("Smart Sweep uses the best stable pair from the previous pass. Around 32/30 it can add 32/26, 32/28, 32/32, 32/34, 24/30 and 40/30. Existing pairs and out-of-range values are skipped. Temporary neighbors leave the saved plan intact. New Custom neighbors use AMP off.")
    paragraph("Outside Extreme, the first pass can begin with AMP on at the top pair if permitted. It then checks that pair with AMP off. Later steps check headroom first. Turn comparison off to keep AMP off throughout an automatic sweep. For Custom, both the main switch and the pair permission must allow AMP.")
    heading("10   /   Example • remote at 433.92 MHz")
    paragraph("1. Confirm the actual frequency. For a known Princeton remote, select Princeton / EV1527. If unsure, try Use all protocols. Pick Quick and Normal for a first run. Turn Sound on for audible feedback.")
    paragraph("2. Press Start Auto Fine Tune. Keep distance and orientation steady. Use a button that is safe to repeat. Some remotes repeat while held. Others send once, so release and press again. If you press every three seconds, try Slow to give each setting a chance to hear a packet.")
    paragraph("3. Press Stop at the bottom. Inspect BEST and SECOND BEST. Repeat at your intended distance if conditions change. A result at one metre cannot predict the best setting at fifteen metres. For a sensor, select its protocol, such as Nexus / TFA TH, and wait for its normal transmission interval.")
    heading("11   /   Spectrum, level and fixed gain")
    paragraph("The spectrum shows peak energy around the tuned frequency. The level chart follows recent readings. Vertical ticks indicate gain changes. A level of −18 dBFS is stronger than −28 dBFS. A change after a tick may come from the receiver gain alone.")
    paragraph("To compare antenna positions, load a stable reading, check the displayed LNA, VGA and AMP, then use Start fixed. Move slowly and change one thing at a time. Mark the first reading, wait for the next stable signal and compare the difference. Changing gain breaks that comparison.")
    paragraph("Mark saves a timestamp. Reset Best starts a fresh peak comparison. The meter remembers the strongest valid level and its time. Keep track of the physical position yourself. Run Auto Fine Tune again once you settle on a position.")
    heading("12   /   Why one gain wins")
    paragraph("Gain Tests ranks stable trials first. Use More gains to see more rows. A candidate needs at least 6 dB of margin, a raw peak from 4 to 110, no clipping and a level range of at most 3 dB. The raw peak uses internal sample units, separate from the dBFS display.")
    paragraph("The score rewards margin, subtracts variation and favors a peak near 42 sample units. A stronger reading can finish second if it fluctuates more. Scores are useful within comparable conditions. They do not measure distance.")
    paragraph("Stop or Review results opens the ranking. Choose a protocol, then tap BEST or SECOND BEST. Each LNA/VGA/AMP combination counts once per group. Only one qualifying setting means one card. Raw readings share one group. Check the date, time and elapsed time if you moved the antenna during the run.")
    heading("13   /   Load, save or start RX")
    paragraph("Load reading opens the stored level and spectrum when available. Save profile creates a named RX preset. Use & start RX applies the selected frequency and gain at 8 MS/s with a 3.5 MHz filter and hopping off. Check the confirmation before starting. Keep current settings leaves the recommendation unapplied.")
    paragraph("Load profile restores frequency, LNA, VGA, AMP and signal selection in fixed mode. Older profiles default to Raw signal. Alerts stay unchanged. Use Settings to restore other portable profile options. Loading alone never starts RX.")
    heading("14   /   History and troubleshooting")
    paragraph("Load session lists retained tests by date and frequency. Pick a protocol and reading to inspect it. Fixed or older tests may open a reading without a score. Fine Tune keeps up to 160 recent readings plus 40 marks or results locally. Long runs can outgrow this history. Save useful profiles before clearing it. Raw I/Q is not recorded here.")
    paragraph("Delete session removes the selected test across all protocols after confirmation. Clear history removes every Fine Tune session. Antenna test history is managed separately in RF Lab.")
    paragraph("Spectrum active but no results? Verify the frequency and filter. Try Raw signal to check for activity, then return to the correct decoder. Increase dwell if packets are rare. If overload persists, stop, move farther from the source and retry with AMP off. If Measure A is disabled, check for duplicate frequencies, incomplete decimals or empty names.")
}

@Composable private fun LabLine(label: String, r: LabReading, second: Boolean) {
    val ink = if (second) Cyan else Green
    Text(label, color = ink, fontWeight = FontWeight.Bold)
    Text(if (r.clipped) "CLIPPED" else "${r.level.labDb()} dBFS", fontFamily = MeterFont, fontSize = 22.sp)
    if (!r.clipped) LinearProgressIndicator(progress = { ((r.level + 80) / 80).toFloat().coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(), color = ink, trackColor = ink.copy(alpha = .14f))
    Text("${r.gain} · ${r.seconds.size} s", color = Dim, fontSize = 13.sp)
    if (!r.clipped) Text("Margin ${r.margin.labDb()} dB · Range ${r.drift.labDb()} dB", fontSize = 13.sp)
    r.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (r.seconds.size > 1 && !r.clipped) Canvas(Modifier.fillMaxWidth().height(38.dp).background(ink.copy(alpha = .06f))) {
        fun point(i: Int) = Offset(size.width * i / r.seconds.lastIndex,
            size.height * (.5f - ((r.seconds[i] - r.level) / maxOf(4.0, r.drift * 2.2)).toFloat()))
        for (i in 1..r.seconds.lastIndex) drawLine(ink, point(i-1), point(i), 2.dp.toPx())
    }
}

// Leave room to scroll the last control above three-button navigation even
// when the full-screen dialog consumes the system insets on Samsung devices.
internal val labScrollEnd = 12.dp

@Composable internal fun RfLabDialog(startRx: (UsbDevice) -> Unit, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        LabSurface {
            var mode by rememberSaveable { mutableIntStateOf(0) }
            if (mode == 0) LabPage(close) { mode = it }
            else TunePage({ mode = 0 }) { device -> close(); startRx(device) }
        }
    }
}

@Composable private fun LabPage(close: () -> Unit, tune: (Int) -> Unit) {
    val context = LocalContext.current
    val usb = remember { context.getSystemService(UsbManager::class.java) }
    val prefs = remember { context.getSharedPreferences("rf_lab", 0) }
    val gson = remember { Gson() }
    var history by remember { mutableStateOf(runCatching {
        gson.fromJson(prefs.getString("sessions", "[]"), Array<LabSession>::class.java).toList()
    }.getOrDefault(emptyList())) }
    var selected by rememberSaveable { mutableLongStateOf(0L) }
    val current = history.find { it.time == selected }
    var bands by rememberSaveable { mutableStateOf(listOf("", "")) }
    var first by rememberSaveable { mutableStateOf("Antenna A") }
    var second by rememberSaveable { mutableStateOf("Antenna B") }
    var seconds by rememberSaveable { mutableIntStateOf(12) }
    var auto by rememberSaveable { mutableStateOf(true) }
    var lna by rememberSaveable { mutableIntStateOf(24) }
    var vga by rememberSaveable { mutableIntStateOf(24) }
    var help by rememberSaveable { mutableStateOf(false) }
    var archive by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf<LabReading?>(null) }
    var status by remember { mutableStateOf("") }
    var live by remember { mutableStateOf<LabReading?>(null) }
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    val busy = task != null
    val scroll = rememberScrollState()
    val view = LocalView.current
    if (busy) DisposableEffect(view) {
        val old = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = old }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { task?.cancel() }
    fun save(list: List<LabSession>) {
        history = list.take(30)
        // `rf_lab` is sealed by the vault: never write it while locked (see FineHistory.flush).
        if (!AppLock.locked) prefs.edit().putString("sessions", gson.toJson(history)).apply()
    }
    fun open(id: Long) {
        selected = id
        archive = false
        status = ""
        scope.launch { scroll.scrollTo(0) }
    }
    val colors = listOf(Bg, MaterialTheme.colorScheme.onSurface, Green, Cyan).map { it.toArgb() }
    fun export(uri: android.net.Uri?, png: Boolean) {
        val report = current ?: return
        if (uri == null) return
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                        if (png) report.png(it, colors[0], colors[1], colors[2], colors[3])
                        else it.write(report.csv().toByteArray())
                    }
                }
                "Export complete"
            } catch (e: Exception) { "Export failed · ${e.message}" }
            scroll.scrollTo(0)
        }
    }
    val csv = rememberLauncherForActivityResult(CreateDocument("text/csv")) { export(it, false) }
    val png = rememberLauncherForActivityResult(CreateDocument("image/png")) { export(it, true) }
    val parsed = remember(bands) { runCatching { labBands(bands.filter { it.isNotBlank() }.joinToString(";")) }.getOrNull() }
    val prior = current?.steps?.first()
    val step = current?.steps?.size ?: 0
    val clipped = current?.steps?.flatten()?.any { it.clipped } == true
    val duration = prior?.first()?.seconds?.size ?: seconds
    fun start() {
        // The live state, not `busy` (computed at composition): two taps in one frame would
        // otherwise both start a run.
        if (task != null) return
        val device = HackRfUsb.devices(usb).singleOrNull()
        if (device == null) { status = "Connect one HackRF via USB OTG"; return }
        if (!usb.hasPermission(device)) {
            status = "Allow USB access, then tap Measure again"
            usb.requestPermission(device, PendingIntent.getBroadcast(context, 17,
                Intent("app.katmobile.LAB_USB").setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            return
        }
        val targets = prior?.map { it.hz } ?: parsed ?: return
        val gains = prior?.map { it.gain } ?: if (auto) null else targets.map { LabGain(lna, vga) }
        task = scope.launch {
            try {
                scroll.scrollTo(0)
                status = "Opening HackRF"
                val rows = LabReceiver.measure(usb, device, targets, gains, duration) { title, reading ->
                    launch(Dispatchers.Main.immediate) {
                        if (task != null) { status = title; live = reading }
                    }
                }
                ensureActive()
                val session = current ?: LabSession(System.currentTimeMillis(), first.trim(), second.trim(), emptyList(), auto)
                val updated = session.copy(steps = session.steps + listOf(rows))
                save(listOf(updated) + history.filterNot { it.time == session.time })
                selected = updated.time
                status = ""
            } catch (e: CancellationException) { status = "Stopped · incomplete run discarded"; throw e }
            catch (e: Exception) { status = e.message ?: "Check the HackRF connection" }
            finally { task = null; live = null }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this session?") },
        text = { Text("All measurements in this session will be removed. Exported files stay in place.") },
        confirmButton = { TextButton({ save(history.filterNot { it.time == selected }); deleting = false; open(0) }) { Text("Delete") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } })
    applying?.let { r ->
        AlertDialog(onDismissRequest = { applying = null }, title = { Text("Apply to HackRF RX?") },
            text = { Text("${r.hz.labMHz()} MHz · ${r.gain}\nAMP and hopping off. Your normal sample rate and filter stay unchanged.") },
            confirmButton = { TextButton({
                runCatching { Hub.configure(Hub.settings.value.copy(frequency = r.hz, lna = r.gain.lna,
                    vga = r.gain.vga, amp = false, hopping = false)) }
                    .onSuccess { status = "RX settings applied" }.onFailure { status = it.message.orEmpty() }
                applying = null
                scope.launch { scroll.scrollTo(0) }
            }) { Text("Apply") } }, dismissButton = { TextButton({ applying = null }) { Text("Cancel") } })
    }
    Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("RF Lab", color = Green, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (!busy) TextButton({ help = !help; scope.launch { scroll.scrollTo(0) } }) { Text("Guide") }
            if (!busy) TextButton({ close() }) { Text("Close") }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom = if (busy) 12.dp else labScrollEnd), verticalArrangement = Arrangement.spacedBy(12.dp)) body@ {
            if (status.isNotEmpty()) Text(status, color = Cyan)
            if (busy) {
                Frame("HACKRF   /   RX ONLY") {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    live?.let { LabLine("${it.hz.labMHz()} MHz", it, step == 1) }
                    Text("Keep the antenna still. Wait for RX to stop before changing it.", color = Dim)
                }
                return@body
            }
            if (!archive && current == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ tune(1) }, Modifier.fillMaxWidth(), shape = labControlShape()) { Text("RF Fine Tune") }
            }
            if (help) Frame("FIELD GUIDE") { LabHelp() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ open(0) }, Modifier.weight(1f)) { Text("New test") }
                OutlinedButton({ archive = !archive; status = "" }, Modifier.weight(1f)) { Text(if (archive) "Back" else "History (${history.size})") }
            }
            if (archive) {
                if (history.isEmpty()) Text("Completed runs will appear here.")
                history.forEach { session ->
                    Frame(session.date(), Modifier.clickable { open(session.time) }) {
                        Text("${session.first} / ${session.second}", fontWeight = FontWeight.Bold)
                        Text("${session.steps.size}/3 · ${session.steps.first().joinToString { it.hz.labMHz() }} MHz", color = Dim)
                        TextButton({ open(session.time) }) { Text("Open session") }
                    }
                }
            } else if (current == null) {
                Frame("HACKRF   /   A → B → A") {
                    Text("Use a steady signal. Keep the antenna position and cable fixed.", color = Dim)
                    bands.indices.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { i ->
                                OutlinedTextField(bands[i], { value ->
                                    if (acceptsMHz(value)) bands = bands.toMutableList().also { it[i] = value }
                                }, Modifier.weight(1f), singleLine = true,
                                    label = { Text(if (bands[i].isNotEmpty()) "MHz ${i + 1}"
                                        else if (i % 2 == 0) "e.g. 97.5 MHz" else "e.g. 101.2 MHz") },
                                    isError = bands[i].isNotBlank() && parsed == null,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            }
                        }
                    }
                    LabPresets { mhz ->
                        val slot = bands.indexOfFirst { it.isBlank() }
                        if (slot >= 0 && bands.none { runCatching { RadioSettings.mhz(it) }.getOrNull() == RadioSettings.mhz(mhz) })
                            bands = bands.toMutableList().also { it[slot] = mhz }
                    }
                    if (parsed == null && bands.any { it.isNotBlank() })
                        Text("Use different frequencies from 1 to 6000 MHz.", color = MaterialTheme.colorScheme.error)
                    Row {
                        if (bands.size < 6) TextButton({ bands = bands + listOf("", "") }) { Text("+ Add pair") }
                        if (bands.size > 2 && bands.takeLast(2).all { it.isBlank() })
                            TextButton({ bands = bands.dropLast(2) }) { Text("Remove empty pair") }
                    }
                    Toggle("AUTO gain", auto, true) { auto = it }
                    if (!auto) {
                        Choice("LNA", "$lna dB", (0..40 step 8).map { "$it dB" }, true) { lna = it.substringBefore(' ').toInt() }
                        Choice("VGA", "$vga dB", (0..62 step 2).map { "$it dB" }, true) { vga = it.substringBefore(' ').toInt() }
                    }
                    Choice("Per frequency", "$seconds s", listOf("6 s", "12 s", "30 s"), true) { seconds = it.substringBefore(' ').toInt() }
                    Text(if (auto) "Calibrate on A, then lock gains for B and the A recheck." else "Fixed gains for every run. AMP off.", color = Dim, fontSize = 13.sp)
                    Button(::start, Modifier.fillMaxWidth(), shape = labControlShape(), enabled = parsed != null && first.isNotBlank() && second.isNotBlank()) { Text("Measure A") }
                }
                Frame("ANTENNA LABELS") {
                    OutlinedTextField(first, { first = it.take(28) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("A · reference") })
                    OutlinedTextField(second, { second = it.take(28) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("B · comparison") })
                }
            } else {
                Frame(if (clipped) "OVERLOAD" else if (step == 3) "SESSION COMPLETE" else "RX STOPPED   /   ${step} OF 3") {
                    Text(current.date(), color = Dim, fontSize = 12.sp)
                    if (clipped) {
                        Text("Repeat both at lower gain. Start with the stronger antenna as A when using AUTO.")
                        OutlinedButton({
                            bands = current.steps.first().map { it.hz.labMHz() }.let { if (it.size % 2 == 0) it else it + "" }
                            first = current.first; second = current.second; seconds = duration
                            val reduced = current.steps.first().minBy { it.gain.lna + it.gain.vga }.gain.adjust(128)
                            lna = reduced.lna; vga = reduced.vga; auto = false; open(0)
                        }) { Text("Set up lower gain") }
                    } else if (step < 3) {
                        Text(if (step == 1) "Switch to ${current.second}." else "Return to ${current.first} to verify the baseline.")
                        Text("Keep the same position · locked gains · $duration s per frequency", color = Dim)
                        Button(::start, Modifier.fillMaxWidth(), shape = labControlShape()) { Text(if (step == 1) "Measure B" else "Recheck A") }
                    }
                    Row {
                        TextButton({ csv.launch("KAT-Lab-$selected.csv") }) { Text("CSV") }
                        TextButton({ png.launch("KAT-Lab-$selected.png") }) { Text("PNG") }
                        TextButton({ deleting = true }) { Text("Delete test") }
                    }
                }
                current.steps.first().forEachIndexed { i, base ->
                    Frame("${base.hz.labMHz()} MHz   /   ${if (current.auto) "AUTO" else "MANUAL"}") {
                        Text(current.result(i), color = Green, fontWeight = FontWeight.Bold)
                        current.steps.forEachIndexed { j, rows ->
                            HorizontalDivider(color = Dim.copy(alpha = .2f))
                            LabLine("${listOf("A", "B", "A2")[j]} · ${current.label(j)}", rows[i], j == 1)
                        }
                        if (current.steps.all { it[i].warning == null })
                            OutlinedButton({ applying = base }) { Text("Use gains & frequency in RX") }
                    }
                }
            }
        }
        if (busy) LabStop { task?.cancel() }
    }
}
