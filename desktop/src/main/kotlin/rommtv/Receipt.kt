package rommtv

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.swordfish.lemuroid.lib.romm.Contracts
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO

/** The "official" receipt for finished contracts, to send to whoever lost: like ContractReceipt in the Android app. */
object Receipt {
    class Line(val contract: Contracts.Contract, val standings: List<Contracts.Standing>) {
        val winner get() = standings.firstOrNull()?.takeIf { it.score > 0 }?.user
        val losers get() = contract.participants.filterNot { it.equals(winner, true) }
    }

    private const val WIDTH = 1080
    private const val MARGIN = 72f
    private val PAPER = Color(250, 248, 240)
    private val INK = Color(28, 28, 30)
    private val FADED = Color(110, 110, 116)
    private val STAMP = Color(198, 40, 40, 200)

    private sealed class Row(val height: Float) {
        class Text(val text: String, val size: Float, val bold: Boolean, val center: Boolean, val color: Color) : Row(size * 1.45f)

        class Pair(val left: String, val right: String, val size: Float, val bold: Boolean) : Row(size * 1.45f)

        class Rule(val dashed: Boolean) : Row(34f)

        class Space(h: Float) : Row(h)

        class Barcode(val seed: String) : Row(150f)

        class Qr(val url: String, val caption: List<String>) : Row(280f)
    }

    private val family by lazy { listOf("Consolas", "Courier New").firstOrNull { it in GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames } ?: Font.MONOSPACED }

    private fun font(size: Float, bold: Boolean) = Font(family, if (bold) Font.BOLD else Font.PLAIN, 1).deriveFont(size)

    fun number(lines: List<Line>): String =
        "RTV-" + MessageDigest.getInstance("SHA-1").digest(lines.joinToString { it.contract.collectionId.toString() }.toByteArray()).take(4).joinToString("") { "%02X".format(it) }

    fun draw(lines: List<Line>, issuedBy: String, server: String): BufferedImage {
        val measure = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics()

        fun width(text: String, size: Float, bold: Boolean) = measure.getFontMetrics(font(size, bold)).stringWidth(text).toFloat()

        fun wrap(text: String, size: Float, bold: Boolean): List<String> {
            val out = mutableListOf<String>()
            for (word in text.split(' ')) {
                val longer = if (out.isEmpty()) word else out.last() + " " + word
                if (out.isNotEmpty() && width(longer, size, bold) <= WIDTH - 2 * MARGIN) {
                    out[out.lastIndex] = longer
                } else {
                    // One word too long for a line is split where it has to be
                    var rest = word
                    while (width(rest, size, bold) > WIDTH - 2 * MARGIN) {
                        val fits = rest.indices.last { width(rest.take(it + 1), size, bold) <= WIDTH - 2 * MARGIN } + 1
                        out += rest.take(fits)
                        rest = rest.drop(fits)
                    }
                    out += rest
                }
            }
            return out
        }
        val rows = mutableListOf<Row>()

        fun text(t: String, size: Float = 34f, bold: Boolean = false, center: Boolean = false, color: Color = INK) = wrap(t, size, bold).forEach { rows += Row.Text(it, size, bold, center, color) }

        fun pair(left: String, right: String, size: Float, bold: Boolean = false) = run { rows += Row.Pair(left, right, size, bold) }

        fun space(h: Float) = run { rows += Row.Space(h) }
        val now = Date()
        val billed = lines.flatMap { it.losers }.distinctBy { it.lowercase() }
        space(70f)
        text("GAMING", 84f, true, true)
        text("CONTRACT SETTLEMENT", 40f, true, true)
        text("OFFICIAL RECEIPT", 30f, false, true, FADED)
        space(20f)
        rows += Row.Rule(false)
        pair("RECEIPT NO.", number(lines), 30f)
        pair("ISSUED", SimpleDateFormat("MMM d, yyyy  h:mm a", Locale.US).format(now), 30f)
        pair("ISSUED BY", issuedBy, 30f)
        pair("BILLED TO", billed.joinToString(", ").ifBlank { "-" }, 30f, true)
        rows += Row.Rule(false)
        lines.forEachIndexed { i, line ->
            val c = line.contract
            val day = SimpleDateFormat("MMM d, yyyy", Locale.US)
            space(10f)
            text("#${i + 1}  ${c.game.uppercase()}", 36f, true)
            if (c.platform.isNotBlank()) text(c.platform, 28f, color = FADED)
            text("TERM  ${day.format(Date(c.start))} - ${day.format(Date(c.end))}", 28f)
            text("LENGTH  ${Contracts.durationName(c.duration).uppercase()}", 28f)
            space(6f)
            for (s in line.standings) pair("  ${s.user}", "${s.score} / ${s.total} ${s.unit}", 30f, s.user.equals(line.winner, true))
            space(6f)
            pair("WINNER", line.winner ?: "NO WINNER", 32f, true)
            pair("OWED BY", line.losers.joinToString(", ").ifBlank { "-" }, 32f, true)
            text("PAYOUT DUE:", 30f, true)
            text("1 x ${c.reward.uppercase()}", 34f, true)
            rows += Row.Rule(true)
        }
        space(8f)
        pair("ITEMS OWED", "${lines.size}", 36f, true)
        pair("STATUS", "UNPAID", 36f, true)
        pair("AMOUNT DUE", "IN FULL", 36f, true)
        rows += Row.Rule(false)
        space(10f)
        text("Payment is due upon receipt. Late payment may result in a severe \"gay guy\" status on your account.", 26f, center = true, color = FADED)
        space(16f)
        rows += Row.Barcode(number(lines))
        text(number(lines), 26f, center = true, color = FADED)
        space(16f)
        text("*** THANK YOU FOR PLAYING ***", 32f, true, true)
        text("Verified by RetroAchievements", 24f, center = true, color = FADED)
        space(36f)
        text("GAMING", 72f, true, true)
        space(10f)
        rows += Row.Qr(server.trimEnd('/') + "/collection/" + lines.first().contract.collectionId, listOf("Check the receipts.", "Scan to see the", if (lines.size == 1) "contract on RomM." else "first contract on RomM."))
        text(SimpleDateFormat("MM/dd/yy        HH:mm:ss", Locale.US).format(now), 28f, center = true)
        space(80f)
        measure.dispose()
        return paint(rows)
    }

    private fun paint(rows: List<Row>): BufferedImage {
        val height = rows.sumOf { it.height.toDouble() }.toInt()
        val image = BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        // Paper with torn edges at the top and bottom
        val tooth = 22f
        val paper = Path2D.Float().apply { moveTo(0f, tooth) }
        val teeth = (WIDTH / tooth).toInt() + 1
        for (i in 1..teeth) paper.lineTo(i * tooth, if (i % 2 == 1) 0f else tooth)
        paper.lineTo(teeth * tooth, height - tooth)
        for (i in teeth - 1 downTo 0) paper.lineTo(i * tooth, if (i % 2 == 1) height.toFloat() else height - tooth)
        paper.closePath()
        g.color = PAPER
        g.fill(paper)

        val right = WIDTH - MARGIN
        var y = 0f

        fun line(x1: Float, x2: Float, at: Float, stroke: BasicStroke) {
            g.stroke = stroke
            g.draw(java.awt.geom.Line2D.Float(x1, at, x2, at))
        }

        fun dashes(width: Float, vararg pattern: Float) = BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, pattern, 0f)
        for (row in rows) {
            g.color = INK
            when (row) {
                is Row.Text -> {
                    g.font = font(row.size, row.bold)
                    g.color = row.color
                    g.drawString(row.text, if (row.center) (WIDTH - g.fontMetrics.stringWidth(row.text)) / 2f else MARGIN, y + row.size)
                }
                is Row.Pair -> {
                    g.font = font(row.size, row.bold)
                    var value = row.right
                    while (value.length > 4 && g.fontMetrics.stringWidth(value) > (right - MARGIN) * 0.68f) value = value.dropLast(2) + "…"
                    val end = right - g.fontMetrics.stringWidth(value)
                    var left = row.left
                    while (left.isNotEmpty() && MARGIN + g.fontMetrics.stringWidth(left) > end - 24f) left = left.dropLast(1)
                    g.drawString(left, MARGIN, y + row.size)
                    g.drawString(value, end, y + row.size)
                    val from = MARGIN + g.fontMetrics.stringWidth(left) + 12f
                    g.color = FADED
                    if (end - 12f > from) line(from, end - 12f, y + row.size - 4f, dashes(2f, 2f, 8f))
                }
                is Row.Rule -> line(MARGIN, right, y + row.height / 2, if (row.dashed) dashes(2f, 14f, 10f) else BasicStroke(4f))
                is Row.Barcode -> {
                    val bytes = MessageDigest.getInstance("SHA-256").digest(row.seed.toByteArray())
                    var x = MARGIN + 60f
                    var i = 0
                    while (x < right - 60f) {
                        val b = bytes[i++ % bytes.size].toInt() and 0xFF
                        val w = 3f + (b % 4) * 3f
                        g.fill(java.awt.geom.Rectangle2D.Float(x, y + 10f, w, row.height - 20f))
                        x += w + 4f + ((b shr 4) % 3) * 3f
                    }
                }
                is Row.Qr -> {
                    val size = 250
                    val left = (MARGIN + 40f).toInt()
                    val code = QRCodeWriter().encode(row.url, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
                    for (qx in 0 until size) for (qy in 0 until size) if (code[qx, qy]) g.fillRect(left + qx, y.toInt() + 10 + qy, 1, 1)
                    row.caption.forEachIndexed { i, words ->
                        g.font = font(if (i == 0) 34f else 38f, i > 0)
                        g.drawString(words, left + size + 36f, y + 70f + (if (i == 0) 0f else 58f + (i - 1) * 52f))
                    }
                }
                is Row.Space -> Unit
            }
            y += row.height
        }
        // The stamp across the top
        val x = WIDTH * 0.72f
        g.rotate(Math.toRadians(-14.0), x.toDouble(), 330.0)
        g.color = STAMP
        g.stroke = BasicStroke(7f)
        g.draw(java.awt.geom.RoundRectangle2D.Float(x - 230f, 270f, 460f, 90f, 24f, 24f))
        g.font = font(56f, true)
        g.drawString("PAYMENT DUE", x - g.fontMetrics.stringWidth("PAYMENT DUE") / 2f, 335f)
        g.dispose()
        return image
    }

    fun save(image: BufferedImage, name: String): File {
        val folder = File(System.getProperty("user.home"), "Pictures/RomM TV").apply { mkdirs() }
        return File(folder, "$name.png").also { ImageIO.write(image, "png", it) }
    }

    fun copy(image: BufferedImage) {
        // Without the see-through edges: many programs paste those as black
        val flat = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        flat.createGraphics().apply {
            color = Color.WHITE
            fillRect(0, 0, flat.width, flat.height)
            drawImage(image, 0, 0, null)
            dispose()
        }
        Toolkit.getDefaultToolkit().systemClipboard.setContents(
            object : Transferable {
                override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.imageFlavor

                override fun getTransferData(flavor: DataFlavor): Any = flat
            },
            null,
        )
    }
}
