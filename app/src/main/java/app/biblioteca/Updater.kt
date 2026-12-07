package app.biblioteca

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * L'aggiornamento dell'app dalle release di GitHub (il repository è pubblico, non serve nessun login): l'app guarda
 * se c'è una versione più nuova della sua, la scarica e apre «Installa» di Android. La prima volta Android chiede di
 * permettere a Biblioteca di installare app; se qualcosa non va resta il browser.
 */
object Updater {
    const val REPO = "gianlucafalzone/biblioteca"
    /** La pagina da cui scaricare l'ultima versione col browser (anche per installarla la prima volta). */
    const val PAGE = "https://github.com/$REPO/releases/latest"

    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    @Suppress("DEPRECATION")
    fun installed(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    /** Chiede a GitHub l'ultima versione (fuori dal thread principale); [done] riceve l'offerta se è più nuova. */
    fun check(context: Context, done: (Release.Offer?) -> Unit) {
        val app = context.applicationContext
        Thread {
            val offer = runCatching { Release.parse(get("https://api.github.com/repos/$REPO/releases/latest")) }.getOrNull()
            main.post { done(offer?.takeIf { Release.newer(it.version, installed(app)) }) }
        }.start()
    }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (connection.responseCode != 200) error("risposta ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun browser(activity: Activity, url: String = PAGE) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    fun start(activity: Activity, offer: Release.Offer) {
        if (busy) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle("Aggiornare dall'app")
                .setMessage("Una volta sola: nella pagina che si apre attiva «Consenti da questa fonte», poi torna qui e " +
                    "tocca di nuovo Aggiorna. Da lì in poi l'aggiornamento si installa con un tocco.")
                .setPositiveButton("Apri") { _, _ ->
                    runCatching {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")))
                    }.onFailure { browser(activity, offer.apk) }
                }
                .setNeutralButton("Dal browser") { _, _ -> browser(activity, offer.apk) }
                .setNegativeButton("Annulla", null)
                .show()
            return
        }
        busy = true
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Scarico la versione ${offer.version}")
            .setMessage("Un momento…")
            .setCancelable(false)
            .show()
        val app = activity.applicationContext
        Thread {
            val file = File(app.cacheDir, "update/biblioteca.apk")
            val ok = runCatching {
                file.parentFile?.mkdirs()
                val connection = URL(offer.apk).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                try {
                    if (connection.responseCode != 200) error("risposta ${connection.responseCode}")
                    connection.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                } finally {
                    connection.disconnect()
                }
            }.isSuccess
            activity.runOnUiThread {
                busy = false
                runCatching { dialog.dismiss() }
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!ok) {
                    AlertDialog.Builder(activity)
                        .setTitle("Aggiornamento non scaricato")
                        .setMessage("Controlla la rete. Puoi anche scaricarlo dal browser.")
                        .setPositiveButton("Dal browser") { _, _ -> browser(activity, offer.apk) }
                        .setNegativeButton("Annulla", null)
                        .show()
                    return@runOnUiThread
                }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }.onFailure { browser(activity, offer.apk) }
            }
        }.start()
    }
}

/** La release di GitHub, senza Android (si prova nei test). */
object Release {
    data class Offer(val version: String, val apk: String)

    /** «1.12» è più nuova di «1.9». */
    fun newer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** L'offerta dalla risposta di GitHub (releases/latest): tag «biblioteca-12» → versione 1.12, e il file .apk. */
    fun parse(json: String): Offer? {
        val release = JSONObject(json)
        val number = release.optString("tag_name").substringAfterLast('-').toIntOrNull() ?: return null
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("name").endsWith(".apk")) return Offer("1.$number", asset.optString("browser_download_url"))
        }
        return null
    }
}
