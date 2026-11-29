package com.wallflow.capture

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/** Artwork carries only color and attachment styles. Text and actions stay native RemoteViews. */
internal object WidgetPaper {
    const val MAX_PIXELS = 180_000
    private enum class Attachment { BLUE_PIN, BRASS_PIN, TAPE, CLIP }
    private data class Paper(val light: Int, val base: Int, val edge: Int, val ink: Int, val attachment: Attachment)

    private val colors = mapOf(
        "blue" to Paper(0xD0EBF7, 0xB3D9EE, 0x719BB6, 0x162B43, Attachment.BLUE_PIN),
        "violet" to Paper(0xF1DFFD, 0xDEBFF2, 0xA677B8, 0x302037, Attachment.TAPE),
        "yellow" to Paper(0xFFF0AD, 0xFFE58B, 0xD8A63E, 0x392917, Attachment.BRASS_PIN),
        "cream" to Paper(0xFFE3B9, 0xF9D19E, 0xCE8D55, 0x442817, Attachment.CLIP),
        "pink" to Paper(0xFFE0DE, 0xF5BEC1, 0xC77A82, 0x462229, Attachment.TAPE),
        "green" to Paper(0xE6F1C8, 0xD2E4AA, 0x889D58, 0x273A1D, Attachment.BRASS_PIN),
        "mint" to Paper(0xE1F4DB, 0xBCDCC2, 0x72A185, 0x243C2F, Attachment.CLIP),
        "white" to Paper(0xFFF8EF, 0xEDE1D4, 0xBBA38B, 0x392A23, Attachment.CLIP),
        "grey" to Paper(0xEBF0F5, 0xCED8E1, 0x83929F, 0x283743, Attachment.BLUE_PIN),
    )

    private fun paper(note: RecentNote) = colors[note.note.optString("color")] ?: colors.getValue("yellow")
    private fun rgb(color: Int) = color or Color.BLACK
    fun ink(note: RecentNote) = rgb(paper(note).ink)

    private val grain by lazy {
        val random = Random(194)
        val length = 96
        val pixels = IntArray(length * length) {
            val shade = random.nextInt(-8, 9)
            if (shade < 0) (-shade shl 24) or 0x563719 else (shade shl 24) or 0xFFF8E8
        }
        Bitmap.createBitmap(pixels, length, length, Bitmap.Config.ARGB_8888)
    }

    fun grid(width: Float, height: Float, columns: Int, rows: Int, entries: List<RecentNote>, pixelBudget: Int): Bitmap {
        // Size maps can publish several RemoteViews in a single binder transaction.
        val scale = min(3f, sqrt(pixelBudget / (width * height)))
        val bitmap = Bitmap.createBitmap((width * scale).roundToInt().coerceAtLeast(1),
            (height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width / width, bitmap.height / height)
        val cellWidth = width / columns
        val cellHeight = height / rows
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val texture = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(.40f, .40f) })
        }
        entries.forEachIndexed { index, note ->
            canvas.save()
            canvas.translate(index % columns * cellWidth, index / columns * cellHeight)
            card(canvas, paint, texture, paper(note), cellWidth, cellHeight, index)
            canvas.restore()
        }
        return bitmap
    }

    private fun card(canvas: Canvas, paint: Paint, texture: BitmapShader, paper: Paper, width: Float, height: Float, index: Int) {
        val tight = height < 34f
        val margin = if (tight) 2f else 3f
        val top = if (tight) 2.6f else 5f
        val x = margin
        val y = top
        val right = width - margin
        val bottom = height - if (tight) 2.6f else 4f
        val h = bottom - top
        val fold = min(16f, h * .30f)
        val corner = min(4f, h * .14f)
        canvas.rotate(floatArrayOf(1f, -.9f, 1.5f, -.65f)[index % 4], width / 2, height / 2)
        val outline = Path().apply {
            moveTo(x + corner, y)
            cubicTo(width * .39f, y + .5f, right - corner, y - .5f, right - corner, y)
            quadTo(right, y, right, y + corner)
            lineTo(right, bottom - fold)
            cubicTo(right - .5f, bottom - 1f, right - fold, bottom, right - fold - corner, bottom)
            quadTo(width * .38f, bottom + 1.3f, x + corner, bottom)
            quadTo(x, bottom - .1f, x, bottom - corner)
            lineTo(x, y + corner)
            quadTo(x, y, x + corner, y)
            close()
        }
        canvas.save()
        canvas.translate(if (tight) 1f else 1.8f, if (tight) 1.4f else 2.6f)
        shadow(canvas, paint, outline, 0x8856321C.toInt(), if (tight) 1.5f else 3.4f)
        canvas.restore()
        canvas.save()
        canvas.translate(.6f, if (tight) 1f else 1.5f)
        shadow(canvas, paint, outline, 0x5C523218, if (tight) .7f else 1.4f)
        canvas.restore()
        paint.shader = LinearGradient(x, y, right, bottom, rgb(paper.base), rgb(paper.edge), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(RectF(x + .5f, y + 1f, right, bottom + .6f), corner, corner, paint)
        paint.shader = LinearGradient(x, y, right, bottom,
            intArrayOf(rgb(paper.light), rgb(paper.base), rgb(paper.light)), floatArrayOf(0f, .59f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(outline, paint)
        paint.shader = texture
        canvas.drawPath(outline, paint)
        paint.shader = null

        val curl = Path().apply {
            moveTo(right - fold - corner, bottom)
            quadTo(right - 2f, bottom - .5f, right, bottom - fold)
            quadTo(right - 1.2f, bottom - fold * .59f, right - fold * .63f, bottom - fold * .48f)
            quadTo(right - fold * .69f, bottom - fold * .17f, right - fold - corner, bottom)
            close()
        }
        paint.shader = LinearGradient(right - fold, bottom, right - fold * .18f, bottom - fold * .68f,
            intArrayOf(rgb(paper.edge), rgb(paper.base), rgb(paper.light)), floatArrayOf(0f, .4f, .88f), Shader.TileMode.CLAMP)
        canvas.drawPath(curl, paint)
        paint.shader = null

        if (height >= 29f) {
            val amount = if (tight) .65f else min(1.25f, h / 40f)
            canvas.save()
            canvas.translate(width * if (paper.attachment == Attachment.CLIP) .78f else .57f, y + 1f)
            canvas.scale(amount, amount)
            when (paper.attachment) {
                Attachment.BLUE_PIN -> pin(canvas, paint, true)
                Attachment.BRASS_PIN -> pin(canvas, paint, false)
                Attachment.TAPE -> tape(canvas, paint)
                Attachment.CLIP -> clip(canvas, paint)
            }
            canvas.restore()
        }
    }

    private fun shadow(canvas: Canvas, paint: Paint, shape: Path, color: Int, blur: Float) {
        paint.color = color
        paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        canvas.drawPath(shape, paint)
        paint.maskFilter = null
        paint.alpha = 255
    }

    private fun pin(canvas: Canvas, paint: Paint, blue: Boolean) {
        val cast = Path().apply { addOval(-3.3f, -.7f, 6.2f, 4.1f, Path.Direction.CW) }
        shadow(canvas, paint, cast, 0x9B432716.toInt(), 1.55f)
        val low = rgb(if (blue) 0x143D70 else 0x6F421F)
        val mid = rgb(if (blue) 0x357CAC else 0xAA743F)
        val light = rgb(if (blue) 0xA2DFFC else 0xFFF0C0)
        paint.shader = RadialGradient(-1.5f, .8f, 5.4f, mid, low, Shader.TileMode.CLAMP)
        canvas.drawOval(-3.6f, -1.8f, 2.4f, 4.3f, paint)
        paint.shader = LinearGradient(-1f, -1f, 2f, 2f, mid, low, Shader.TileMode.CLAMP)
        canvas.drawOval(-1.2f, -3.8f, 2.7f, 2.3f, paint)
        paint.shader = RadialGradient(.9f, -2.7f, 4.5f,
            intArrayOf(light, mid, low), floatArrayOf(0f, .53f, 1f), Shader.TileMode.CLAMP)
        canvas.drawOval(-1.6f, -4.8f, 4f, 1.1f, paint)
        paint.shader = null
    }

    private fun tape(canvas: Canvas, paint: Paint) {
        canvas.rotate(12f)
        val strip = Path().apply {
            moveTo(-10.4f, -4.5f)
            lineTo(10.4f, -4.7f)
            lineTo(9.9f, -2f)
            lineTo(10.7f, 1.5f)
            lineTo(10.2f, 4.1f)
            lineTo(-10.6f, 4.3f)
            lineTo(-10.1f, .9f)
            lineTo(-10.7f, -1.4f)
            close()
        }
        canvas.save()
        canvas.translate(.25f, .58f)
        shadow(canvas, paint, strip, 0x7F70513B, .65f)
        canvas.restore()
        paint.shader = LinearGradient(-4f, -5f, 3f, 5f, 0xD5FCE5AB.toInt(), 0xDDE8C581.toInt(), Shader.TileMode.CLAMP)
        canvas.drawPath(strip, paint)
        paint.shader = null
        paint.color = 0xA0FFF2CD.toInt()
        paint.strokeWidth = .32f
        canvas.drawLine(-9f, -3.75f, 9.4f, -3.9f, paint)
        canvas.drawLine(-7.2f, 1f, 5.6f, .65f, paint)
    }

    private fun clip(canvas: Canvas, paint: Paint) {
        canvas.rotate(17f)
        val wire = Path().apply {
            moveTo(-2.6f, 5.8f); lineTo(-2.6f, -2f)
            cubicTo(-2.6f, -7f, 3.2f, -7f, 3.2f, -2f)
            lineTo(3.2f, 10.1f); cubicTo(3.2f, 13f, -1f, 13f, -1f, 9.9f)
            lineTo(-1f, -.7f); cubicTo(-1f, -3.8f, 1.45f, -3.8f, 1.45f, -.7f)
            lineTo(1.45f, 8.2f)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        canvas.save()
        canvas.translate(.7f, .7f)
        paint.strokeWidth = 1.6f
        shadow(canvas, paint, wire, 0x99564329.toInt(), .7f)
        canvas.restore()
        paint.strokeWidth = 1.25f
        paint.color = 0xFF686052.toInt()
        canvas.drawPath(wire, paint)
        paint.strokeWidth = .73f
        paint.shader = LinearGradient(-3f, 0f, 3.8f, 2f, 0xFFFFEDD2.toInt(), 0xFFB0A593.toInt(), Shader.TileMode.CLAMP)
        canvas.drawPath(wire, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
    }
}
