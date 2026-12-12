package com.smartswitch.btcontrol

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Usage stats: ESP32 counts how long each device was ON (today + total). */
@SuppressLint("SetTextI18n")
class StatsActivity : AppCompatActivity(), BtManager.Listener {

    private lateinit var items: List<SwitchItem>
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private val today = mutableMapOf<Int, Long>()
    private val total = mutableMapOf<Int, Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items = Config.loadItems(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tb = MaterialToolbar(this).apply {
            title = "Usage & Electricity"
            setTitleTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(ContextCompat.getColor(context, R.color.brand))
            setNavigationIcon(R.drawable.ic_back)
            setNavigationOnClickListener { finish() }
        }
        root.addView(tb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        status = TextView(this).apply { textSize = 13f; setPadding(0, 0, 0, dp(8)) }
        content.addView(status)

        summary = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        content.addView(summary)

        // electricity rate
        val rateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        rateRow.addView(TextView(this).apply {
            text = "Electricity rate ₹/unit (kWh):"
            setTextColor(ContextCompat.getColor(context, R.color.text_sub))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rateRow.addView(EditText(this).apply {
            setText(Config.unitRate(this@StatsActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            doAfterTextChanged { e ->
                e?.toString()?.toFloatOrNull()?.let { Config.saveUnitRate(this@StatsActivity, it); render() }
            }
        }, LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(rateRow)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        btnRow.addView(MaterialButton(this).apply {
            text = "Refresh"; isAllCaps = false; cornerRadius = dp(16)
            setOnClickListener { request() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) })
        btnRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Reset stats"; isAllCaps = false; cornerRadius = dp(16)
            setOnClickListener {
                MaterialAlertDialogBuilder(this@StatsActivity)
                    .setTitle("Reset all usage data on the device?")
                    .setPositiveButton("Reset") { _, _ -> send("STATSRESET"); today.clear(); total.clear(); render() }
                    .setNegativeButton("Cancel", null).show()
            }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        content.addView(btnRow)

        content.addView(TextView(this).apply {
            text = "Set each device's watts in Settings for correct electricity estimate. " +
                   "Usage is counted by the ESP32, including switching with wall buttons and schedules."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_sub))
            setPadding(0, dp(12), 0, 0)
        })

        val scroll = ScrollView(this)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        BtManager.listener = this
        request()
    }

    private fun request() {
        if (BtManager.state == BtManager.State.CONNECTED) {
            status.text = "🟢 Reading usage from device…"
            send(Proto.time())
            send("STATS")
        } else {
            status.text = "🔴 Not connected – connect on the home screen to read usage"
        }
    }

    private fun send(cmd: String) {
        BtManager.send(cmd + Config.terminatorChars(this)) { toast(it) }
    }

    override fun onLineReceived(line: String) {
        val t = line.trim()
        if (!t.startsWith("STAT:")) return
        val p = t.split(":")
        if (p.size < 4) return
        val i = p[1].toIntOrNull() ?: return
        today[i] = p[2].toLongOrNull() ?: 0
        total[i] = p[3].toLongOrNull() ?: 0
        status.text = "🟢 Updated from device"
        render()
    }

    override fun onStateChanged(state: BtManager.State, deviceName: String?, error: String?) {
        if (state != BtManager.State.CONNECTED) status.text = "🔴 Disconnected"
    }

    private fun render() {
        list.removeAllViews()
        val rate = Config.unitRate(this)
        var kwhToday = 0.0; var kwhTotal = 0.0
        items.forEachIndexed { i, item ->
            val td = today[i] ?: 0L
            val tt = total[i] ?: 0L
            val kT = item.watts * td / 3600.0 / 1000.0
            val kA = item.watts * tt / 3600.0 / 1000.0
            kwhToday += kT; kwhTotal += kA

            val card = MaterialCardView(this).apply {
                radius = dp(18).toFloat(); cardElevation = dp(2).toFloat(); strokeWidth = 0
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_off))
            }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
            box.addView(TextView(this).apply {
                text = "${item.name}  ${if (item.watts > 0) "(${item.watts} W)" else ""}"
                textSize = 16f
                setTextColor(ContextCompat.getColor(context, R.color.text_main))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            box.addView(TextView(this).apply {
                text = "Today: ${dur(td)}   •   Total: ${dur(tt)}"
                setTextColor(ContextCompat.getColor(context, R.color.text_sub))
            })
            if (item.watts > 0) box.addView(TextView(this).apply {
                text = "Energy: %.2f kWh today  •  ₹%.2f   |   %.2f kWh total  •  ₹%.2f".format(kT, kT * rate, kA, kA * rate)
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_sub))
            })
            // usage bar (today, out of 24h)
            val bar = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply {
                max = 1440
                setProgressCompat((td / 60).toInt().coerceIn(0, 1440), false)
                trackCornerRadius = dp(4)
                trackThickness = dp(8)
            }
            box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            card.addView(box)
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        summary.text = "Today: %.2f kWh  ≈  ₹%.2f\nTotal: %.2f kWh  ≈  ₹%.2f".format(kwhToday, kwhToday * rate, kwhTotal, kwhTotal * rate)
    }

    private fun dur(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
