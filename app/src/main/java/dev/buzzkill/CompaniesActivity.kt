package dev.buzzkill

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import dev.buzzkill.core.Company
import dev.buzzkill.core.CompanyDirectory
import dev.buzzkill.core.InventoryCsv
import dev.buzzkill.core.InventoryEntry

/**
 * Browse the Bluetooth SIG and IEEE OUI registries and build your own
 * manufacturer list. Tap a registry entry to add it; in "My list", tap to edit
 * the note or alert setting and long-press to remove. Bluetooth SIG entries
 * with "Alert when nearby" set are watched by the background scan.
 */
class CompaniesActivity : Activity() {
    private lateinit var store: Store
    private lateinit var info: TextView
    private lateinit var query: EditText
    private lateinit var sourceBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var adapter: ArrayAdapter<String>
    private var directory: CompanyDirectory? = null
    private var source: Company.Source? = null
    private var mine = false
    private var rows: List<Company> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        info = TextView(this)
        query = EditText(this).apply {
            hint = "Search name or ID (e.g. 0x004C, 00:1A:7D)"
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = render()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        sourceBtn = Button(this).apply { setOnClickListener { cycleSource() } }
        modeBtn = Button(this).apply { setOnClickListener { mine = !mine; render() } }
        val refreshBtn = Button(this).apply { text = "Download lists"; setOnClickListener { refresh() } }
        val exportBtn = Button(this).apply { text = "Export CSV"; setOnClickListener { export() } }
        val importBtn = Button(this).apply { text = "Import CSV"; setOnClickListener { pickImport() } }

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1)
        val list = ListView(this).apply {
            adapter = this@CompaniesActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let(::editEntry) }
            setOnItemLongClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let(::confirmRemove); true }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            addView(info)
            addView(LinearLayout(this@CompaniesActivity).apply {
                addView(refreshBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(exportBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(importBtn, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(LinearLayout(this@CompaniesActivity).apply {
                addView(modeBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(sourceBtn, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(query)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        CompanyRepo.load(this) { dir ->
            directory = dir
            if (dir == null) mine = true
            render()
        }
        render()
    }

    private fun cycleSource() {
        source = when (source) {
            null -> Company.Source.BLUETOOTH_SIG
            Company.Source.BLUETOOTH_SIG -> Company.Source.IEEE_OUI
            Company.Source.IEEE_OUI -> null
        }
        render()
    }

    private fun render() {
        val inv = store.inventory
        val inMine = inv.map { it.company.source to it.company.id }.toSet()
        val notes = inv.associate { (it.company.source to it.company.id) to it.note }
        val alerting = inv.filter { it.alert }.map { it.company.source to it.company.id }.toSet()
        val q = query.text.toString().trim().lowercase()

        rows = if (mine) {
            inv.map { it.company }.filter { c ->
                (source == null || c.source == source) &&
                    (q.isEmpty() || c.name.lowercase().contains(q) || c.id.lowercase().contains(q) ||
                        notes[c.source to c.id].orEmpty().lowercase().contains(q))
            }
        } else {
            directory?.search(q, source) ?: emptyList()
        }

        adapter.clear()
        adapter.addAll(rows.map { c ->
            val key = c.source to c.id
            val star = if (!mine && key in inMine) "★ " else ""
            val bell = if (key in alerting) "🔔 " else ""
            val note = notes[key]?.takeIf { it.isNotBlank() }?.let { "\n   $it" } ?: ""
            "$star$bell${c.name}\n   ${label(c.source)} ${c.id}$note"
        })

        modeBtn.text = if (mine) "Showing: my list (${inv.size}, ${store.watches.size} alerting)" else "Showing: registries"
        sourceBtn.text = "Source: " + (source?.let(::label) ?: "all")
        info.text = buildString {
            append(CompanyRepo.summary(this@CompaniesActivity))
            if (!mine) {
                append("\n${directory?.all?.size ?: 0} companies")
                if (rows.size >= 200) append(", showing first 200 matches")
            }
        }
    }

    private fun refresh() {
        info.text = "Downloading…"
        CompanyRepo.refresh(this) { dir, errors ->
            directory = dir
            if (errors.isNotEmpty()) toast("Some downloads failed:\n" + errors.joinToString("\n"))
            render()
        }
    }

    private fun editEntry(c: Company) {
        val existing = store.inventory.firstOrNull { it.company.source == c.source && it.company.id == c.id }
        val input = EditText(this).apply { hint = "Note, e.g. 2 units on bench B"; setText(existing?.note.orEmpty()) }
        val sig = c.source == Company.Source.BLUETOOTH_SIG
        val alert = CheckBox(this).apply {
            text = if (sig) "Alert when a device from this maker is nearby"
                else "No alerts for OUI entries (most BLE devices use random addresses); add a watch rule instead"
            isEnabled = sig
            isChecked = sig && existing?.alert == true
        }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add to my list" else "Edit entry")
            .setMessage("${c.name}\n${label(c.source)} ${c.id}")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 0, 48, 0)
                addView(input); addView(alert)
            })
            .setPositiveButton("Save") { _, _ ->
                val others = store.inventory.filterNot { it.company.source == c.source && it.company.id == c.id }
                store.inventory = others + InventoryEntry(c, input.text.toString().trim(), alert.isChecked)
                ActiveScanService.reloadIfRunning(this)
                if (store.monitoring) Ble.restartIfMonitoring(this, store)
                else if (alert.isChecked && !ActiveScanService.running) toast("Start monitoring or the active scan on the main screen to get alerts")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(c: Company) {
        if (store.inventory.none { it.company.source == c.source && it.company.id == c.id }) return
        AlertDialog.Builder(this).setTitle("Remove ${c.name} from my list?")
            .setPositiveButton("Remove") { _, _ ->
                store.inventory = store.inventory.filterNot { it.company.source == c.source && it.company.id == c.id }
                Ble.restartIfMonitoring(this, store)
                ActiveScanService.reloadIfRunning(this)
                render()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun export() {
        val inv = store.inventory
        if (inv.isEmpty()) return toast("Your list is empty")
        val csv = InventoryCsv.format(inv)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "BuzzKill manufacturer list")
            putExtra(Intent.EXTRA_TEXT, csv)
        }, "Export list"))
    }

    private fun pickImport() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // CSV files turn up under several types depending on the app that saved them.
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/csv", "application/vnd.ms-excel"))
        }
        try { startActivityForResult(pick, REQ_IMPORT) } catch (e: Exception) { toast("No file picker available") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val text = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }?.takeIf { it.size <= MAX_IMPORT_BYTES }?.toString(Charsets.UTF_8)
        } catch (e: Exception) { null } ?: return toast("Couldn't read that file (or it's over 1 MB)")
        confirmImport(text)
    }

    private fun confirmImport(text: String) {
        val dir = directory
        val result = InventoryCsv.parse(text) { source, id ->
            when (source) {
                Company.Source.BLUETOOTH_SIG -> dir?.bySigId(id.removePrefix("0x").toInt(16))?.name
                Company.Source.IEEE_OUI -> dir?.byAddress("$id:00:00:00")?.name
            }
        }
        if (result.entries.isEmpty()) {
            return toast("Nothing to import" + result.skipped.take(3).joinToString("") { "\n$it" })
        }
        val existing = store.inventory.map { it.key }.toSet()
        val updated = result.entries.count { it.key in existing }
        val alerts = result.entries.count { it.alert }
        val msg = buildString {
            append("${result.entries.size} entries: ${result.entries.size - updated} new, $updated replacing existing ones")
            append("\n$alerts with alerts on")
            if (result.skipped.isNotEmpty()) {
                append("\n\nSkipped ${result.skipped.size}:\n")
                append(result.skipped.take(5).joinToString("\n"))
                if (result.skipped.size > 5) append("\n…")
            }
        }
        AlertDialog.Builder(this).setTitle("Import manufacturer list?").setMessage(msg)
            .setPositiveButton("Import") { _, _ ->
                store.inventory = InventoryCsv.merge(store.inventory, result.entries)
                Ble.restartIfMonitoring(this, store)
                ActiveScanService.reloadIfRunning(this)
                mine = true
                render()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun label(s: Company.Source) = when (s) {
        Company.Source.BLUETOOTH_SIG -> "BT SIG"
        Company.Source.IEEE_OUI -> "OUI"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_IMPORT = 1
        private const val MAX_IMPORT_BYTES = 1_000_000
    }
}
