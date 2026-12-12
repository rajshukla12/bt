package com.smartswitch.btcontrol

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Text protocol shared with the ESP32 firmware (one command per line).
 *
 *   A / a ...            device ON / OFF (custom, from Settings)
 *   1..5                 fan speed (custom)
 *   BR1:70               light 1 brightness 0..100 (custom prefix)
 *   RGB:255,0,128        RGB strip colour (0,0,0 = off)
 *   MUSIC:180            music level 0..255 (party mode), MUSIC:OFF to stop
 *   TIME:1734000000      phone's local time (seconds) – ESP32 clock sync
 *   TMR:1800:d           run "d" after 1800 s (one-shot timer), TMRCLR = cancel all
 *   SCHCLR / SCH:0:06:30:127:A   daily schedule slot 0 at 06:30, all days, run "A"
 *   STATS                ESP32 replies STAT:index:todaySeconds:totalSeconds
 *   ?                    ESP32 replies all states + SENS line
 *
 * ESP32 -> app:  SENS:bat=87,v=3.95,t=28.4,h=61
 */
object Proto {
    fun rgb(color: Int, brightness: Int): String {
        val b = brightness.coerceIn(0, 100)
        val r = ((color shr 16) and 0xFF) * b / 100
        val g = ((color shr 8) and 0xFF) * b / 100
        val bl = (color and 0xFF) * b / 100
        return "RGB:$r,$g,$bl"
    }

    fun rgbOff() = "RGB:0,0,0"
    fun music(level: Int) = "MUSIC:${level.coerceIn(0, 255)}"
    fun musicOff() = "MUSIC:OFF"

    fun time(): String {
        val now = System.currentTimeMillis()
        val local = (now + TimeZone.getDefault().getOffset(now)) / 1000
        return "TIME:$local"
    }

    fun timer(seconds: Int, cmd: String) = "TMR:$seconds:$cmd"
    fun timerClear() = "TMRCLR"
    fun scheduleClear() = "SCHCLR"
    fun schedule(slot: Int, s: Schedule) =
        "SCH:$slot:%02d:%02d:%d:%s".format(s.hour, s.minute, s.daysMask, s.command)

    /** Parse "RGB:r,g,b" -> colour int, or null */
    fun parseRgb(line: String): Int? {
        if (!line.startsWith("RGB:")) return null
        val p = line.substring(4).split(",").mapNotNull { it.trim().toIntOrNull() }
        if (p.size != 3) return null
        return (p[0].coerceIn(0, 255) shl 16) or (p[1].coerceIn(0, 255) shl 8) or p[2].coerceIn(0, 255)
    }

    /** Parse "SENS:bat=87,v=3.95,t=28.4,h=61" -> map */
    fun parseSensors(line: String): Map<String, String>? {
        if (!line.startsWith("SENS:")) return null
        return line.substring(5).split(",").mapNotNull {
            val kv = it.split("=")
            if (kv.size == 2) kv[0].trim() to kv[1].trim() else null
        }.toMap()
    }

    fun dayName(mask: Int): String {
        if ((mask and 0x7F) == 0x7F) return "Every day"
        if (mask == 0x1F) return "Mon–Fri"
        if (mask == 0x60) return "Sat–Sun"
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        return names.filterIndexed { i, _ -> (mask and (1 shl i)) != 0 }.joinToString(", ")
    }

    fun todayBit(): Int {
        // Calendar: SUNDAY=1 ... SATURDAY=7  ->  Mon=0 ... Sun=6
        val d = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return if (d == Calendar.SUNDAY) 6 else d - 2
    }
}

/**
 * Listens to the phone microphone and reports a 0..1 loudness level + beat flag.
 * Used by Music Party Mode.
 */
class MusicMeter(private val onLevel: (level: Float, beat: Boolean) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    /** 0..100, higher = reacts to quieter music */
    @Volatile var sensitivity = 60

    val isRunning get() = running

    @SuppressLint("MissingPermission") // RECORD_AUDIO checked by caller
    fun start(): Boolean {
        if (running) return true
        val rate = 22050
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 2048))
        } catch (e: Exception) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }

        running = true
        thread = Thread {
            val buf = ShortArray(1024)
            var peak = 2000.0          // adaptive max (auto gain)
            var avg = 0.0              // slow average for beat detection
            var lastBeat = 0L
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) { val s = buf[i].toDouble(); sum += s * s }
                    val rms = sqrt(sum / n)

                    peak = max(rms, peak * 0.995)          // slowly forget old peaks
                    val floor = 300.0 + (100 - sensitivity) * 30.0
                    val level = ((rms - floor) / (peak - floor).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                    avg = avg * 0.9 + level * 0.1
                    val now = System.currentTimeMillis()
                    val beat = level > 0.35 && level > avg * 1.5 && now - lastBeat > 180
                    if (beat) lastBeat = now

                    val l = level.toFloat()
                    main.post { if (running) onLevel(l, beat) }
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }.also { it.start() }
        return true
    }

    fun stop() {
        running = false
        thread = null
    }
}
