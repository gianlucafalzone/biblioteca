package app.biblioteca

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * All'avvio: la chiave di Google Books e le intestazioni con cui Google riconosce l'app (nome del pacchetto e
 * impronta SHA-1 della firma), che servono se nella console di Google la chiave è limitata alle app Android.
 */
object Setup {
    @Volatile private var done = false

    fun init(context: Context) {
        if (done) return
        done = true
        Lookup.key = BuildConfig.BOOKS_KEY
        val sha1 = runCatching { certificateSha1(context) }.getOrNull() ?: return
        Lookup.androidHeaders = mapOf("X-Android-Package" to context.packageName, "X-Android-Cert" to sha1)
    }

    @Suppress("DEPRECATION")
    private fun certificateSha1(context: Context): String? {
        val pm = context.packageManager
        val signature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
        } ?: return null
        return MessageDigest.getInstance("SHA-1").digest(signature.toByteArray()).joinToString("") { "%02X".format(it) }
    }
}
