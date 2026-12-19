package app.katmobile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import java.io.OutputStream
import java.text.DateFormat
import java.util.Date

internal fun LabSession.date() = DateFormat.getDateTimeInstance().format(Date(time))

internal fun LabSession.csv(): String = buildString {
    appendLine("epoch_ms,step,antenna,hz,lna_db,vga_db,level_dbfs,background_dbfs,margin_db,range_db,peak,clipped,seconds_dbfs,assessment")
    steps.forEachIndexed { index, rows ->
        val name = label(index).let { if (it.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$it" else it }
        rows.forEachIndexed { i, r ->
            appendLine(listOf(time, index + 1, name, r.hz, r.gain.lna, r.gain.vga, r.level.labDb(),
                r.background.labDb(), r.margin.labDb(), r.drift.labDb(), r.peak, r.clipped,
                r.seconds.joinToString(" ") { it.labDb() }, result(i)).joinToString(",") {
                    "\"" + it.toString().replace("\"", "\"\"") + "\""
                })
        }
    }
}

internal fun LabSession.png(output: OutputStream, bg: Int, text: Int, a: Int, b: Int) {
    val bitmap = Bitmap.createBitmap(1240, 190 + (140 + steps.size * 68) * steps.first().size, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(bg)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
        fun line(value: String, y: Int, color: Int, size: Float = 26f) {
            pen.color = color
            pen.textSize = size
            pen.textSize *= minOf(1f, 1140f / pen.measureText(value).coerceAtLeast(1f))
            canvas.drawText(value, 48f, y.toFloat(), pen)
        }
        line("KAT   /   RF LAB     •     HackRF One", 60, a, 36f)
        line("${date()}   ·   8 MS/s   ·   AMP off   ·   180 kHz", 106, text)
        var y = 172
        steps.first().forEachIndexed { i, base ->
            line("${base.hz.labMHz()} MHz   /   ${base.gain}", y, text, 30f)
            steps.forEachIndexed { j, step ->
                val r = step[i]
                val color = if (j == 1) b else a
                y += 56
                val reading = if (r.clipped) "CLIPPED" else "${r.level.labDb()} dBFS"
                line("${listOf("A", "B", "A2")[j]}  ${label(j)}   $reading   ·   range ${r.drift.labDb()} dB", y, color)
                val width = 1140f * ((r.level + 80) / 80).toFloat().coerceIn(0f, 1f)
                if (!r.clipped) canvas.drawRect(48f, y+12f, 48f+width, y+20f, pen)
                y += 12
            }
            line(result(i), y + 60, text)
            y += 140
        }
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
    } finally { bitmap.recycle() }
}
