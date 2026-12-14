package com.ethan.iptv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.res.ResourcesCompat

/**
 * Animation d'ouverture de Soléa : l'horizon se trace, le soleil se lève, son reflet se déplie,
 * les deux moitiés s'emboîtent en S, un halo pulse, puis les lettres de « soléa » montent.
 */
class SplashView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val amber = Color.parseColor("#F2A63B")
    private val pale = Color.parseColor("#FFD98A")
    private val ink = Color.parseColor("#F1EEE8")
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        textSize = 46f * resources.displayMetrics.scaledDensity
        letterSpacing = -0.035f
        typeface = try { ResourcesCompat.getFont(ctx, R.font.instrument_semibold) } catch (e: Exception) { null }
    }
    private val path = Path()
    private val oval = RectF()
    private var t = 0f                    // temps écoulé, en millisecondes
    private val total = 2300f
    private var anim: ValueAnimator? = null

    /** Lance l'animation (une seule fois par ouverture). */
    fun start() {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, total).apply {
            duration = total.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** Affiche directement l'état final (sans animation). */
    fun finish() { anim?.cancel(); t = total; invalidate() }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

    private fun prog(from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)
    private fun out(x: Float): Float { val y = 1 - x; return 1 - y * y * y }
    private fun lerp(a: Float, b: Float, x: Float) = a + (b - a) * x
    private fun mix(c1: Int, c2: Int, x: Float): Int = Color.rgb(
        lerp(Color.red(c1).toFloat(), Color.red(c2).toFloat(), x).toInt(),
        lerp(Color.green(c1).toFloat(), Color.green(c2).toFloat(), x).toInt(),
        lerp(Color.blue(c1).toFloat(), Color.blue(c2).toFloat(), x).toInt())

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val box = 150f * d                       // taille du logo
        val u = box / 80f                         // une unité du dessin (viewBox 80 x 84)
        val textH = text.textSize
        val gap = 26f * d
        val blockH = 84f * u + gap + textH
        val ox = (width - box) / 2f - 20f * u     // origine du repère du logo
        val oy = (height - blockH) / 2f - 18f * u
        fun X(v: Float) = ox + v * u
        fun Y(v: Float) = oy + v * u

        // halo
        val g = prog(1250f, 1900f)
        if (g > 0f && g < 1f) {
            val a = if (g < 0.3f) g / 0.3f else (1 - g) / 0.7f
            val r = lerp(0.6f, 1.25f, out(g)) * 46f * u
            glow.shader = RadialGradient(X(60f), Y(59f), r, Color.argb((0.5f * a * 255).toInt(), 242, 166, 59),
                Color.argb(0, 242, 166, 59), Shader.TileMode.CLAMP)
            c.drawCircle(X(60f), Y(59f), r, glow)
        }

        // les deux moitiés glissent l'une vers l'autre entre 1000 et 1300 ms
        val slide = out(prog(1000f, 1300f))
        val shift = (1 - slide) * 8f

        // soleil (moitié haute), qui se lève derrière l'horizon
        val rise = out(prog(250f, 750f))
        if (t > 250f) {
            c.save()
            c.clipRect(0f, 0f, width.toFloat(), Y(58f))
            fill.color = mix(pale, amber, prog(250f, 900f))
            fill.alpha = 255
            val dy = (1 - rise) * 34f
            oval.set(X(24f + shift), Y(26f + dy), X(80f + shift), Y(82f + dy))
            path.reset(); path.arcTo(oval, 180f, 180f); path.close()
            c.drawPath(path, fill)
            c.restore()
        }

        // reflet (moitié basse), qui se déplie sous l'horizon
        val p = prog(650f, 1000f)
        if (p > 0f) {
            val sy = if (p < 0.6f) out(p / 0.6f) * 1.08f else lerp(1.08f, 1f, (p - 0.6f) / 0.4f)
            c.save()
            c.scale(1f, sy, X(68f), Y(64f))
            fill.color = amber
            fill.alpha = (0.55f * 255).toInt()
            oval.set(X(40f - shift), Y(36f), X(96f - shift), Y(92f))
            path.reset(); path.arcTo(oval, 0f, 180f); path.close()
            c.drawPath(path, fill)
            c.restore()
        }

        // ligne d'horizon
        val hz = out(prog(0f, 350f))
        val fade = 1 - prog(1150f, 1450f)
        if (hz > 0f && fade > 0f) {
            fill.color = ink
            fill.alpha = (fade * 255).toInt()
            val half = 46f * hz
            c.drawRoundRect(X(60f - half), Y(58.2f), X(60f + half), Y(59.8f), 0.8f * u, 0.8f * u, fill)
        }

        // « soléa », lettre par lettre
        val word = "soléa"
        val totalW = text.measureText(word)
        var x = (width - totalW) / 2f
        val base = Y(102f) + gap + textH * 0.8f
        for (i in word.indices) {
            val ch = word[i].toString()
            val k = out(prog(1300f + i * 60f, 1750f + i * 60f))
            if (k > 0f) {
                text.alpha = (k * 255).toInt()
                c.save()
                c.clipRect(0f, base - textH * 1.1f, width.toFloat(), base + textH * 0.35f)
                c.drawText(ch, x, base + (1 - k) * textH, text)
                c.restore()
            }
            x += text.measureText(word.substring(0, i + 1)) - text.measureText(word.substring(0, i))
        }
    }
}
