package app.biblioteca

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ProgressBar
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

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
    /** Mentre scarica: la finestra con la barra (per riaprirla se si tocca di nuovo Aggiorna) e l'annullamento. */
    private var progress: AlertDialog? = null
    @Volatile private var cancelled = false

    /** L'ultima versione più nuova trovata su GitHub (per il pallino sull'omino), null se non c'è o non si sa. */
    var last: Release.Offer? = null
        private set

    @Suppress("DEPRECATION")
    fun installed(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    /** Chiede a GitHub l'ultima versione (fuori dal thread principale); [done] riceve l'offerta se è più nuova. */
    fun check(context: Context, done: (Release.Offer?) -> Unit) {
        val app = context.applicationContext
        Thread {
            val answer = runCatching { Release.parse(get("https://api.github.com/repos/$REPO/releases/latest")) }
            main.post {
                // senza rete resta quella già vista
                if (answer.isSuccess) last = answer.getOrNull()?.takeIf { Release.newer(it.version, installed(app)) }
                done(last)
            }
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

    /** Scarica [url] in [target], dicendo a [step] quanti byte sono arrivati e quanti sono in tutto (-1 se non si sa). */
    private fun download(url: String, target: File, step: (Long, Long) -> Unit): String? = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        try {
            when (val code = connection.responseCode) {
                200 -> {
                    target.parentFile?.mkdirs()
                    val total = connection.contentLengthLong
                    var done = 0L
                    var lastStep = 0L
                    connection.inputStream.use { input ->
                        target.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled) break
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastStep > 120) {
                                    lastStep = now
                                    step(done, total)
                                }
                            }
                        }
                    }
                    step(done, total)
                    when {
                        cancelled -> "annullato"
                        total > 0 && done < total -> "Lo scaricamento si è interrotto: controlla la rete."
                        else -> null
                    }
                }
                404 -> "Il file dell'aggiornamento non è su GitHub."
                else -> "GitHub ha risposto con l'errore $code."
            }
        } finally {
            connection.disconnect()
        }
    } catch (e: Exception) {
        "GitHub non risponde: controlla la rete."
    }

    fun start(activity: Activity, offer: Release.Offer) {
        if (busy) {
            // sta già scaricando: si rimostra la finestra, non si riparte
            progress?.takeIf { !it.isShowing }?.let { runCatching { it.show() } }
            return
        }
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
        cancelled = false
        val app = activity.applicationContext
        // la finestra con la barra: si vede che sta scaricando e quanto manca
        val ui = Ui(activity)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 1000
            progressTintList = ColorStateList.valueOf(ui.color(R.color.accent))
            indeterminateTintList = ColorStateList.valueOf(ui.color(R.color.accent))
        }
        val amount = ui.text("Mi collego a GitHub…", 14f, ui.color(R.color.muted))
        val box = ui.column().apply {
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(4))
            addView(bar, ui.lp(top = 4))
            addView(amount, ui.lp(top = 8))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Scarico la versione ${offer.version}")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Annulla") { _, _ -> cancelled = true }
            .show()
        progress = dialog
        fun mb(bytes: Long) = String.format(Locale.ITALIAN, "%.1f", bytes / 1_048_576.0)
        Thread {
            val file = File(app.cacheDir, "update/biblioteca.apk")
            file.delete()
            val error = download(offer.apk, file) { done, total ->
                main.post {
                    if (total > 0) {
                        bar.isIndeterminate = false
                        bar.progress = (done * 1000 / total).toInt()
                        amount.text = "${mb(done)} di ${mb(total)} MB · ${done * 100 / total}%"
                    } else {
                        amount.text = "${mb(done)} MB scaricati"
                    }
                }
            }
            activity.runOnUiThread {
                busy = false
                progress = null
                runCatching { dialog.dismiss() }
                if (cancelled) {
                    file.delete()
                    return@runOnUiThread
                }
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (error != null) {
                    AlertDialog.Builder(activity)
                        .setTitle("Aggiornamento non scaricato")
                        .setMessage("$error\n\nPuoi scaricarlo dal browser.")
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
