package com.smartswitch.btcontrol

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar

/** Daily schedules. Stored in the app AND pushed to the ESP32, which runs them by itself. */
@SuppressLint("SetTextI18n")
class ScheduleActivity : AppCompatActivity() {

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var items: List<SwitchItem>
    private lateinit var schedules: MutableList<Schedule>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items = Config.loadItems(this)
        schedules = Config.loadSchedules(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tb = MaterialToolbar(this).apply {
            title = "Schedules"
            setTitleTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(ContextCompat.getColor(context, R.color.brand))
            setNavigationIcon(R.drawable.ic_back)
            setNavigationOnClickListener { finish() }
        }
        root.addView(tb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        content.addView(TextView(this).apply {
            text = "Schedules are saved inside the ESP32, so they run even when your phone is away. " +
                   "The ESP32 clock is set from your phone every time the app connects."
            setTextColor(ContextCompat.getColor(context, R.color.text_sub)); textSize = 13f
        })
        status = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, dp(4))
        }
        content.addView(status)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)

        content.addView(MaterialButton(this).apply {
            text = "＋  Add schedule"
            isAllCaps = false
            cornerRadius = dp(16)
            setOnClickListener { addSchedule() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(12) })

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        render()
    }

    private fun render() {
        list.removeAllViews()
        if (schedules.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No schedules yet.\nExample: Light 1 ON every day at 6:30 PM."
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_sub))
                setPadding(0, dp(40), 0, dp(40))
            })
        }
        schedules.sortWith(compareBy({ it.hour }, { it.minute }))
        schedules.forEachIndexed { idx, s ->
            val card = MaterialCardView(this).apply {
                radius = dp(18).toFloat()
                cardElevation = dp(2).toFloat()
                strokeWidth = 0
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_off))
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(8), dp(12))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = fmtTime(s.hour, s.minute)
                textSize = 24f
                setTextColor(ContextCompat.getColor(context, R.color.text_main))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            val name = items.getOrNull(s.itemIndex)?.name ?: "Device ${s.itemIndex + 1}"
            texts.addView(TextView(this).apply {
                text = "$name → ${actionLabel(s.action)}   •   ${Proto.dayName(s.daysMask)}"
                setTextColor(ContextCompat.getColor(context, R.color.text_sub))
                textSize = 13f
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                setBackgroundResource(android.R.color.transparent)
                contentDescription = "Delete"
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@ScheduleActivity)
                        .setTitle("Delete this schedule?")
                        .setPositiveButton("Delete") { _, _ ->
                            schedules.removeAt(idx); saveAndSync()
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            card.addView(row)
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
        }
        status.text = if (BtManager.state == BtManager.State.CONNECTED) "🟢 Connected – changes are sent to the device instantly"
                      else "🔴 Not connected – changes will be sent next time the app connects"
    }

    private fun addSchedule() {
        if (schedules.size >= 10) { toast("Maximum 10 schedules"); return }
        if (items.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Which device?")
            .setItems(items.map { it.name }.toTypedArray()) { _, which -> pickAction(which) }
            .show()
    }

    private fun pickAction(itemIndex: Int) {
        val item = items[itemIndex]
        val actions = mutableListOf("on", "off")
        item.speedList().indices.forEach { actions.add("speed${it + 1}") }
        MaterialAlertDialogBuilder(this)
            .setTitle(item.name)
            .setItems(actions.map { actionLabel(it) }.toTypedArray()) { _, w -> pickTime(itemIndex, actions[w]) }
            .show()
    }

    private fun pickTime(itemIndex: Int, action: String) {
        val now = Calendar.getInstance()
        TimePickerDialog(this, { _, h, m -> pickDays(itemIndex, action, h, m) },
            now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
    }

    private fun pickDays(itemIndex: Int, action: String, hour: Int, minute: Int) {
        val names = arrayOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        val checked = BooleanArray(7) { true }
        MaterialAlertDialogBuilder(this)
            .setTitle("Repeat on")
            .setMultiChoiceItems(names, checked) { _, i, isChecked -> checked[i] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                var mask = 0
                checked.forEachIndexed { i, c -> if (c) mask = mask or (1 shl i) }
                if (mask == 0) { toast("Select at least one day"); return@setPositiveButton }
                val item = items[itemIndex]
                val cmd = when {
                    action == "on" -> item.onCmd
                    action == "off" -> item.offCmd
                    else -> item.speedList().getOrNull(action.removePrefix("speed").toInt() - 1) ?: item.onCmd
                }
                schedules.add(Schedule(hour, minute, mask, itemIndex, action, cmd))
                saveAndSync()
                toast("Schedule saved")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveAndSync() {
        Config.saveSchedules(this, schedules)
        if (BtManager.state == BtManager.State.CONNECTED) {
            val term = Config.terminatorChars(this)
            BtManager.send(Proto.time() + term)
            BtManager.send(Proto.scheduleClear() + term)
            schedules.forEachIndexed { i, s -> BtManager.send(Proto.schedule(i, s) + term) }
        }
        render()
    }

    private fun actionLabel(a: String) = when {
        a == "on" -> "ON"
        a == "off" -> "OFF"
        a.startsWith("speed") -> "Speed ${a.removePrefix("speed")}"
        else -> a
    }

    private fun fmtTime(h: Int, m: Int): String {
        val ampm = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(h12, m, ampm)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
