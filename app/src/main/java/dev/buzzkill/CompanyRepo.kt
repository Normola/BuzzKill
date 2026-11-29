package dev.buzzkill

import android.content.Context
import dev.buzzkill.core.CompanyDirectory
import dev.buzzkill.core.CompanyParsers
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Downloads the public Bluetooth SIG and IEEE OUI lists on request and caches
 * them in app storage. Nothing is bundled, so the lists are always current.
 */
object CompanyRepo {
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var cached: CompanyDirectory? = null

    private fun sigFile(ctx: Context) = File(ctx.filesDir, "company_identifiers.yaml")
    private fun ouiFile(ctx: Context) = File(ctx.filesDir, "oui.csv")

    fun hasLists(ctx: Context) = sigFile(ctx).exists() || ouiFile(ctx).exists()

    fun summary(ctx: Context): String {
        fun f(file: File, label: String) =
            if (file.exists()) "$label: ${java.text.DateFormat.getDateInstance().format(file.lastModified())}" else "$label: not downloaded"
        return f(sigFile(ctx), "Bluetooth SIG") + "  ·  " + f(ouiFile(ctx), "IEEE OUI")
    }

    /** Loads from cache on a background thread. Returns null if nothing is cached. */
    fun load(ctx: Context, done: (CompanyDirectory?) -> Unit) {
        cached?.let { return done(it) }
        io.execute {
            val dir = if (hasLists(ctx)) parse(ctx) else null
            cached = dir
            post(ctx) { done(dir) }
        }
    }

    /** Downloads both lists, then reparses. Reports per-list failures. */
    fun refresh(ctx: Context, done: (CompanyDirectory?, List<String>) -> Unit) {
        io.execute {
            val errors = mutableListOf<String>()
            for ((url, file) in listOf(CompanyParsers.SIG_URL to sigFile(ctx), CompanyParsers.OUI_URL to ouiFile(ctx))) {
                try { download(url, file) } catch (e: Exception) { errors += "${URL(url).host}: ${e.message}" }
            }
            val dir = if (hasLists(ctx)) parse(ctx) else null
            cached = dir
            post(ctx) { done(dir, errors) }
        }
    }

    private fun parse(ctx: Context): CompanyDirectory {
        val sig = sigFile(ctx).takeIf { it.exists() }?.let { CompanyParsers.parseSig(it.readText()) } ?: emptyList()
        val oui = ouiFile(ctx).takeIf { it.exists() }?.let { CompanyParsers.parseOui(it.readText()) } ?: emptyList()
        return CompanyDirectory(sig + oui)
    }

    private fun download(url: String, dest: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "BuzzKill")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val tmp = File(dest.parentFile, dest.name + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(dest)) error("could not save ${dest.name}")
        } finally {
            conn.disconnect()
        }
    }

    private fun post(ctx: Context, block: () -> Unit) =
        android.os.Handler(ctx.mainLooper).post(block)
}
