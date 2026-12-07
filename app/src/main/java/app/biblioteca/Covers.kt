package app.biblioteca

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Le copertine: scaricate una volta e tenute nella cache del telefono, così si vedono anche senza rete. Nel catalogo
 * c'è solo l'indirizzo dell'immagine, non l'immagine.
 */
object Covers {
    private val memory = LruCache<String, Bitmap>(120)
    private val failed = Collections.synchronizedSet(HashSet<String>())
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    private fun name(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    fun show(view: ImageView, url: String) {
        view.tag = url
        if (url.isEmpty()) {
            view.setImageResource(R.drawable.ic_book)
            return
        }
        memory.get(url)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageResource(R.drawable.ic_book)
        if (url in failed) return
        val dir = File(view.context.cacheDir, "covers")
        pool.execute {
            val file = File(dir, name(url))
            val bitmap = try {
                if (!file.exists()) download(url, file)
                BitmapFactory.decodeFile(file.path)
            } catch (e: Exception) {
                null
            }
            if (bitmap == null) failed.add(url) else memory.put(url, bitmap)
            main.post { if (view.tag == url && bitmap != null) view.setImageBitmap(bitmap) }
        }
    }

    private fun download(url: String, target: File) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 15_000
        try {
            if (connection.responseCode != 200) error("risposta ${connection.responseCode}")
            target.parentFile?.mkdirs()
            val part = File(target.path + ".part")
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            part.renameTo(target)
        } finally {
            connection.disconnect()
        }
    }
}
