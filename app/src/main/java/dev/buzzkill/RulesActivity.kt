package dev.buzzkill

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import dev.buzzkill.core.Watch

/**
 * The user's own watch rules: alert when a device advertises a name starting
 * with a prefix, a given service UUID, or a given Bluetooth SIG company ID.
 * Tap to edit, long-press to remove.
 */
class RulesActivity : Activity() {
    private lateinit var store: Store
    private lateinit var adapter: ArrayAdapter<String>
    private var rows: List<Watch> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1)
        val help = TextView(this).apply {
            text = "Service UUID and company ID rules work in the background scan. " +
                "Name prefix rules only work in the active scan: Android's hardware filters match whole names only."
            setPadding(0, 0, 0, 16)
        }
        val add = Button(this).apply { text = "Add rule"; setOnClickListener { edit(null) } }
        val list = ListView(this).apply {
            adapter = this@RulesActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let(::edit) }
            setOnItemLongClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let(::confirmRemove); true }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            addView(help); addView(add)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        render()
    }

    private fun render() {
        rows = store.rules
        adapter.clear()
        adapter.addAll(rows.map { w ->
            val where = if (w.background) "background + active" else "active scan only"
            "${w.name}\n   ${w.describe}  ·  $where"
        })
    }

    private fun edit(existing: Watch?) {
        val kinds = listOf(
            Watch.Kind.NAME_PREFIX to "Name prefix (e.g. ABC-)",
            Watch.Kind.SERVICE_UUID to "Service UUID (128-bit, or 16-bit like FFF0)",
            Watch.Kind.COMPANY_ID to "Company ID (e.g. 0x004C)",
        )
        val group = RadioGroup(this)
        kinds.forEachIndexed { i, (kind, label) ->
            group.addView(RadioButton(this).apply {
                id = i + 1
                text = label
                isChecked = (existing?.kind ?: Watch.Kind.NAME_PREFIX) == kind
            })
        }
        val label = EditText(this).apply { hint = "Label shown in alerts"; setText(existing?.name.orEmpty()) }
        val value = EditText(this).apply { hint = "Value to match"; setText(existing?.value.orEmpty()) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add rule" else "Edit rule")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 16, 48, 0)
                addView(group); addView(label); addView(value)
            })
            .setPositiveButton("Save") { _, _ ->
                val kind = kinds.getOrNull(group.checkedRadioButtonId - 1)?.first ?: return@setPositiveButton
                val rule = Watch.of(kind, label.text.toString(), value.text.toString())
                    ?: return@setPositiveButton toast("That value doesn't fit the rule type")
                val others = store.rules.filterNot { it == existing || it.key == rule.key }
                store.rules = others + rule
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(w: Watch) {
        AlertDialog.Builder(this).setTitle("Remove ${w.name}?")
            .setPositiveButton("Remove") { _, _ -> store.rules = store.rules - w; changed() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun changed() {
        Ble.restartIfMonitoring(this, store)
        ActiveScanService.reloadIfRunning(this)
        render()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
