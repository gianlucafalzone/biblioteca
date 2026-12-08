package app.biblioteca

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** I mattoni delle schermate: testi, schede arrotondate, righe con pallino colorato, pulsanti tondi. */
class Ui(val activity: Activity) {
    private val density = activity.resources.displayMetrics.density
    val match = ViewGroup.LayoutParams.MATCH_PARENT
    val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(value: Int): Int = (value * density).toInt()
    fun dpf(value: Float): Float = value * density
    fun color(res: Int): Int = activity.getColor(res)

    fun text(value: CharSequence = "", size: Float = 15f, fg: Int = color(R.color.ink), bold: Boolean = false): TextView =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(fg)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

    fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radius.toFloat())
    }

    /** Lo sfondo che si illumina al tocco. */
    fun touchable(view: View, radius: Int = 16, base: Int? = null) {
        val mask = rounded(0xFFFFFFFF.toInt(), radius)
        view.background = RippleDrawable(ColorStateList.valueOf(color(R.color.ripple)), base?.let { rounded(it, radius) }, mask)
        view.isClickable = true
        view.isFocusable = true
    }

    fun column(): LinearLayout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    fun row(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(width: Int = match, height: Int = wrap, weight: Float = 0f, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(width, height, weight).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    /** Una scheda: fondo chiaro arrotondato, titolo facoltativo. */
    fun card(parent: LinearLayout, title: String? = null): LinearLayout {
        val card = column().apply {
            background = rounded(color(R.color.card), 20)
            setPadding(dp(16), dp(14), dp(16), dp(10))
            elevation = dpf(1f)
        }
        if (title != null) {
            card.addView(text(title.uppercase(), 12f, color(R.color.muted), bold = true).apply {
                letterSpacing = 0.08f
            }, lp(bottom = 6))
        }
        parent.addView(card, lp(bottom = 12))
        return card
    }

    fun dot(color: Int, size: Int = 12): View = View(activity).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /**
     * Una riga: a sinistra un segno (pallino, luna…), poi titolo e spiegazione, a destra il valore e sotto un dettaglio.
     */
    fun line(parent: LinearLayout, mark: View?, title: String, subtitle: String?, value: String, detail: String? = null): LinearLayout {
        val row = row().apply { setPadding(0, dp(8), 0, dp(8)) }
        if (mark != null) {
            val box = FrameLayout(activity)
            box.addView(mark, FrameLayout.LayoutParams(mark.layoutParams?.width ?: wrap, mark.layoutParams?.height ?: wrap, Gravity.CENTER))
            row.addView(box, LinearLayout.LayoutParams(dp(28), wrap).apply { rightMargin = dp(10) })
        }
        val texts = column()
        texts.addView(text(title, 15f))
        if (!subtitle.isNullOrEmpty()) texts.addView(text(subtitle, 12.5f, color(R.color.muted)))
        row.addView(texts, LinearLayout.LayoutParams(0, wrap, 1f))
        val right = column().apply { gravity = Gravity.END }
        right.addView(text(value, 16f, bold = true).apply { gravity = Gravity.END })
        if (!detail.isNullOrEmpty()) right.addView(text(detail, 12.5f, color(R.color.muted)).apply { gravity = Gravity.END })
        row.addView(right, LinearLayout.LayoutParams(wrap, wrap).apply { leftMargin = dp(8) })
        parent.addView(row, lp())
        return row
    }

    fun divider(parent: LinearLayout) {
        parent.addView(View(activity).apply { setBackgroundColor(color(R.color.line)) }, lp(height = 1).apply {
            leftMargin = dp(38)
        })
    }

    /** Un pulsante tondo con un'icona (indietro, torcia, altro). */
    fun iconButton(icon: Int, tint: Int, background: Int?, size: Int = 40, onClick: () -> Unit): ImageView =
        ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.CENTER
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(background ?: 0)
            }
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFFFFFF.toInt())
            }
            this.background = RippleDrawable(ColorStateList.valueOf(color(R.color.ripple)), bg, mask)
            isClickable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        }

    /** Un'etichetta tonda cliccabile («Raffica»). */
    fun chip(label: String, fg: Int, bg: Int, onClick: () -> Unit): TextView = text(label, 13f, fg, bold = true).apply {
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = rounded(bg, 16)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setOnClickListener { onClick() }
    }

    /** L'intestazione sfumata in cima alle schermate. */
    fun headerBackground(): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(color(R.color.header_start), color(R.color.header_end))).apply {
            val r = dpf(28f)
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
        }

    // da Android 15 l'app va comunque fin sotto le barre; prima lo si chiede
    @Suppress("DEPRECATION")
    fun edgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.window.setDecorFitsSystemWindows(false)
        } else {
            activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    /** Quanto occupano la barra di stato (sopra) e quella di navigazione (sotto). */
    @Suppress("DEPRECATION")
    fun bars(insets: WindowInsets): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = insets.getInsets(WindowInsets.Type.systemBars())
            Pair(b.top, b.bottom)
        } else {
            Pair(insets.systemWindowInsetTop, insets.systemWindowInsetBottom)
        }

    class Page(val header: LinearLayout, val body: LinearLayout)

    /**
     * Una schermata a schede: intestazione sfumata con la freccia per tornare, titolo e sottotitolo, poi
     * le schede. Prende tutta la finestra.
     */
    fun page(title: String, subtitle: String): Page {
        edgeToEdge()
        val header = column().apply { background = headerBackground() }
        val back = row()
        back.addView(iconButton(R.drawable.ic_back, color(R.color.on_header), null) { activity.finish() })
        header.addView(back, lp())
        header.addView(text(title, 26f, color(R.color.on_header), bold = true), lp(top = 8).apply { leftMargin = dp(4) })
        header.addView(text(subtitle, 14f, color(R.color.on_header_muted)), lp(top = 2).apply { leftMargin = dp(4) })
        val body = column()
        val scroll = android.widget.ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setBackgroundColor(color(R.color.bg))
            addView(column().apply {
                addView(header, lp())
                addView(body, lp())
            })
        }
        activity.setContentView(scroll)
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val (top, bottom) = bars(insets)
            header.setPadding(dp(12), dp(8) + top, dp(16), dp(22))
            body.setPadding(dp(16), dp(16), dp(16), dp(24) + bottom)
            insets
        }
        header.setPadding(dp(12), dp(8), dp(16), dp(22))
        body.setPadding(dp(16), dp(16), dp(16), dp(24))
        return Page(header, body)
    }

    /** Una riga del menu: icona tonda colorata, titolo, spiegazione e, a destra, un'etichetta o la freccetta. */
    fun menuRow(parent: LinearLayout, title: String, subtitle: String, icon: Int, divider: Boolean = false,
                tint: Int = color(R.color.accent_text), subtitleColor: Int = color(R.color.muted), trail: View? = null,
                onClick: (() -> Unit)? = null): LinearLayout {
        if (divider) parent.addView(View(activity).apply { setBackgroundColor(color(R.color.line)) },
            lp(height = 1).apply { leftMargin = dp(52) })
        val row = row().apply { setPadding(dp(4), dp(10), dp(4), dp(10)) }
        val bubble = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(R.color.selected))
            }
        }
        bubble.addView(ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint)
        }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        row.addView(bubble, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(12) })
        val texts = column()
        texts.addView(text(title, 15.5f))
        texts.addView(text(subtitle, 13f, subtitleColor))
        row.addView(texts, LinearLayout.LayoutParams(0, wrap, 1f))
        if (trail != null) {
            row.addView(trail, LinearLayout.LayoutParams(wrap, wrap).apply { leftMargin = dp(8) })
        } else if (onClick != null) {
            row.addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_chevron)
                imageTintList = ColorStateList.valueOf(color(R.color.muted))
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
        }
        if (onClick != null) {
            touchable(row, 12)
            row.setOnClickListener { onClick() }
        }
        parent.addView(row, lp())
        return row
    }

    /** Un'etichetta piena («Nuova»). */
    fun pill(label: String, bg: Int, fg: Int): TextView = text(label, 12f, fg, bold = true).apply {
        setPadding(dp(10), dp(3), dp(10), dp(3))
        background = rounded(bg, 12)
    }

    /** Il pulsante pieno di una scheda («Salva», «Aggiorna alla 1.5»). */
    fun button(label: String, onClick: () -> Unit): TextView = text(label, 15f, color(R.color.on_header), bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.ripple)), rounded(color(R.color.header_end), 14),
            rounded(0xFFFFFFFF.toInt(), 14))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** L'omino del menu, col pallino rosso (da mostrare quando c'è un aggiornamento). */
    fun menuButton(fg: Int, bg: Int?, onClick: () -> Unit): Pair<View, View> {
        val box = FrameLayout(activity)
        box.addView(iconButton(R.drawable.ic_person, fg, bg, onClick = onClick), FrameLayout.LayoutParams(dp(40), dp(40)))
        val dot = View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(R.color.badge))
                setStroke(dp(2), color(R.color.card))
            }
            visibility = View.GONE
        }
        box.addView(dot, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.TOP or Gravity.END))
        box.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        return Pair(box, dot)
    }

    /** Un campo da scrivere con la sua etichetta sopra. */
    fun field(parent: LinearLayout, label: String, value: String, multiline: Boolean = false, number: Boolean = false,
              hint: String = ""): android.widget.EditText {
        parent.addView(text(label, 12.5f, color(R.color.muted)), lp(top = 10))
        val edit = android.widget.EditText(activity).apply {
            setText(value)
            textSize = 16f
            setTextColor(color(R.color.ink))
            setHintTextColor(color(R.color.muted))
            this.hint = hint
            inputType = when {
                number -> android.text.InputType.TYPE_CLASS_NUMBER
                multiline -> android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                else -> android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            if (multiline) {
                minLines = 2
                maxLines = 8
            } else {
                isSingleLine = true
            }
        }
        parent.addView(edit, lp())
        return edit
    }

    /**
     * Come [page], ma con una barra fissa in fondo per i pulsanti («Salva», «Scansiona»): la barra resta visibile
     * mentre il resto scorre.
     */
    fun pageWithBar(title: String, subtitle: String): Triple<Page, LinearLayout, TextView> {
        edgeToEdge()
        val header = column().apply { background = headerBackground() }
        val top = row()
        top.addView(iconButton(R.drawable.ic_back, color(R.color.on_header), null) { activity.onBackPressed() })
        header.addView(top, lp())
        val titleView = text(title, 24f, color(R.color.on_header), bold = true)
        header.addView(titleView, lp(top = 8).apply { leftMargin = dp(4) })
        header.addView(text(subtitle, 14f, color(R.color.on_header_muted)), lp(top = 2).apply { leftMargin = dp(4) })
        val body = column()
        val scroll = android.widget.ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(column().apply {
                addView(header, lp())
                addView(body, lp())
            })
        }
        val bar = row().apply {
            setBackgroundColor(color(R.color.card))
            elevation = dpf(8f)
        }
        val root = column().apply {
            setBackgroundColor(color(R.color.bg))
            addView(scroll, lp(height = 0, weight = 1f))
            addView(bar, lp())
        }
        activity.setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (statusBar, navBar) = bars(insets)
            val ime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
            header.setPadding(dp(12), dp(8) + statusBar, dp(16), dp(20))
            bar.setPadding(dp(16), dp(10), dp(16), dp(10) + maxOf(navBar, ime))
            insets
        }
        header.setPadding(dp(12), dp(8), dp(16), dp(20))
        body.setPadding(dp(16), dp(16), dp(16), dp(24))
        bar.setPadding(dp(16), dp(10), dp(16), dp(10))
        return Triple(Page(header, body), bar, titleView)
    }
}
