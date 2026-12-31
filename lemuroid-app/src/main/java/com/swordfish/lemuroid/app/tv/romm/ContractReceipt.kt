package com.swordfish.lemuroid.app.tv.romm

import com.swordfish.lemuroid.lib.romm.Contracts
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The "official" receipt for finished contracts: a till-receipt style picture listing each contract, the final
 * standings, who won and what's owed, to send to whoever lost. Drawn as a bitmap so it can be saved or shared.
 */
object ContractReceipt {
    class Line(val contract: Contracts.Contract, val standings: List<Contracts.Standing>) {
        val winner get() = standings.firstOrNull()?.takeIf { it.score > 0 }?.user
        val losers get() = contract.participants.filterNot { it.equals(winner, ignoreCase = true) }
    }

    private const val WIDTH = 1080
    private const val MARGIN = 72f
    private val PAPER = Color.rgb(250, 248, 240)
    private val INK = Color.rgb(28, 28, 30)
    private val FADED = Color.rgb(110, 110, 116)
    private val STAMP = Color.rgb(198, 40, 40)

    private sealed class Row(val height: Float) {
        class Text(val text: String, val size: Float, val bold: Boolean, val align: Paint.Align, val color: Int = INK) : Row(size * 1.45f)

        class Pair(val left: String, val right: String, val size: Float, val bold: Boolean = false) : Row(size * 1.45f)

        class Rule(val dashed: Boolean) : Row(34f)

        class Space(h: Float) : Row(h)

        class Barcode(val seed: String) : Row(150f)

        /** A QR code that opens the contract on the RomM server, with a caption beside it. */
        class Qr(val url: String, val caption: List<String>) : Row(280f)
    }

    private fun mono(
        size: Float,
        bold: Boolean,
    ) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        textSize = size
        color = INK
    }

    /** Splits text to fit the receipt's width. */
    private fun wrap(
        text: String,
        size: Float,
        bold: Boolean,
        width: Float = WIDTH - 2 * MARGIN,
    ): List<String> {
        val paint = mono(size, bold)
        val out = mutableListOf<String>()
        text.split("\n").forEach { paragraph ->
            var rest = paragraph
            while (rest.isNotEmpty()) {
                var n = paint.breakText(rest, true, width, null)
                if (n < rest.length) {
                    val space = rest.lastIndexOf(' ', n)
                    if (space > 0) n = space
                }
                out += rest.substring(0, n).trimEnd()
                rest = rest.substring(n).trimStart()
            }
            if (paragraph.isEmpty()) out += ""
        }
        return out
    }

    fun number(lines: List<Line>): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(lines.joinToString { it.contract.collectionId.toString() }.toByteArray())
        return "RTV-" + digest.take(4).joinToString("") { "%02X".format(it) }
    }

    /** The contract's page on the RomM website (its collection: the game, the terms, and everyone's answers). */
    fun contractUrl(
        server: String,
        contract: Contracts.Contract,
    ) = server.trimEnd('/') + "/collection/" + contract.collectionId

    fun render(
        lines: List<Line>,
        issuedBy: String,
        server: String,
    ): Bitmap {
        val rows = mutableListOf<Row>()
        fun text(
            t: String,
            size: Float = 34f,
            bold: Boolean = false,
            align: Paint.Align = Paint.Align.LEFT,
            color: Int = INK,
        ) = wrap(t, size, bold).forEach { rows += Row.Text(it, size, bold, align, color) }

        val now = System.currentTimeMillis()
        val date = SimpleDateFormat("MMM d, yyyy  h:mm a", Locale.US).format(Date(now))
        val billed = lines.flatMap { it.losers }.distinctBy { it.lowercase() }

        rows += Row.Space(70f)
        text("GAMING", 84f, true, Paint.Align.CENTER)
        text("CONTRACT SETTLEMENT", 40f, true, Paint.Align.CENTER)
        text("OFFICIAL RECEIPT", 30f, false, Paint.Align.CENTER, FADED)
        rows += Row.Space(20f)
        rows += Row.Rule(false)
        rows += Row.Pair("RECEIPT NO.", number(lines), 30f)
        rows += Row.Pair("ISSUED", date, 30f)
        rows += Row.Pair("ISSUED BY", issuedBy, 30f)
        rows += Row.Pair("BILLED TO", billed.joinToString(", ").ifBlank { "-" }, 30f, true)
        rows += Row.Rule(false)

        lines.forEachIndexed { i, line ->
            val c = line.contract
            rows += Row.Space(10f)
            text("#${i + 1}  ${c.game.uppercase()}", 36f, true)
            if (c.platform.isNotBlank()) text(c.platform, 28f, color = FADED)
            val dates = SimpleDateFormat("MMM d, yyyy", Locale.US)
            text("TERM  ${dates.format(Date(c.start))} - ${dates.format(Date(c.end))}", 28f)
            text("LENGTH  ${Contracts.durationName(c.duration).uppercase()}", 28f)
            rows += Row.Space(6f)
            line.standings.forEach { s ->
                rows += Row.Pair("  ${s.user}", "${s.score} / ${s.total} ${s.unit}", 30f, s.user.equals(line.winner, ignoreCase = true))
            }
            rows += Row.Space(6f)
            rows += Row.Pair("WINNER", line.winner ?: "NO WINNER", 32f, true)
            rows += Row.Pair("OWED BY", line.losers.joinToString(", ").ifBlank { "-" }, 32f, true)
            text("PAYOUT DUE:", 30f, true)
            text("  1 x ${c.reward.uppercase()}", 34f, true)
            rows += Row.Rule(true)
        }

        rows += Row.Space(8f)
        rows += Row.Pair("ITEMS OWED", lines.size.toString(), 36f, true)
        rows += Row.Pair("STATUS", "UNPAID", 36f, true)
        rows += Row.Pair("AMOUNT DUE", "IN FULL", 36f, true)
        rows += Row.Rule(false)
        rows += Row.Space(10f)
        text("Payment is due upon receipt. Late payment may result in a severe \"gay guy\" status on your account.", 26f, align = Paint.Align.CENTER, color = FADED)
        rows += Row.Space(16f)
        rows += Row.Barcode(number(lines))
        text(number(lines), 26f, align = Paint.Align.CENTER, color = FADED)
        rows += Row.Space(16f)
        text("*** THANK YOU FOR PLAYING ***", 32f, true, Paint.Align.CENTER)
        text("Verified by RetroAchievements", 24f, align = Paint.Align.CENTER, color = FADED)
        rows += Row.Space(36f)
        // Store-receipt style footer: the logo, then a QR code with a pitch beside it
        text("GAMING", 72f, true, Paint.Align.CENTER)
        rows += Row.Space(10f)
        val first = lines.first().contract
        rows +=
            Row.Qr(
                contractUrl(server, first),
                listOf(
                    "Check the receipts.",
                    if (lines.size == 1) "Scan to see the" else "Scan to see the",
                    if (lines.size == 1) "contract on RomM." else "first contract on RomM.",
                ),
            )
        text(SimpleDateFormat("MM/dd/yy        HH:mm:ss", Locale.US).format(Date(now)), 28f, align = Paint.Align.CENTER)
        rows += Row.Space(80f)

        val height = rows.sumOf { it.height.toDouble() }.toInt()
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)

        // Paper with torn (zigzag) top and bottom edges
        val tooth = 22f
        val paper =
            Path().apply {
                moveTo(0f, tooth)
                var x = 0f
                var up = true
                while (x < WIDTH) {
                    x += tooth
                    lineTo(x, if (up) 0f else tooth)
                    up = !up
                }
                lineTo(WIDTH.toFloat(), height - tooth)
                x = WIDTH.toFloat()
                up = true
                while (x > 0) {
                    x -= tooth
                    lineTo(x, if (up) height.toFloat() else height - tooth)
                    up = !up
                }
                close()
            }
        canvas.drawPath(paper, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PAPER })

        var y = 0f
        val right = WIDTH - MARGIN
        rows.forEach { row ->
            when (row) {
                is Row.Text -> {
                    val p = mono(row.size, row.bold).apply { textAlign = row.align; color = row.color }
                    val x =
                        when (row.align) {
                            Paint.Align.CENTER -> WIDTH / 2f
                            Paint.Align.RIGHT -> right
                            else -> MARGIN
                        }
                    canvas.drawText(row.text, x, y + row.size, p)
                }
                is Row.Pair -> {
                    val p = mono(row.size, row.bold)
                    val rightWidth = p.measureText(row.right)
                    var left = row.left
                    val room = right - MARGIN - rightWidth - 24f
                    while (left.isNotEmpty() && p.measureText(left) > room) left = left.dropLast(1)
                    canvas.drawText(left, MARGIN, y + row.size, p)
                    // Dot leaders between the two sides
                    val dotsStart = MARGIN + p.measureText(left) + 12f
                    val dotsEnd = right - rightWidth - 12f
                    if (dotsEnd > dotsStart) {
                        canvas.drawLine(
                            dotsStart,
                            y + row.size - 4f,
                            dotsEnd,
                            y + row.size - 4f,
                            Paint().apply { color = FADED; strokeWidth = 2f; pathEffect = DashPathEffect(floatArrayOf(2f, 8f), 0f) },
                        )
                    }
                    canvas.drawText(row.right, right - rightWidth, y + row.size, p)
                }
                is Row.Rule ->
                    canvas.drawLine(
                        MARGIN,
                        y + row.height / 2,
                        right,
                        y + row.height / 2,
                        Paint().apply {
                            color = INK
                            strokeWidth = if (row.dashed) 2f else 4f
                            if (row.dashed) pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
                        },
                    )
                is Row.Barcode -> {
                    val bars = Paint().apply { color = INK }
                    val bytes = MessageDigest.getInstance("SHA-256").digest(row.seed.toByteArray())
                    var x = MARGIN + 60f
                    val end = right - 60f
                    var i = 0
                    while (x < end) {
                        val b = bytes[i % bytes.size].toInt() and 0xFF
                        val w = 3f + (b % 4) * 3f
                        canvas.drawRect(x, y + 10f, x + w, y + row.height - 10f, bars)
                        x += w + 4f + ((b shr 4) % 3) * 3f
                        i++
                    }
                }
                is Row.Qr -> {
                    val size = 250
                    val left = MARGIN + 40f
                    runCatching {
                        val hints = mapOf(com.google.zxing.EncodeHintType.MARGIN to 0)
                        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(row.url, com.google.zxing.BarcodeFormat.QR_CODE, size, size, hints)
                        val dark = Paint().apply { color = INK }
                        for (qx in 0 until size) {
                            var qy = 0
                            while (qy < size) {
                                if (matrix[qx, qy]) {
                                    // Draw runs of dark pixels in one go
                                    var run = qy
                                    while (run < size && matrix[qx, run]) run++
                                    canvas.drawRect(left + qx, y + 10f + qy, left + qx + 1, y + 10f + run, dark)
                                    qy = run
                                } else {
                                    qy++
                                }
                            }
                        }
                    }
                    // The pitch beside it: first line plain, the rest bold, like a store's
                    var ty = y + 70f
                    val textLeft = left + size + 36f
                    row.caption.forEachIndexed { i, line ->
                        val p = mono(if (i == 0) 34f else 38f, i > 0)
                        var t = line
                        while (t.isNotEmpty() && p.measureText(t) > right - textLeft) t = t.dropLast(1)
                        canvas.drawText(t, textLeft, ty, p)
                        ty += if (i == 0) 58f else 52f
                    }
                }
                is Row.Space -> Unit
            }
            y += row.height
        }

        // A red "PAYMENT DUE" stamp across the top
        canvas.save()
        canvas.rotate(-14f, WIDTH * 0.72f, 330f)
        val stampPaint = mono(56f, true).apply { color = STAMP; alpha = 200; textAlign = Paint.Align.CENTER }
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = STAMP; alpha = 200; style = Paint.Style.STROKE; strokeWidth = 7f }
        canvas.drawRoundRect(WIDTH * 0.72f - 230f, 270f, WIDTH * 0.72f + 230f, 360f, 12f, 12f, box)
        canvas.drawText("PAYMENT DUE", WIDTH * 0.72f, 335f, stampPaint)
        canvas.restore()
        return bitmap
    }

    // ---- saving and sending

    /** Whether this device can save pictures and send them on (phones and handhelds, not TVs). */
    fun canSave(context: Context) = !com.swordfish.lemuroid.lib.romm.Device.isTv(context)

    fun canShare(context: Context) =
        canSave(context) &&
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("image/png"), 0).isNotEmpty()

    /** Saves the receipt to Pictures/RomM TV and returns where it went. */
    fun save(
        context: Context,
        bitmap: Bitmap,
        name: String,
    ): Uri {
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RomM TV")
            }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Couldn't save the picture")
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: error("Couldn't save the picture")
        return uri
    }

    /** Opens the share sheet (Messages, WhatsApp, …) with the receipt. */
    fun share(
        context: Context,
        uri: Uri,
        losers: List<String>,
    ) {
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TEXT, "Contract receipt for ${losers.joinToString(", ")}. Pay up.")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Send receipt").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
