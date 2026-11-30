package com.example.lecteurecran

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Une zone de texte détectée à l'écran. */
data class Zone(val rect: Rect, val text: String)

class LireService : AccessibilityService() {

    companion object {
        /** Service en cours d'exécution (null s'il est désactivé dans les réglages). */
        @Volatile
        var instance: LireService? = null
            private set
    }

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var voix: Voix? = null
    private var compteur = 0L
    private var lectureEnCours = 0L

    private var bubble: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var cible: CloseTargetView? = null
    private var overlay: ZonesView? = null
    private var active = false

    // ---------- Cycle de vie ----------

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        voix = Voix(this)
        afficherBulle()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        voix?.arreter()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Les positions des zones ne sont plus valables après une rotation.
        if (active) deactivate()
        handler.postDelayed({
            val view = bubble
            val params = bubbleParams
            if (view != null && params != null) coller(view, params, anime = false)
        }, 300)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        nettoyer()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        nettoyer()
        super.onDestroy()
    }

    private fun nettoyer() {
        instance = null
        removeOverlay()
        removeBubble()
        voix?.liberer()
        voix = null
        active = false
    }

    // ---------- API pour l'écran d'accueil ----------

    fun bulleVisible() = bubble != null

    /** Affiche la bulle si elle a été fermée (sans repasser par les réglages). */
    fun afficherBulle() {
        if (bubble == null) addBubble()
    }

    /** Masque la bulle sans désactiver le service. */
    fun fermerBulle() {
        deactivate()
        removeBubble()
    }

    // ---------- Bulle flottante ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screenSize(): Point {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            p
        }
    }

    private fun overlayFlags() =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun addBubble() {
        try {
            // La cible de fermeture est ajoutée avant la bulle pour rester sous elle.
            val t = CloseTargetView(this)
            t.visibility = View.INVISIBLE
            val tp = WindowManager.LayoutParams(
                dp(CloseTargetView.TAILLE_DP),
                dp(CloseTargetView.TAILLE_DP),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                overlayFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(CloseTargetView.MARGE_BAS_DP)
            }
            wm.addView(t, tp)
            cible = t

            val view = BubbleView(this).also { it.active = active }
            val params = bubbleParams ?: WindowManager.LayoutParams(
                dp(BubbleView.TAILLE_DP),
                dp(BubbleView.TAILLE_DP),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                overlayFlags(),
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = -dp(4)
                y = dp(220)
            }
            bubbleParams = params
            installerGestes(view, params)
            wm.addView(view, params)
            bubble = view
        } catch (e: Exception) {
            // Par exemple si le service est arrêté pendant l'ajout : on ne plante pas.
            removeBubble()
        }
    }

    private fun installerGestes(view: BubbleView, params: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var departX = 0
        var departY = 0
        var toucheX = 0f
        var toucheY = 0f
        var deplace = false
        var surCible = false

        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    departX = params.x
                    departY = params.y
                    toucheX = e.rawX
                    toucheY = e.rawY
                    deplace = false
                    surCible = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - toucheX
                    val dy = e.rawY - toucheY
                    if (!deplace && (abs(dx) > slop || abs(dy) > slop)) {
                        deplace = true
                        montrerCible(true)
                    }
                    if (deplace) {
                        params.x = departX + dx.toInt()
                        params.y = departY + dy.toInt()

                        // Effet d'aimant : la bulle se centre sur la croix quand on s'en approche.
                        val centre = centreCible()
                        val bx = params.x + params.width / 2f
                        val by = params.y + params.height / 2f
                        surCible = hypot(bx - centre.x, by - centre.y) < dp(80)
                        if (surCible) {
                            params.x = centre.x - params.width / 2
                            params.y = centre.y - params.height / 2
                        }
                        cible?.hover = surCible
                        majPosition(view, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (deplace) {
                        montrerCible(false)
                        if (surCible) {
                            handler.post { fermerAvecMessage() }
                        } else {
                            coller(view, params, anime = true)
                        }
                    } else {
                        handler.post { toggle() }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    montrerCible(false)
                    if (deplace) coller(view, params, anime = true)
                    true
                }

                else -> false
            }
        }
    }

    private fun majPosition(view: View, params: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, params)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun centreCible(): Point {
        val s = screenSize()
        val rayon = dp(CloseTargetView.TAILLE_DP) / 2
        return Point(s.x / 2, s.y - dp(CloseTargetView.MARGE_BAS_DP) - rayon)
    }

    private fun montrerCible(visible: Boolean) {
        val c = cible ?: return
        if (visible) {
            c.hover = false
            c.alpha = 0f
            c.visibility = View.VISIBLE
            c.animate().alpha(1f).setDuration(120).start()
        } else {
            c.animate().cancel()
            c.visibility = View.INVISIBLE
            c.hover = false
        }
    }

    /** Colle la bulle au bord gauche ou droit de l'écran, comme les bulles de messagerie. */
    private fun coller(view: BubbleView, params: WindowManager.LayoutParams, anime: Boolean) {
        val s = screenSize()
        val taille = params.width
        val bord = dp(4)
        val x0 = params.x
        val y0 = params.y
        val x1 = if (x0 + taille / 2 < s.x / 2) -bord else s.x - taille + bord
        val y1 = y0.coerceIn(dp(24), maxOf(dp(24), s.y - taille - dp(24)))
        if (!anime) {
            params.x = x1
            params.y = y1
            majPosition(view, params)
            return
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                if (bubble !== view) {
                    cancel()
                    return@addUpdateListener
                }
                val f = a.animatedValue as Float
                params.x = x0 + ((x1 - x0) * f).toInt()
                params.y = y0 + ((y1 - y0) * f).toInt()
                majPosition(view, params)
            }
            start()
        }
    }

    private fun fermerAvecMessage() {
        fermerBulle()
        toast("Bulle fermée. Touchez l'icône de l'appli pour la rouvrir.")
    }

    private fun removeBubble() {
        bubble?.let {
            try {
                wm.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        bubble = null
        cible?.let {
            it.animate().cancel()
            try {
                wm.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        cible = null
    }

    // ---------- Activation / désactivation ----------

    private fun toggle() {
        if (active) deactivate() else activate()
    }

    private fun activate() {
        val root = rootInActiveWindow
        if (root == null) {
            toast("Impossible de lire l'écran pour le moment")
            return
        }
        val zones = mutableListOf<Zone>()
        collect(root, zones)
        if (zones.isEmpty()) {
            toast("Aucun texte détecté sur cet écran")
            return
        }

        val view = ZonesView(this, zones) { zone -> speak(zone) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            overlayFlags(),
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(view, lp)
        } catch (e: Exception) {
            toast("Impossible d'afficher les zones de texte")
            return
        }
        overlay = view
        active = true

        // Remet la bulle (et sa cible) au-dessus de la couche de surbrillance.
        removeBubble()
        addBubble()
    }

    private fun deactivate() {
        voix?.arreter()
        lectureEnCours = 0
        removeOverlay()
        active = false
        bubble?.active = false
    }

    private fun removeOverlay() {
        overlay?.let {
            try {
                wm.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        overlay = null
    }

    // ---------- Lecture ----------

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<Zone>) {
        if (node == null || !node.isVisibleToUser) return
        val text = (node.text ?: node.contentDescription)?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) out.add(Zone(r, text))
        }
        for (i in 0 until node.childCount) collect(node.getChild(i), out)
    }

    private fun speak(zone: Zone) {
        val v = voix ?: return
        val view = overlay ?: return
        if (view.speaking === zone) {
            // Second appui sur la zone en cours de lecture : on arrête.
            v.arreter()
            lectureEnCours = 0
            view.speaking = null
            return
        }
        val id = ++compteur
        lectureEnCours = id
        view.speaking = zone
        v.parler(zone.text, id) { fini ->
            handler.post {
                if (fini == lectureEnCours) {
                    lectureEnCours = 0
                    overlay?.speaking = null
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** Bulle ronde et sobre, affichée au-dessus des autres applications. */
class BubbleView(context: Context) : View(context) {

    companion object {
        const val TAILLE_DP = 56
    }

    var active = false
        set(value) {
            field = value
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val fond = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lisere = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
        color = 0x33FFFFFF
    }
    private val plein = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        strokeJoin = Paint.Join.ROUND
    }
    private val trait = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val haut = android.graphics.Path()
    private val arc = RectF()

    init {
        // L'ombre portée demande le rendu logiciel.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - 6f * d

        fond.color = if (active) 0xFF2563EB.toInt() else 0xF21F2937.toInt()
        fond.setShadowLayer(5f * d, 0f, 2f * d, 0x59000000)
        canvas.drawCircle(cx, cy, r, fond)
        canvas.drawCircle(cx, cy, r, lisere)

        // Le pictogramme est dessiné sur une grille de 24 unités, centrée sur la bulle.
        val k = r / 15f
        if (active) {
            // Carré arrondi « stop » : un nouvel appui désactive la lecture.
            val demi = 5f * k
            arc.set(cx - demi, cy - demi, cx + demi, cy + demi)
            canvas.drawRoundRect(arc, 1.6f * k, 1.6f * k, plein)
        } else {
            haut.reset()
            haut.moveTo(cx + (3f - 12f) * k, cy + (9f - 12f) * k)
            haut.lineTo(cx + (7f - 12f) * k, cy + (9f - 12f) * k)
            haut.lineTo(cx + (12f - 12f) * k, cy + (5f - 12f) * k)
            haut.lineTo(cx + (12f - 12f) * k, cy + (19f - 12f) * k)
            haut.lineTo(cx + (7f - 12f) * k, cy + (15f - 12f) * k)
            haut.lineTo(cx + (3f - 12f) * k, cy + (15f - 12f) * k)
            haut.close()
            canvas.drawPath(haut, plein)

            trait.strokeWidth = 1.7f * k
            for (rayon in floatArrayOf(5f, 8.5f)) {
                val ra = rayon * k
                arc.set(cx - ra, cy - ra, cx + ra, cy + ra)
                canvas.drawArc(arc, -42f, 84f, false, trait)
            }
        }
    }
}

/** Cible « fermer » qui apparaît en bas au centre quand on déplace la bulle. */
class CloseTargetView(context: Context) : View(context) {

    companion object {
        const val TAILLE_DP = 76
        const val MARGE_BAS_DP = 32
    }

    var hover = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val d = resources.displayMetrics.density
    private val fond = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val croix = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.4f * d
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (if (hover) 30f else 26f) * d
        fond.color = if (hover) 0xF2DC2626.toInt() else 0xCC111827.toInt()
        fond.setShadowLayer(5f * d, 0f, 2f * d, 0x59000000)
        canvas.drawCircle(cx, cy, r, fond)
        val a = r * 0.34f
        canvas.drawLine(cx - a, cy - a, cx + a, cy + a, croix)
        canvas.drawLine(cx - a, cy + a, cx + a, cy - a, croix)
    }
}

/** Couche plein écran qui surligne les zones de texte et réagit aux appuis. */
class ZonesView(
    context: Context,
    private val zones: List<Zone>,
    private val onZoneTap: (Zone) -> Unit
) : View(context) {

    var speaking: Zone? = null
        set(value) {
            field = value
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * d
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0x40000000)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val rayon = 6f * d
        for (z in zones) {
            val r = RectF(z.rect)
            r.offset(-loc[0].toFloat(), -loc[1].toFloat())
            r.inset(-1.5f * d, -1.5f * d)
            val enLecture = z === speaking
            fill.color = if (enLecture) 0x6610B981 else 0x403B82F6
            stroke.color = if (enLecture) 0xFF10B981.toInt() else 0xFF3B82F6.toInt()
            canvas.drawRoundRect(r, rayon, rayon, fill)
            canvas.drawRoundRect(r, rayon, rayon, stroke)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val x = e.rawX.toInt()
            val y = e.rawY.toInt()
            // Si plusieurs zones se chevauchent, on prend la plus petite (la plus précise).
            zones.filter { it.rect.contains(x, y) }
                .minByOrNull { it.rect.width().toLong() * it.rect.height() }
                ?.let(onZoneTap)
        }
        return true
    }
}
