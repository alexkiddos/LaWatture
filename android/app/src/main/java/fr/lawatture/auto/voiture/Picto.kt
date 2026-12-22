package fr.lawatture.auto.voiture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import fr.lawatture.auto.coeur.Consigne
import fr.lawatture.auto.coeur.Geo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tan

/** Pictogrammes de manœuvre du site (iconSvg de guidage.js), dessinés selon l'angle réel du virage. Repère de 24 × 24. */
object Picto {
    private val cache = object : LinkedHashMap<String, Bitmap>(16, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>?) = size > 12
    }
    fun bitmap(x: Consigne, px: Int): Bitmap = cache.getOrPut("${x.genre}/${x.sign}/${x.delta.toInt()}/${x.sortie}/$px") { dessiner(x, px) }

    /** Angle → hauteur du coin, longueur après le coin, rayon, décalage de la tige (BENDS de guidage.js). */
    private val VIRAGES = arrayOf(doubleArrayOf(0.0, 14.0, 13.0, 6.0, 0.0), doubleArrayOf(30.0, 14.0, 14.2, 7.0, 3.2), doubleArrayOf(60.0, 12.0, 16.5, 4.5, 6.0),
        doubleArrayOf(90.0, 9.0, 18.2, 3.6, 7.8), doubleArrayOf(135.0, 4.4, 19.6, 2.6, 7.0), doubleArrayOf(150.0, 3.6, 19.4, 1.8, 5.6))
    private val SORTIES = arrayOf(doubleArrayOf(0.0, 14.2), doubleArrayOf(45.0, 15.6), doubleArrayOf(90.0, 15.2), doubleArrayOf(135.0, 15.2))
    private fun entre(a: Double, t: Array<DoubleArray>): DoubleArray {
        val i = max(1, t.indexOfFirst { it[0] >= a }); val k = (a - t[i - 1][0]) / (t[i][0] - t[i - 1][0])
        return DoubleArray(t[i].size - 1) { j -> t[i - 1][j + 1] + (t[i][j + 1] - t[i - 1][j + 1]) * k }
    }

    private fun dessiner(x: Consigne, px: Int): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888); val c = Canvas(b); val e = px / 26f
        c.scale(e, e); c.translate(1f, 1f)
        val trait = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.1f; color = Color.WHITE; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND }
        val plein = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = .9f; color = Color.WHITE; strokeJoin = Paint.Join.ROUND }
        fun Path.va(x: Double, y: Double) = moveTo(x.toFloat(), y.toFloat())
        fun Path.ligne(x: Double, y: Double) = lineTo(x.toFloat(), y.toFloat())
        fun Path.arc(cx: Double, cy: Double, r: Double, debut: Double, angle: Double) =
            arcTo((cx - r).toFloat(), (cy - r).toFloat(), (cx + r).toFloat(), (cy + r).toFloat(), debut.toFloat(), angle.toFloat(), false)
        fun tracer(t: Path, voile: Boolean = false) { trait.alpha = if (voile) 102 else 255; c.drawPath(t, trait); trait.alpha = 255 }
        fun pointe(x0: Double, y0: Double, dir: Double, l: Double = 6.2, h: Double = 3.9) {
            val s = sin(dir * Geo.RAD); val k = -cos(dir * Geo.RAD); val bx = x0 - l * s; val by = y0 - l * k
            c.drawPath(Path().apply { va(x0, y0); ligne(bx - h * k, by + h * s); ligne(bx + h * k, by - h * s); close() }, plein)
        }
        // tige depuis le bas, virage arrondi autour du coin (x0, y0), puis l jusqu'à la pointe
        fun virage(x0: Double, y0: Double, deg: Double, l: Double, r: Double, voile: Boolean = false) {
            val s = sin(deg * Geo.RAD); val k = -cos(deg * Geo.RAD); val t = r * tan(abs(deg) / 2 * Geo.RAD); val fin = l - 5.8
            tracer(Path().apply { va(x0, 23.0); ligne(x0, y0 + t)
                if (deg > 0) arc(x0 + r, y0 + t, r, 180.0, deg) else if (deg < 0) arc(x0 - r, y0 + t, r, 0.0, deg)
                ligne(x0 + fin * s, y0 + fin * k) }, voile)
            if (!voile) pointe(x0 + l * s, y0 + l * k, deg)
        }
        fun fleche(deg: Double) { val (y0, l, r, dx) = entre(abs(deg), VIRAGES); virage(12 - (if (deg == 0.0) 0.0 else sign(deg)) * dx, y0, deg, l, r) }
        val d = x.delta
        when (x.genre) {
            "flag" -> { tracer(Path().apply { va(6.0, 22.0); ligne(6.0, 2.95) })
                c.drawPath(Path().apply { va(5.4, 3.4); ligne(18.6, 3.4); ligne(15.8, 8.0); ligne(18.6, 12.6); ligne(5.4, 12.6); close() }, plein) }
            "stop" -> c.drawPath(Path().apply { fillType = Path.FillType.EVEN_ODD
                moveTo(12f, 22.4f); cubicTo(12f, 22.4f, 4.8f, 15.8f, 4.8f, 9.4f); arc(12.0, 9.4, 7.2, 180.0, 180.0); cubicTo(19.2f, 15.8f, 12f, 22.4f, 12f, 22.4f); close()
                addCircle(12f, 9.4f, 2.8f, Path.Direction.CW) }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            "uturn" -> { val g = if (d > 0 || x.sign == 8) 1 else -1
                tracer(Path().apply { va(12 - g * 5.3, 23.0); ligne(12 - g * 5.3, 8.0); arc(12.0, 8.0, 5.3, if (g > 0) 180.0 else 0.0, g * 180.0); ligne(12 + g * 5.3, 15.4) })
                pointe(12 + g * 5.3, 21.2, 180.0) }
            "keep-right", "keep-left" -> { val g = if (x.genre == "keep-right") 29.0 else -29.0
                virage(12.0, 16.4, -g, 20.0, 7.0, voile = true); virage(12.0, 16.4, g, 16.8, 7.0) }
            "roundabout" -> { val a = d.coerceIn(-135.0, 135.0); val s = sin(a * Geo.RAD); val k = -cos(a * Geo.RAD)
                // l'anneau se décale à l'opposé de la sortie ; chemin parcouru en plein, reste estompé
                val r = 5.7; val cx = 12 - 4.4 * s; val cy = 12.5 - 2.6 * k; val l = entre(abs(a), SORTIES)[0]
                tracer(Path().apply { addCircle(cx.toFloat(), cy.toFloat(), r.toFloat(), Path.Direction.CW) }, voile = true)
                tracer(Path().apply { va(cx, 23.4); ligne(cx, cy + r); arc(cx, cy, r, 90.0, a - 180); ligne(cx + (l - 5) * s, cy + (l - 5) * k) })
                pointe(cx + l * s, cy + l * k, a, 5.4, 3.5)
                // numéro de sortie au centre de l'anneau
                if (x.sortie > 0) { val h = if (x.sortie > 9) 6f else 7.6f
                    c.drawText("${x.sortie}", cx.toFloat(), cy.toFloat() + h * .363f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = h; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }) } }
            "straight" -> fleche(0.0)
            else -> fleche((if (d != 0.0) d else (if ("right" in x.genre) 1 else -1) * (if (x.genre.startsWith("slight")) 30.0 else if (x.genre.startsWith("sharp")) 135.0 else 90.0)).coerceIn(-150.0, 150.0))
        }
        return b
    }
}
