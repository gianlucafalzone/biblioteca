package app.biblioteca

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

/**
 * Il QR del sito del catalogo comune (Telefoni › Aggiungi), letto dall'app: dentro c'è il link
 * biblioteca://collega?server=…&chiave=…, che torna al menu (MenuActivity) per collegare il telefono.
 * Gli altri QR non contano. «Scrivi a mano» torna al menu senza link (RESULT_FIRST_USER).
 */
class QrActivity : ComponentActivity() {
    private lateinit var ui: Ui
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    @Volatile private var done = false

    private val analysisThread = Executors.newSingleThreadExecutor()
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    )

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera()
        else status.text = "Senza il permesso della fotocamera non posso leggere il QR: tocca «Scrivi a mano»."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        ui.edgeToEdge()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(ui.match, ui.match))

        // il riquadro dove mettere il QR
        val frame = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = ui.dpf(20f)
                setStroke(ui.dp(3), ui.color(R.color.accent))
            }
        }
        root.addView(frame, FrameLayout.LayoutParams(ui.dp(240), ui.dp(240), Gravity.CENTER).apply { bottomMargin = ui.dp(80) })

        val top = ui.row().apply { setBackgroundColor(0x66000000) }
        top.addView(ui.iconButton(R.drawable.ic_back, 0xFFFFFFFF.toInt(), null) { finish() })
        top.addView(ui.text("Collega al catalogo comune", 19f, 0xFFFFFFFF.toInt(), bold = true),
            LinearLayout.LayoutParams(0, ui.wrap, 1f).apply { leftMargin = ui.dp(8) })
        root.addView(top, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.TOP))

        val panel = ui.column().apply { background = ui.rounded(ui.color(R.color.card), 24) }
        status = ui.text("Sul computer apri il sito del catalogo comune › Telefoni › Aggiungi, e inquadra il QR che compare.",
            14f, ui.color(R.color.muted))
        panel.addView(status, ui.lp())
        panel.addView(ui.chip("Scrivi a mano indirizzo e chiave", ui.color(R.color.accent_text), ui.color(R.color.selected)) {
            setResult(RESULT_FIRST_USER)
            finish()
        }, LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { topMargin = ui.dp(12) })
        root.addView(panel, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.BOTTOM))

        setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (statusBar, navBar) = ui.bars(insets)
            top.setPadding(ui.dp(8), ui.dp(6) + statusBar, ui.dp(8), ui.dp(6))
            panel.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16) + navBar)
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    override fun onDestroy() {
        super.onDestroy()
        scanner.close()
        analysisThread.shutdown()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            val previewUse = Preview.Builder().build()
            previewUse.setSurfaceProvider(preview.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                ).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisThread) { analyze(it) }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, analysis)
            }.onFailure { status.text = "Non riesco ad aprire la fotocamera: tocca «Scrivi a mano»." }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null || done) {
            proxy.close()
            return
        }
        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { codes ->
                val values = codes.mapNotNull { it.rawValue }
                val link = values.firstOrNull { it.startsWith("biblioteca://collega") }
                when {
                    link != null -> found(link)
                    values.isNotEmpty() -> status.text = "Questo QR non è quello del catalogo comune: inquadra quello " +
                        "della pagina Telefoni del sito."
                }
            }
            .addOnCompleteListener { proxy.close() }
    }

    private fun found(link: String) {
        if (done) return
        done = true
        @Suppress("DEPRECATION")
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        setResult(RESULT_OK, Intent().setData(Uri.parse(link)))
        finish()
    }
}
