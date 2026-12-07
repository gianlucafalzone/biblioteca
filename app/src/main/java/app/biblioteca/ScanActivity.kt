package app.biblioteca

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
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
 * La fotocamera che legge il codice a barre sul retro dei libri (ML Kit, sul telefono, senza rete).
 *
 * Normale: letto il codice, l'app cerca il libro online e apre la scheda da controllare e salvare.
 * Raffica: ogni libro nuovo si salva subito con il prossimo numero di inventario e la collocazione scritta in basso,
 * e la fotocamera resta pronta per il successivo; i dati si cercano intanto online (senza rete il libro resta «da
 * completare»). Un libro già in catalogo chiede sempre se aggiungere un'altra copia.
 */
class ScanActivity : ComponentActivity() {

    private lateinit var ui: Ui
    private lateinit var db: Db
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var recent: LinearLayout
    private lateinit var shelf: EditText
    private lateinit var burstChip: TextView
    private var camera: Camera? = null
    private var torch = false

    /** Mentre si gestisce un codice (finestra aperta, ricerca, scheda) la fotocamera non ne legge altri. */
    @Volatile private var paused = false
    private var lastCode = ""
    private var lastSeen = 0L

    private val analysisThread = Executors.newSingleThreadExecutor()
    private val io = Executors.newSingleThreadExecutor()
    private val net = Executors.newFixedThreadPool(2)
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13).build()
    )
    private val prefs by lazy { getSharedPreferences("scansione", MODE_PRIVATE) }
    private var tone: ToneGenerator? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera()
        else status.text = "Senza il permesso della fotocamera non posso leggere i codici. Puoi scrivere l'ISBN a mano."
    }

    private var burst: Boolean
        get() = prefs.getBoolean("raffica", false)
        set(value) {
            prefs.edit().putBoolean("raffica", value).apply()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = Db.get(this)
        Setup.init(this)
        ui.edgeToEdge()
        tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70) }.getOrNull()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(ui.match, ui.match))

        // il riquadro dove mettere il codice
        val frame = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = ui.dpf(16f)
                setStroke(ui.dp(3), 0xCCFFFFFF.toInt())
            }
        }
        root.addView(frame, FrameLayout.LayoutParams(ui.dp(280), ui.dp(150), Gravity.CENTER).apply { bottomMargin = ui.dp(140) })

        // in alto: indietro, titolo, torcia
        val top = ui.row().apply { setBackgroundColor(0x66000000) }
        top.addView(ui.iconButton(R.drawable.ic_back, 0xFFFFFFFF.toInt(), null) { finish() })
        top.addView(ui.text("Scansiona", 19f, 0xFFFFFFFF.toInt(), bold = true), LinearLayout.LayoutParams(0, ui.wrap, 1f).apply {
            leftMargin = ui.dp(8)
        })
        top.addView(ui.iconButton(R.drawable.ic_flash, 0xFFFFFFFF.toInt(), null) {
            torch = !torch
            camera?.cameraControl?.enableTorch(torch)
        })
        root.addView(top, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.TOP))

        // in basso: collocazione, raffica, stato, ultimi letti
        val panel = ui.column().apply {
            background = ui.rounded(ui.color(R.color.card), 24)
        }
        val shelfRow = ui.row()
        shelfRow.addView(ui.text("Collocazione", 14f, ui.color(R.color.muted)), LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply {
            rightMargin = ui.dp(10)
        })
        shelf = EditText(this).apply {
            setText(prefs.getString("collocazione", ""))
            hint = "es. B3, Narrativa…"
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setTextColor(ui.color(R.color.ink))
            setHintTextColor(ui.color(R.color.muted))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("collocazione", s.toString().trim()).apply()
                }
            })
        }
        shelfRow.addView(shelf, LinearLayout.LayoutParams(0, ui.wrap, 1f))
        panel.addView(shelfRow, ui.lp())

        val modeRow = ui.row()
        burstChip = ui.chip("", ui.color(R.color.on_header), ui.color(R.color.header_end)) {
            burst = !burst
            showMode()
        }
        modeRow.addView(burstChip)
        modeRow.addView(ui.chip("Scrivi l'ISBN", ui.color(R.color.accent_text), ui.color(R.color.selected)) { typeIsbn() },
            LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { leftMargin = ui.dp(8) })
        // un libro vecchio senza codice: la foto del frontespizio
        modeRow.addView(ui.chip("Senza ISBN", ui.color(R.color.accent_text), ui.color(R.color.selected)) {
            paused = true
            BookActivity.openNew(this, "", null, shelf.text.toString().trim(), titlePage = true)
        }, LinearLayout.LayoutParams(ui.wrap, ui.wrap).apply { leftMargin = ui.dp(8) })
        // su un telefono stretto le etichette scorrono di lato
        panel.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(modeRow)
        }, ui.lp(top = 8))

        status = ui.text("", 14f, ui.color(R.color.muted))
        panel.addView(status, ui.lp(top = 10))
        recent = ui.column()
        panel.addView(recent, ui.lp(top = 4))
        root.addView(panel, FrameLayout.LayoutParams(ui.match, ui.wrap, Gravity.BOTTOM))

        setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (statusBar, navBar) = ui.bars(insets)
            val ime = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
                insets.getInsets(android.view.WindowInsets.Type.ime()).bottom else 0
            top.setPadding(ui.dp(8), ui.dp(6) + statusBar, ui.dp(8), ui.dp(6))
            panel.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16) + maxOf(navBar, ime))
            insets
        }
        showMode()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun showMode() {
        burstChip.text = if (burst) "Raffica: sì" else "Raffica: no"
        status.text = if (burst) "Inquadra un libro dopo l'altro: ognuno si salva da solo col prossimo numero di inventario."
        else "Inquadra il codice a barre sul retro del libro."
    }

    override fun onResume() {
        super.onResume()
        paused = false
        lastCode = ""
        showMode()
    }

    override fun onDestroy() {
        super.onDestroy()
        scanner.close()
        analysisThread.shutdown()
        tone?.release()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            val previewUse = Preview.Builder().build()
            previewUse.setSurfaceProvider(preview.surfaceProvider)
            // 1280×720: i codici piccoli si leggono anche un po' da lontano, senza rallentare
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                ).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisThread) { analyze(it) }
            runCatching {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, analysis)
            }.onFailure { status.text = "Non riesco ad aprire la fotocamera. Puoi scrivere l'ISBN a mano." }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null || paused) {
            proxy.close()
            return
        }
        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { codes ->
                codes.firstNotNullOfOrNull { c -> c.rawValue?.takeIf { Isbn.isBook(it) } }?.let { seen(it) }
            }
            .addOnCompleteListener { proxy.close() }
    }

    /** Un codice letto: lo stesso libro ancora inquadrato non conta di nuovo finché non si toglie per 2 secondi. */
    private fun seen(code: String) {
        if (paused) return
        val now = SystemClock.elapsedRealtime()
        val same = code == lastCode && now - lastSeen < 2000
        lastSeen = now
        if (same) return
        lastCode = code
        beep()
        handle(code)
    }

    private fun beep() {
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        @Suppress("DEPRECATION")
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun handle(code: String) {
        paused = true
        io.execute {
            val book = db.bookByIsbn(code)
            val copies = book?.let { db.copiesOf(it.id) }.orEmpty()
            runOnUiThread {
                when {
                    book != null -> already(book, copies)
                    burst -> saveInBurst(code)
                    else -> lookupAndOpen(code)
                }
            }
        }
    }

    private fun resume() {
        paused = false
        showMode()
    }

    /** Già in catalogo: un'altra copia, la scheda, o niente. */
    private fun already(book: Book, copies: List<Copy>) {
        val numbers = copies.map { it.inventory }.filter { it.isNotBlank() }
        val message = buildString {
            append(book.title.ifBlank { "ISBN ${book.isbn} (da completare)" })
            if (book.authors.isNotBlank()) append("\n").append(book.authors)
            append("\n\n")
            append(when (copies.size) {
                0 -> "Nessuna copia."
                1 -> "1 copia"
                else -> "${copies.size} copie"
            })
            if (numbers.isNotEmpty()) append(": inventario ").append(numbers.joinToString(", "))
            val shelves = copies.map { it.shelf }.filter { it.isNotBlank() }.distinct()
            if (shelves.isNotEmpty()) append(" · ").append(shelves.joinToString(", "))
        }
        AlertDialog.Builder(this)
            .setTitle("Già in catalogo")
            .setMessage(message)
            .setPositiveButton("Aggiungi una copia") { _, _ -> addCopy(book) }
            .setNeutralButton("Apri la scheda") { _, _ -> BookActivity.open(this, book.id) }
            .setNegativeButton("Niente") { _, _ -> resume() }
            .setOnCancelListener { resume() }
            .show()
    }

    private fun addCopy(book: Book) {
        val place = shelf.text.toString().trim()
        io.execute {
            val number = db.nextInventory(MainActivity.inventoryStart(this))
            db.save(Copy(bookId = book.id, inventory = number, shelf = place))
            runOnUiThread {
                addRecent("Inv. $number · altra copia", book.title.ifBlank { "ISBN ${book.isbn}" }, book.id)
                resume()
            }
        }
    }

    /** Raffica: il libro si salva subito, i dati si cercano mentre si passa al successivo. */
    private fun saveInBurst(code: String) {
        val place = shelf.text.toString().trim()
        io.execute {
            val book = db.save(Book(isbn = code))
            val number = db.nextInventory(MainActivity.inventoryStart(this))
            db.save(Copy(bookId = book.id, inventory = number, shelf = place))
            runOnUiThread {
                val line = addRecent("Inv. $number · ISBN $code", "Cerco i dati…", book.id)
                resume()
                net.execute {
                    val result = Lookup.find(code)
                    val info = result.info
                    if (info != null) io.execute { db.book(book.id)?.let { db.save(it.with(info, overwrite = false)) } }
                    runOnUiThread {
                        line.text = when {
                            info != null -> info.title
                            result.offline -> "Senza rete: da completare"
                            else -> "Non trovato online: da completare a mano"
                        }
                        if (info == null) line.setTextColor(ui.color(R.color.warn))
                    }
                }
            }
        }
    }

    /** Normale: cerca online e apre la scheda da controllare. */
    private fun lookupAndOpen(code: String) {
        status.text = "ISBN $code: cerco il libro…"
        net.execute {
            val result = Lookup.find(code)
            runOnUiThread {
                if (result.info == null) {
                    Toast.makeText(this, if (result.offline) "Senza rete: scrivi i dati o salva solo l'ISBN e completa poi"
                    else "Libro non trovato online: scrivi i dati a mano", Toast.LENGTH_LONG).show()
                }
                BookActivity.openNew(this, code, result.info, shelf.text.toString().trim())
            }
        }
    }

    /** Una riga fra gli ultimi letti (in cima), toccandola si apre la scheda; restituisce il testo da aggiornare. */
    private fun addRecent(title: String, detail: String, bookId: String): TextView {
        val row = ui.column().apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
        row.addView(ui.text(title, 14f, ui.color(R.color.accent_text), bold = true))
        val second = ui.text(detail, 13.5f, ui.color(R.color.ink)).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(second)
        ui.touchable(row, 8)
        row.setOnClickListener { BookActivity.open(this, bookId) }
        recent.addView(row, 0, ui.lp())
        while (recent.childCount > 4) recent.removeViewAt(recent.childCount - 1)
        return second
    }

    private fun typeIsbn() {
        paused = true
        val box = ui.column().apply { setPadding(ui.dp(24), 0, ui.dp(24), 0) }
        val field = ui.field(box, "ISBN (10 o 13 cifre, anche con i trattini)", "")
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        val dialog = AlertDialog.Builder(this)
            .setTitle("Scrivi l'ISBN")
            .setView(box)
            .setPositiveButton("Cerca", null)
            .setNegativeButton("Annulla") { _, _ -> resume() }
            .setOnCancelListener { resume() }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val isbn = Isbn.normalize(field.text.toString())
            if (isbn == null) {
                field.error = "ISBN non valido: controlla le cifre"
                return@setOnClickListener
            }
            dialog.dismiss()
            lastCode = isbn
            lastSeen = SystemClock.elapsedRealtime()
            handle(isbn)
        }
    }
}
