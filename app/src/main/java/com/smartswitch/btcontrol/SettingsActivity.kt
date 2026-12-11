package com.smartswitch.btcontrol

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial

class SettingsActivity : AppCompatActivity() {

    private class Row(val view: View, val name: EditText, val type: Spinner, val on: EditText,
                      val off: EditText, val speeds: EditText, val speedsBox: View, val old: SwitchItem?)

    private val types = listOf("light", "fan", "socket")
    private val typeLabels = listOf("Light", "Fan", "Socket")
    private val rows = mutableListOf<Row>()
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val tb = findViewById<MaterialToolbar>(R.id.toolbar)
        tb.setNavigationOnClickListener { finish() }
        tb.inflateMenu(R.menu.settings_menu)
        tb.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_save -> save()
                R.id.action_reset -> confirmReset()
            }
            true
        }

        list = findViewById(R.id.listItems)
        Config.loadItems(this).forEach { addRow(it) }

        findViewById<MaterialButton>(R.id.btnAdd).setOnClickListener {
            val n = rows.size + 1
            addRow(SwitchItem("Switch $n", "light", "", ""))
        }
        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener { save() }

        findViewById<RadioGroup>(R.id.rgTerm).check(
            when (Config.terminator(this)) { "none" -> R.id.rbNone; "rn" -> R.id.rbRN; else -> R.id.rbN }
        )
        findViewById<EditText>(R.id.edtAllOn).setText(Config.allOnCmd(this))
        findViewById<EditText>(R.id.edtAllOff).setText(Config.allOffCmd(this))
        findViewById<EditText>(R.id.edtStatus).setText(Config.statusCmd(this))
        findViewById<SwitchMaterial>(R.id.swAuto).isChecked = Config.autoReconnect(this)
        findViewById<SwitchMaterial>(R.id.swVibrate).isChecked = Config.vibrate(this)
        findViewById<SwitchMaterial>(R.id.swTerminal).isChecked = Config.showTerminal(this)
    }

    private fun addRow(item: SwitchItem?) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_setting, list, false)
        val row = Row(
            v, v.findViewById(R.id.edtName), v.findViewById(R.id.spType), v.findViewById(R.id.edtOn),
            v.findViewById(R.id.edtOff), v.findViewById(R.id.edtSpeeds), v.findViewById(R.id.tilSpeeds), item
        )
        row.type.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, typeLabels)
        row.type.setSelection(types.indexOf(item?.type ?: "light").coerceAtLeast(0))
        row.type.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                row.speedsBox.visibility = if (types[pos] == "fan") View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        row.name.setText(item?.name ?: "")
        row.on.setText(item?.onCmd ?: "")
        row.off.setText(item?.offCmd ?: "")
        row.speeds.setText(item?.speedCmds ?: "")
        row.speedsBox.visibility = if (item?.type == "fan") View.VISIBLE else View.GONE

        v.findViewById<ImageButton>(R.id.btnDelete).setOnClickListener {
            list.removeView(v); rows.remove(row)
        }
        rows.add(row)
        list.addView(v)
    }

    private fun save() {
        val items = mutableListOf<SwitchItem>()
        for (r in rows) {
            val name = r.name.text.toString().trim()
            val on = r.on.text.toString()
            val off = r.off.text.toString()
            if (name.isEmpty()) { r.name.error = "Required"; r.name.requestFocus(); return }
            if (on.isEmpty() && off.isEmpty()) { r.on.error = "Enter ON or OFF command"; r.on.requestFocus(); return }
            val type = types[r.type.selectedItemPosition]
            items.add(
                SwitchItem(
                    name, type, on, off,
                    if (type == "fan") r.speeds.text.toString().replace(" ", "") else "",
                    r.old?.state ?: false, r.old?.speed ?: 0
                )
            )
        }
        if (items.isEmpty()) { toast("Add at least one switch"); return }

        val term = when (findViewById<RadioGroup>(R.id.rgTerm).checkedRadioButtonId) {
            R.id.rbNone -> "none"; R.id.rbRN -> "rn"; else -> "n"
        }
        Config.saveItems(this, items)
        Config.saveGlobal(
            this, term,
            findViewById<EditText>(R.id.edtAllOn).text.toString(),
            findViewById<EditText>(R.id.edtAllOff).text.toString(),
            findViewById<EditText>(R.id.edtStatus).text.toString(),
            findViewById<SwitchMaterial>(R.id.swAuto).isChecked,
            findViewById<SwitchMaterial>(R.id.swVibrate).isChecked,
            findViewById<SwitchMaterial>(R.id.swTerminal).isChecked
        )
        toast("Saved")
        finish()
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Reset to default?")
            .setMessage("3 lights (A/a, B/b, C/c) + fan (D/d, speeds 1–5). Your custom names and commands will be removed.")
            .setPositiveButton("Reset") { _, _ ->
                Config.resetAll(this)
                toast("Reset done")
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
