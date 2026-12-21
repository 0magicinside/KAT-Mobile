package app.katmobile

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One row per stored waveform. Never draw notes, decoded fields, GPS or pulse data. */
internal fun writeGroupPdf(protocol: String, rows: List<LibraryRow>, stream: OutputStream,
    get: (String) -> Capture?, selection: GroupSelection, progress: (Int) -> Unit = {}): ExportStats {
    require(rows.isNotEmpty()) { "No records selected" }
    val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(selection.zone)
    var hits = 0L
    var empty = 0
    var gains = 0
    val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    val columns = listOf(30f, 155f, 230f, 293f, 356f, 408f)
    val doc = PdfDocument()
    try {
        rows.chunked(36).forEachIndexed { pageIndex, batch ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595,842,pageIndex+1).create())
            try {
                val canvas = page.canvas
                fun line(y: Float, value: String, size: Float, color: Int = 0xff172931.toInt()) {
                    ink.color=color
                    ink.textSize=size
                    val text = value.replace(Regex("[\r\n]+"), " ")
                    canvas.drawText(text.take(ink.breakText(text,true,535f,null)),30f,y,ink)
                }
                fun cells(y: Float, values: List<String>) {
                    ink.textSize=10f
                    for ((i,v) in values.withIndex()) {
                        val width = columns.getOrElse(i+1){570f} - columns[i] - 4
                        canvas.drawText(v.take(ink.breakText(v,true,width,null)),columns[i],y,ink)
                    }
                }
                canvas.drawColor(0xffffffff.toInt())
                line(34f,"KAT Mobile   /   Signals   /   "+protocol,16f,0xff006b60.toInt())
                val chosen = if (selection.from != null && selection.through != null)
                    "${selection.mode} ${selection.from} to ${selection.through}" else selection.mode
                line(55f,"${rows.size} entries   ·   $chosen   ·   ${selection.zone.id}   ·   Page ${pageIndex+1}",11f)
                line(74f,"Mode = receiver or analysis setting. Path = stored modulation. A dash means unavailable.",10f)
                ink.color=0xff006b60.toInt()
                cells(98f,listOf("Last heard","MHz","Mode","Path","Hits","LNA / VGA (dB) / AMP"))
                batch.forEachIndexed { index,row ->
                    val c=get(row.id)
                    check(c != null && c.protocol==protocol && row.protocol==protocol) {
                        "Library changed. Reopen the group and retry."
                    }
                    val n=c.repeats.coerceAtLeast(1)
                    hits+=n
                    if(c.pulses.isEmpty()) empty++
                    val gain=c.rxGain?.let {
                        gains++
                        "${it.lnaDb} / ${it.vgaDb} / "+if(it.amp)"ON" else "OFF"
                    } ?: "-"
                    ink.color=if(index%2==0) 0xff172931.toInt() else 0xff375c67.toInt()
                    cells(118f+index*19f,listOf(stamp.format(Instant.ofEpochMilli(row.heard)),
                        String.format(Locale.US,"%.3f",c.heardFrequency/1e6),c.rxMode.savedMode() ?: "-",
                        c.modulation.takeIf { it=="AM" || it=="FM" } ?: "-", n.toString(),gain))
                    progress(pageIndex*36+index+1)
                }
                line(818f,"Times and frequencies may be sensitive. This summary omits waveforms and location.",10f)
            } finally {
                doc.finishPage(page)
            }
        }
        doc.writeTo(stream)
    } finally { doc.close() }
    return ExportStats(rows.size,hits,empty,gains)
}
