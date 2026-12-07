package app.biblioteca

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * La foto del frontespizio (la pagina interna col titolo) per i libri senza ISBN: ML Kit legge il testo sul
 * telefono, senza rete; l'app propone titolo, autore, editore e anno (TitlePage) e si correggono toccando le righe
 * lette. «Usa questi dati» li passa alla scheda del libro.
 */
class OcrActivity : ComponentActivity() {

    companion object {
        const val TITLE = "title"
        const val AUTHORS = "authors"
        const val PUBLISHER = "publisher"
        const val YEAR = "year"
    }

    private lateinit var ui: Ui
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var shoot: TextView
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var torch = false
    private var busy = false
    /** Il punto toccato per mettere a fuoco: lo scatto rimette a fuoco lì (altrimenti al centro). */
    private var touched: androidx.camera.core.MeteringPoint? = null
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Senza il permesso della fotocamera non posso leggere il frontespizio."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        showCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        recognizer.close()
    }

    private fun showCamera() {
        ui.edgeToEdge()
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF000000.toInt()))
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        // un tocco sulla pagina mette a fuoco lì
        preview.setOnTouchListener { view, event ->
            if (event.action == android.view.MotionEvent.ACTION_UP) {
                touched = preview.meteringPointFactory.createPoint(event.x, event.y)
                focus(touched!!)
                view.performClick()
            }
            true
        }
        root.addView(preview, FrameLayout.LayoutParams(ui.match, ui.match))

        val top = ui.row().apply { setBackgroundColor(0x66000000) }
        top.addView(ui.iconButton(R.drawable.ic_back, 0xFFFFFFFF.toInt(), null) { finish() })
        top.addView(ui.text("Frontespizio", 19f, 0xFFFFFFFF.toInt(), bold = true), LinearLayout.LayoutParams(0, ui.wrap, 1f).apply {
            leftMargin = ui.dp(8)
        })
        top.addView(ui.iconButton(R.drawable.ic_flash, 0xFFFFFFFF.toInt(), null) {
            torch = !torch
            camera?.cameraControl?.enableTorch(torch)
        })
        root.addView(top, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.TOP))

        val panel = ui.column().apply { background = ui.rounded(ui.color(R.color.card), 24) }
        status = ui.text("Inquadra il frontespizio (la pagina interna col titolo) o la copertina, tutta e dritta. " +
            "Tocca la scritta per mettere a fuoco e tieni fermo il telefono.", 14f, ui.color(R.color.muted))
        panel.addView(status, ui.lp())
        shoot = ui.button("Scatta e leggi") { take() }
        panel.addView(shoot, ui.lp(top = 12))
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

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val cameras = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = cameras
            val previewUse = Preview.Builder().build()
            previewUse.setSurfaceProvider(preview.surfaceProvider)
            // una foto di qualità da circa 8 megapixel: anche le scritte piccole (autore, editore) si leggono bene
            val photo = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(3264, 2448), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                ).build())
                .build()
            capture = photo
            runCatching {
                cameras.unbindAll()
                camera = cameras.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, photo)
            }.onFailure { status.text = "Non riesco ad aprire la fotocamera." }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Mette a fuoco (e regola la luce) su un punto; [then] dopo, anche se non ci riesce. */
    private fun focus(point: androidx.camera.core.MeteringPoint, then: (() -> Unit)? = null) {
        val control = camera?.cameraControl
        if (control == null) {
            then?.invoke()
            return
        }
        val action = androidx.camera.core.FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val future = control.startFocusAndMetering(action)
        if (then != null) future.addListener({ then() }, ContextCompat.getMainExecutor(this))
    }

    private fun take() {
        if (capture == null || busy) return
        busy = true
        status.text = "Metto a fuoco…"
        // prima la messa a fuoco (dove si è toccato, o al centro), poi la foto
        val point = touched ?: preview.meteringPointFactory.createPoint(preview.width / 2f, preview.height / 2f)
        focus(point) { shootNow() }
    }

    private fun shootNow() {
        val photo = capture ?: return
        status.text = "Leggo il testo…"
        photo.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rotation = image.imageInfo.rotationDegrees
                val bitmap = runCatching { image.toBitmap() }.getOrNull()
                image.close()
                if (bitmap == null) {
                    failed()
                    return
                }
                recognizer.process(InputImage.fromBitmap(bitmap, rotation))
                    .addOnSuccessListener { text ->
                        val lines = text.textBlocks.flatMap { block ->
                            block.lines.map { line ->
                                val box = line.boundingBox
                                TitlePage.Line(line.text, box?.top ?: 0, box?.height() ?: 0)
                            }
                        }
                        if (TitlePage.useful(lines).isEmpty()) failed() else showResult(lines)
                    }
                    .addOnFailureListener { failed() }
            }

            override fun onError(exception: ImageCaptureException) = failed()
        })
    }

    private fun failed() {
        busy = false
        status.text = "Non ho letto niente. Più luce (c'è la torcia in alto), pagina tutta dentro, telefono fermo: riprova."
    }

    /** Le proposte da correggere e le righe lette, ognuna da usare come titolo, autore, editore o anno. */
    private fun showResult(lines: List<TitlePage.Line>) {
        provider?.unbindAll()
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(ui.color(R.color.bg)))
        val guess = TitlePage.guess(lines)
        val (page, bar, _) = ui.pageWithBar("Dal frontespizio", "Controlla: tocca una riga letta per usarla")
        val card = ui.card(page.body, "Dati proposti")
        val title = ui.field(card, "Titolo", guess.title)
        val authors = ui.field(card, "Autori", guess.authors)
        val publisher = ui.field(card, "Editore", guess.publisher)
        val year = ui.field(card, "Anno", guess.year, number = true)
        card.addView(View(this), ui.lp(height = ui.dp(8)))

        val read = ui.card(page.body, "Righe lette")
        TitlePage.useful(lines).forEachIndexed { i, line ->
            ui.menuRow(read, line.text, "Tocca per usarla", R.drawable.ic_book, divider = i > 0) {
                use(line.text, title, authors, publisher, year)
            }
        }

        val again = ui.chip("Rifai la foto", ui.color(R.color.accent_text), ui.color(R.color.selected)) {
            busy = false
            showCamera()
        }.apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        bar.addView(again, LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { rightMargin = ui.dp(10) })
        bar.addView(ui.button("Usa questi dati") {
            setResult(RESULT_OK, Intent()
                .putExtra(TITLE, title.text.toString().trim())
                .putExtra(AUTHORS, authors.text.toString().trim())
                .putExtra(PUBLISHER, publisher.text.toString().trim())
                .putExtra(YEAR, year.text.toString().trim()))
            finish()
        }, LinearLayout.LayoutParams(0, ui.wrap, 1f))
    }

    private fun use(text: String, title: EditText, authors: EditText, publisher: EditText, year: EditText) {
        val choices = arrayOf("Titolo", "Aggiungi al titolo", "Autori", "Editore", "Anno")
        AlertDialog.Builder(this)
            .setTitle(text)
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> title.setText(TitlePage.sentence(text))
                    1 -> title.setText(listOf(title.text.toString().trim(), TitlePage.sentence(text).replaceFirstChar { it.lowercase() })
                        .filter { it.isNotEmpty() }.joinToString(" "))
                    2 -> authors.setText(TitlePage.names(text))
                    3 -> publisher.setText(TitlePage.names(text))
                    4 -> year.setText(Regex("\\d{4}").find(text)?.value ?: text)
                }
            }
            .show()
    }
}
