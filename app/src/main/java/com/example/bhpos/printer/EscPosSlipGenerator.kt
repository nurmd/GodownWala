package com.example.bhpos.printer

import com.example.bhpos.domain.model.StockTransaction
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PrintOptions(
    val showHeader: Boolean = true,
    val showSlipMeta: Boolean = true,
    val showCustomer: Boolean = true,
    val showSite: Boolean = true,
    val showTransport: Boolean = true,
    val showChallanEwb: Boolean = true,
    val showBatchBay: Boolean = true,
    val showAmount: Boolean = true,
    val showQrVerification: Boolean = true,
    val showSignatures: Boolean = true
) {
    fun toJson(): String {
        return """{"showHeader":$showHeader,"showSlipMeta":$showSlipMeta,"showCustomer":$showCustomer,"showSite":$showSite,"showTransport":$showTransport,"showChallanEwb":$showChallanEwb,"showBatchBay":$showBatchBay,"showAmount":$showAmount,"showQrVerification":$showQrVerification,"showSignatures":$showSignatures}"""
    }

    companion object {
        fun fromJson(jsonStr: String?): PrintOptions {
            if (jsonStr.isNullOrBlank() || jsonStr == "{}") return PrintOptions()
            return try {
                fun parseBool(key: String, default: Boolean): Boolean {
                    val pattern = Regex("\"$key\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
                    val match = pattern.find(jsonStr) ?: return default
                    return match.groupValues[1].equals("true", ignoreCase = true)
                }
                PrintOptions(
                    showHeader = parseBool("showHeader", true),
                    showSlipMeta = parseBool("showSlipMeta", true),
                    showCustomer = parseBool("showCustomer", true),
                    showSite = parseBool("showSite", true),
                    showTransport = parseBool("showTransport", true),
                    showChallanEwb = parseBool("showChallanEwb", true),
                    showBatchBay = parseBool("showBatchBay", true),
                    showAmount = parseBool("showAmount", true),
                    showQrVerification = parseBool("showQrVerification", true),
                    showSignatures = parseBool("showSignatures", true)
                )
            } catch (_: Exception) {
                PrintOptions()
            }
        }
    }
}

object EscPosSlipGenerator {

    private val dateFormat = SimpleDateFormat("dd-MMM-yyyy", Locale.ENGLISH)
    private val timeFormat = SimpleDateFormat("hh:mm a", Locale.ENGLISH)

    @JvmOverloads
    fun generatePreviewText(
        tx: StockTransaction,
        paperWidthMm: Int = 80,
        options: PrintOptions = PrintOptions()
    ): String {
        val width = if (paperWidthMm == 58) 32 else 48
        val dividerEqual = "=".repeat(width)
        val dividerDash = "-".repeat(width)

        val dateStr = dateFormat.format(Date(tx.timestamp))
        val timeStr = timeFormat.format(Date(tx.timestamp))

        val sb = StringBuilder()

        // 1. Header & Contact
        if (options.showHeader) {
            sb.append(dividerEqual).append("\n")
            sb.append(centerText("GODOWN MANAGER", width)).append("\n")
            sb.append(centerText("CENTRAL DEPOT", width)).append("\n")
            val operator = tx.dispatchedBy.ifBlank { "Admin" }
            sb.append(centerText("Operator: $operator", width)).append("\n")
        }

        // Title Banner
        sb.append(dividerEqual).append("\n")
        sb.append(centerText("** GATE PASS / DISPATCH SLIP **", width)).append("\n")
        sb.append(dividerDash).append("\n")

        // 2. Slip Meta
        if (options.showSlipMeta) {
            sb.append(twoCol("Slip No: ${tx.slipNo}", "BAY 2 OUTWARD", width)).append("\n")
            sb.append(twoCol("Date: $dateStr", "Time: $timeStr", width)).append("\n")
            sb.append(dividerDash).append("\n")
        }

        // 3. Party Details
        val hasParty = options.showCustomer || options.showSite || options.showTransport || options.showChallanEwb
        if (hasParty) {
            sb.append("PARTY DETAILS:\n")
            if (paperWidthMm == 58) {
                if (options.showCustomer) {
                    appendWrappedField(sb, "Customer: ", tx.partyName, width)
                    if (tx.customerPhone.isNotBlank()) appendWrappedField(sb, "Cust Mob: ", tx.customerPhone, width)
                }
                if (options.showSite && tx.destinationSite.isNotBlank()) appendWrappedField(sb, "Site    : ", tx.destinationSite, width)
                if (options.showTransport) {
                    appendWrappedField(sb, "Vehicle : ", tx.vehicleNo, width)
                    appendWrappedField(sb, "Driver  : ", tx.driverName, width)
                    if (tx.driverPhone.isNotBlank()) appendWrappedField(sb, "Phone   : ", tx.driverPhone, width)
                }
                if (options.showChallanEwb) {
                    appendWrappedField(sb, "Challan : ", tx.challanNo, width)
                    if (tx.ewbNo.isNotBlank()) appendWrappedField(sb, "E-Way B : ", tx.ewbNo, width)
                }
            } else {
                if (options.showCustomer) {
                    appendWrappedField(sb, "  Customer: ", tx.partyName, width)
                    if (tx.customerPhone.isNotBlank()) appendWrappedField(sb, "  Cust Mob: ", tx.customerPhone, width)
                }
                if (options.showSite && tx.destinationSite.isNotBlank()) appendWrappedField(sb, "  Site: ", tx.destinationSite, width)
                if (options.showTransport) {
                    appendWrappedField(sb, "  Vehicle : ", tx.vehicleNo, width)
                    val driverInfo = if (tx.driverPhone.isNotBlank()) "${tx.driverName} (${tx.driverPhone})" else tx.driverName
                    appendWrappedField(sb, "  Driver  : ", driverInfo, width)
                }
                if (options.showChallanEwb) {
                    appendWrappedField(sb, "  Challan : ", tx.challanNo, width)
                    if (tx.ewbNo.isNotBlank()) appendWrappedField(sb, "  E-Way B : ", tx.ewbNo, width)
                }
            }
            sb.append(dividerDash).append("\n")
        }

        // 4. Items Table (names shown large; quantity centred horizontally with a
        // dashed leader from the name; no dashes after the qty; MT right-aligned below)
        sb.append(twoCol("ITEM / BATCH", "QTY / WT", width)).append("\n")
        sb.append(dividerDash).append("\n")

        for (item in tx.items) {
            val nameLine = item.productName.trim().ifBlank { "Item" }
            val wtStr = String.format(Locale.ENGLISH, "%.2f", item.metricTons)
            val qtyStr = "${item.quantityBags}"
            val mtStr = "${wtStr}MT"
            val nameLimit = centeredQtyNameLimit(qtyStr, width)
            val nameLines = wrapText(nameLine, nameLimit)
            nameLines.forEachIndexed { idx, line ->
                if (idx == 0) {
                    sb.append(centeredQtyLine(line, qtyStr, width)).append("\n")
                } else {
                    sb.append(line).append("\n")
                }
            }
            sb.append(twoCol("", mtStr, width)).append("\n")
            if (options.showBatchBay && paperWidthMm != 58) {
                sb.append("  [${item.bayLocation} | Batch: ${item.batchNo}]\n")
            } else if (options.showBatchBay && paperWidthMm == 58) {
                sb.append("  [${item.batchNo}]\n")
            }
        }

        sb.append(dividerDash).append("\n")

        // 5. Totals
        sb.append(twoCol("TOTAL QUANTITY:", "${tx.totalBags} UNITS", width)).append("\n")
        sb.append(twoCol("TOTAL NET WT:", String.format(Locale.ENGLISH, "%.2f MT", tx.totalMetricTons), width)).append("\n")
        if (options.showAmount) {
            sb.append(twoCol("TOTAL VALUE:", String.format(Locale.ENGLISH, "INR %.2f", tx.totalAmount), width)).append("\n")
        }
        sb.append(dividerEqual).append("\n")

        // 6. QR Code Verification
        if (options.showQrVerification) {
            sb.append(centerText("[QR CODE VERIFICATION]", width)).append("\n")
            if (paperWidthMm == 58) {
                sb.append(centerText("SLIP: ${tx.slipNo}", width)).append("\n")
                sb.append(centerText("TRUCK: ${tx.vehicleNo}", width)).append("\n")
            } else {
                sb.append(centerText("SLIP-ID: ${tx.slipNo} | TRUCK: ${tx.vehicleNo}", width)).append("\n")
            }
            sb.append(dividerDash).append("\n")
        }

        // 7. Signatures
        if (options.showSignatures) {
            sb.append("\n\n")
            sb.append(twoCol("Driver Signature", "Gate Officer", width)).append("\n")
            sb.append(dividerEqual).append("\n")
        }

        return sb.toString()
    }

    private val CMD_INIT = byteArrayOf(0x1B, 0x40) // ESC @
    private val CMD_BOLD_ON = byteArrayOf(0x1B, 0x45, 0x01) // ESC E 1
    private val CMD_BOLD_OFF = byteArrayOf(0x1B, 0x45, 0x00) // ESC E 0
    private val CMD_DOUBLE_STRIKE_ON = byteArrayOf(0x1B, 0x47, 0x01) // ESC G 1 (Extra bold double-strike)
    private val CMD_DOUBLE_STRIKE_OFF = byteArrayOf(0x1B, 0x47, 0x00) // ESC G 0
    private val CMD_NORMAL_SIZE = byteArrayOf(0x1D, 0x21, 0x00) // GS ! 0 (Normal size)
    // GS ! n: bits 0-3 = height magnification, bits 4-7 = width magnification.
    // 0x01 = double height, normal width (tall text without doubling the line's column count).
    private val CMD_DOUBLE_HEIGHT = byteArrayOf(0x1D, 0x21, 0x01)

    @JvmOverloads
    fun generateEscPosBytes(
        tx: StockTransaction,
        paperWidthMm: Int = 80,
        options: PrintOptions = PrintOptions()
    ): ByteArray {
        val out = ByteArrayOutputStream()

        // ESC @: Initialize printer
        out.write(CMD_INIT)

        val width = if (paperWidthMm == 58) 32 else 48
        val dividerEqual = "=".repeat(width)
        val dividerDash = "-".repeat(width)

        val dateStr = dateFormat.format(Date(tx.timestamp))
        val timeStr = timeFormat.format(Date(tx.timestamp))

        // 1. Header & Contact
        if (options.showHeader) {
            out.write((dividerEqual + "\n").toByteArray(Charsets.US_ASCII))
            out.write(CMD_BOLD_ON)
            out.write((centerText("GODOWN MANAGER", width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write((centerText("CENTRAL DEPOT", width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write(CMD_BOLD_OFF)
            val operator = tx.dispatchedBy.ifBlank { "Admin" }
            out.write((centerText("Operator: $operator", width) + "\n").toByteArray(Charsets.US_ASCII))
        }

        // Title Banner
        out.write((dividerEqual + "\n").toByteArray(Charsets.US_ASCII))
        out.write(CMD_BOLD_ON)
        out.write((centerText("** GATE PASS / DISPATCH SLIP **", width) + "\n").toByteArray(Charsets.US_ASCII))
        out.write(CMD_BOLD_OFF)
        out.write((dividerDash + "\n").toByteArray(Charsets.US_ASCII))

        // 2. Slip Meta
        if (options.showSlipMeta) {
            out.write((twoCol("Slip No: ${tx.slipNo}", "BAY 2 OUTWARD", width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write((twoCol("Date: $dateStr", "Time: $timeStr", width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write((dividerDash + "\n").toByteArray(Charsets.US_ASCII))
        }

        // 3. Party Details
        val hasParty = options.showCustomer || options.showSite || options.showTransport || options.showChallanEwb
        if (hasParty) {
            val sb = StringBuilder()
            sb.append("PARTY DETAILS:\n")
            if (paperWidthMm == 58) {
                if (options.showCustomer) {
                    appendWrappedField(sb, "Customer: ", tx.partyName, width)
                    if (tx.customerPhone.isNotBlank()) appendWrappedField(sb, "Cust Mob: ", tx.customerPhone, width)
                }
                if (options.showSite && tx.destinationSite.isNotBlank()) appendWrappedField(sb, "Site    : ", tx.destinationSite, width)
                if (options.showTransport) {
                    appendWrappedField(sb, "Vehicle : ", tx.vehicleNo, width)
                    appendWrappedField(sb, "Driver  : ", tx.driverName, width)
                    if (tx.driverPhone.isNotBlank()) appendWrappedField(sb, "Phone   : ", tx.driverPhone, width)
                }
                if (options.showChallanEwb) {
                    appendWrappedField(sb, "Challan : ", tx.challanNo, width)
                    if (tx.ewbNo.isNotBlank()) appendWrappedField(sb, "E-Way B : ", tx.ewbNo, width)
                }
            } else {
                if (options.showCustomer) {
                    appendWrappedField(sb, "  Customer: ", tx.partyName, width)
                    if (tx.customerPhone.isNotBlank()) appendWrappedField(sb, "  Cust Mob: ", tx.customerPhone, width)
                }
                if (options.showSite && tx.destinationSite.isNotBlank()) appendWrappedField(sb, "  Site: ", tx.destinationSite, width)
                if (options.showTransport) {
                    appendWrappedField(sb, "  Vehicle : ", tx.vehicleNo, width)
                    val driverInfo = if (tx.driverPhone.isNotBlank()) "${tx.driverName} (${tx.driverPhone})" else tx.driverName
                    appendWrappedField(sb, "  Driver  : ", driverInfo, width)
                }
                if (options.showChallanEwb) {
                    appendWrappedField(sb, "  Challan : ", tx.challanNo, width)
                    if (tx.ewbNo.isNotBlank()) appendWrappedField(sb, "  E-Way B : ", tx.ewbNo, width)
                }
            }
            sb.append(dividerDash).append("\n")
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        }

        // 4. Items Table Header
        val headerCol = twoCol("ITEM / BATCH", "QTY / WT", width)
        out.write(CMD_BOLD_ON)
        out.write((headerCol + "\n").toByteArray(Charsets.US_ASCII))
        out.write(CMD_BOLD_OFF)
        out.write((dividerDash + "\n").toByteArray(Charsets.US_ASCII))

        // Items: the product name and quantity are printed tall (double height, normal
        // width) on the same line; the quantity sits in the horizontal centre of the
        // row with a dashed leader from the name to the qty (nothing after the qty).
        // The weight is a small normal-size line right-aligned on the far right below.
        // NOTE: GS ! n uses bits 0-3 for height and bits 4-7 for width, so double
        // height is 0x01 (0x10 would be double WIDTH and would wrap the qty column).
        for (item in tx.items) {
            val nameLine = item.productName.trim().ifBlank { "Item" }
            val wtStr = String.format(Locale.ENGLISH, "%.2f", item.metricTons)
            val qtyStr = "${item.quantityBags}"
            val mtStr = "${wtStr}MT"
            val nameLimit = centeredQtyNameLimit(qtyStr, width)

            out.write(CMD_BOLD_ON)
            out.write(CMD_DOUBLE_STRIKE_ON)
            out.write(CMD_DOUBLE_HEIGHT)
            wrapText(nameLine, nameLimit).forEachIndexed { idx, line ->
                if (idx == 0) {
                    // Name and qty are both tall; leader dashes run from name to qty.
                    out.write((centeredQtyLine(line, qtyStr, width) + "\n").toByteArray(Charsets.US_ASCII))
                } else {
                    out.write((line + "\n").toByteArray(Charsets.US_ASCII))
                }
            }
            // Small weight line kept right-aligned at the far right.
            out.write(CMD_NORMAL_SIZE)
            out.write(CMD_DOUBLE_STRIKE_OFF)
            out.write((twoCol("", mtStr, width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write(CMD_BOLD_OFF)

            if (options.showBatchBay && paperWidthMm != 58) {
                out.write(("  [${item.bayLocation} | Batch: ${item.batchNo}]\n").toByteArray(Charsets.US_ASCII))
            } else if (options.showBatchBay && paperWidthMm == 58) {
                out.write(("  [${item.batchNo}]\n").toByteArray(Charsets.US_ASCII))
            }
        }

        out.write((dividerDash + "\n").toByteArray(Charsets.US_ASCII))

        // 5. Totals (Bold)
        out.write(CMD_BOLD_ON)
        out.write(CMD_DOUBLE_STRIKE_ON)
        out.write((twoCol("TOTAL QUANTITY:", "${tx.totalBags} UNITS", width) + "\n").toByteArray(Charsets.US_ASCII))
        out.write((twoCol("TOTAL NET WT:", String.format(Locale.ENGLISH, "%.2f MT", tx.totalMetricTons), width) + "\n").toByteArray(Charsets.US_ASCII))
        if (options.showAmount) {
            out.write((twoCol("TOTAL VALUE:", String.format(Locale.ENGLISH, "INR %.2f", tx.totalAmount), width) + "\n").toByteArray(Charsets.US_ASCII))
        }
        out.write(CMD_DOUBLE_STRIKE_OFF)
        out.write(CMD_BOLD_OFF)
        out.write((dividerEqual + "\n").toByteArray(Charsets.US_ASCII))

        // 6. QR Code Verification
        if (options.showQrVerification) {
            out.write((centerText("[QR CODE VERIFICATION]", width) + "\n").toByteArray(Charsets.US_ASCII))
            if (paperWidthMm == 58) {
                out.write((centerText("SLIP: ${tx.slipNo}", width) + "\n").toByteArray(Charsets.US_ASCII))
                out.write((centerText("TRUCK: ${tx.vehicleNo}", width) + "\n").toByteArray(Charsets.US_ASCII))
            } else {
                out.write((centerText("SLIP-ID: ${tx.slipNo} | TRUCK: ${tx.vehicleNo}", width) + "\n").toByteArray(Charsets.US_ASCII))
            }
            out.write((dividerDash + "\n").toByteArray(Charsets.US_ASCII))
        }

        // 7. Signatures
        if (options.showSignatures) {
            out.write("\n\n".toByteArray(Charsets.US_ASCII))
            out.write((twoCol("Driver Signature", "Gate Officer", width) + "\n").toByteArray(Charsets.US_ASCII))
            out.write((dividerEqual + "\n").toByteArray(Charsets.US_ASCII))
        }

        // Feed paper past tear bar (5 lines)
        out.write("\n\n\n\n\n".toByteArray())

        return out.toByteArray()
    }

    @JvmOverloads
    fun generateTestSlipText(
        printerName: String,
        macAddress: String,
        paperWidthMm: Int = 80,
        isFailover: Boolean = false
    ): String {

        val width = if (paperWidthMm == 58) 32 else 48
        val dividerEqual = "=".repeat(width)
        val dividerDash = "-".repeat(width)

        val dateStr = dateFormat.format(Date())
        val timeStr = timeFormat.format(Date())

        val sb = StringBuilder()
        sb.append(dividerEqual).append("\n")
        sb.append(centerText("GODOWN MANAGER", width)).append("\n")
        sb.append(centerText("BLUETOOTH PRINTER TEST", width)).append("\n")
        sb.append(centerText("CENTRAL DEPOT", width)).append("\n")
        sb.append(dividerDash).append("\n")
        sb.append("Printer: $printerName\n")
        if (macAddress.isNotBlank()) {
            sb.append("MAC    : $macAddress\n")
        }
        if (isFailover) {
            sb.append("Route  : Active Online Failover\n")
        }
        sb.append("Date   : $dateStr  $timeStr\n")
        val formatStr = if (paperWidthMm == 58) "Format : ESC/POS Direct Link\n" else "Format : ESC/POS Standard Direct Link\n"
        sb.append(formatStr)
        sb.append("Paper  : ${paperWidthMm}mm Thermal Roll\n")
        sb.append(dividerDash).append("\n")
        sb.append(centerText("SELF TEST: OK", width)).append("\n")
        sb.append(centerText("COMMUNICATION: VERIFIED", width)).append("\n")
        sb.append(dividerEqual).append("\n")
        sb.append("\n\n")
        sb.append(twoCol("Operator Check", "Hardware Test", width)).append("\n")
        sb.append(dividerEqual).append("\n")
        return sb.toString()
    }

    @JvmOverloads
    fun generateTestSlipBytes(
        printerName: String,
        macAddress: String,
        paperWidthMm: Int = 80,
        isFailover: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // ESC @: Init
        out.write(byteArrayOf(0x1B, 0x40))
        // ESC t 0: Standard character code table (PC437)
        // out.write(byteArrayOf(0x1B, 0x74, 0x00)) // Removed charset command for 58mm compatibility

        val text = generateTestSlipText(printerName, macAddress, paperWidthMm, isFailover)
        out.write(text.toByteArray(Charsets.US_ASCII))

        // Feed paper past tear bar (ESC d 5 feeds 5 lines)
        out.write("\n\n\n\n\n".toByteArray())

        // GS V 1: Partial cut
        // out.write(byteArrayOf(0x1D, 0x56, 0x01)) // Removed cut command for 58mm compatibility
        return out.toByteArray()
    }

    private fun appendWrappedField(sb: StringBuilder, label: String, value: String, width: Int) {
        if (value.isBlank()) return
        val combined = "$label$value"
        if (combined.length <= width) {
            sb.append(combined).append("\n")
            return
        }

        if (width <= 32) {
            // 58mm compact layout:
            // Print clean label on first line, indented word-wrapped value on following line(s)
            sb.append(label.trimEnd()).append("\n")
            val maxValWidth = width - 2 // 2 spaces indent
            var remaining = value.trim()
            while (remaining.isNotEmpty()) {
                if (remaining.length <= maxValWidth) {
                    sb.append("  ").append(remaining).append("\n")
                    break
                }
                val splitIdx = remaining.take(maxValWidth).lastIndexOf(' ')
                val cut = if (splitIdx > 0) splitIdx else maxValWidth
                sb.append("  ").append(remaining.substring(0, cut).trim()).append("\n")
                remaining = remaining.substring(cut).trim()
            }
        } else {
            // 80mm layout:
            // First line has label, wrapped continuation lines indented
            val indent = " ".repeat(label.length)
            var first = true
            var remaining = value.trim()
            while (remaining.isNotEmpty()) {
                val currentIndent = if (first) label else indent
                val allowed = width - currentIndent.length
                if (remaining.length <= allowed) {
                    sb.append(currentIndent).append(remaining).append("\n")
                    break
                }
                val splitIdx = remaining.take(allowed).lastIndexOf(' ')
                val cut = if (splitIdx > 0) splitIdx else allowed
                sb.append(currentIndent).append(remaining.substring(0, cut).trim()).append("\n")
                remaining = remaining.substring(cut).trim()
                first = false
            }
        }
    }

    private fun centerText(text: String, width: Int): String {
        if (text.length >= width) return text.take(width)
        val pad = (width - text.length) / 2
        return " ".repeat(pad) + text
    }

    private fun twoCol(left: String, right: String, width: Int): String {
        val space = width - left.length - right.length
        return if (space > 0) {
            left + " ".repeat(space) + right
        } else if (space == 0) {
            left + right
        } else {
            left + "\n" + right.padStart(width)
        }
    }

    /**
     * Start column (0-based) where the centred quantity begins so that it sits in the
     * horizontal centre of a [width]-column row.
     */
    private fun centeredQtyStart(qtyLength: Int, width: Int): Int =
        ((width - qtyLength) / 2).coerceAtLeast(0)

    /**
     * Maximum width for the item-name line that still leaves room for a space, at least
     * one leader dash and a space before the centred quantity.
     */
    private fun centeredQtyNameLimit(qty: String, width: Int): Int =
        (centeredQtyStart(qty.length, width) - 3).coerceAtLeast(1)

    /**
     * Item row with [left] (name) at the left and [right] (quantity) horizontally
     * centred, joined by a dashed leader and padded with spaces after the quantity
     * (no dashes after the qty). e.g. width 32: `Dalmia ------- 1` with `1` at col 16.
     */
    private fun centeredQtyLine(left: String, right: String, width: Int): String {
        val start = centeredQtyStart(right.length, width)
        val gap = start - left.length
        val head = when {
            gap >= 3 -> left + " " + "-".repeat(gap - 2) + " "
            gap > 0 -> left + " ".repeat(gap)
            else -> "$left "
        }
        return (head + right).padEnd(width)
    }

    private fun threeCol(c1: String, c2: String, c3: String, width: Int): String {
        val col3Width = if (width >= 48) 10 else 8
        val col2Width = if (width >= 48) 10 else 8
        val col1Width = maxOf(1, width - col2Width - col3Width)

        val trimmedC1 = if (c1.length > col1Width) c1.take(col1Width - 1) + " " else c1.padEnd(col1Width)
        val trimmedC2 = c2.padStart(col2Width)
        val trimmedC3 = c3.padStart(col3Width)
        return trimmedC1 + trimmedC2 + trimmedC3
    }

    /**
     * Word-wraps [text] to [maxWidth] columns (used for the double-size item name lines,
     * which have half the printer's column count). Long words are split hard.
     */
    private fun wrapText(text: String, maxWidth: Int): List<String> {
        val limit = maxOf(1, maxWidth)
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf("")
        val lines = mutableListOf<String>()
        val cur = StringBuilder()
        fun flush() {
            if (cur.isNotEmpty()) {
                lines.add(cur.toString())
                cur.setLength(0)
            }
        }
        for (raw in words) {
            var word = raw
            while (word.length > limit) {
                flush()
                lines.add(word.substring(0, limit))
                word = word.substring(limit)
            }
            if (word.isEmpty()) continue
            if (cur.isEmpty()) {
                cur.append(word)
            } else if (cur.length + 1 + word.length <= limit) {
                cur.append(' ').append(word)
            } else {
                flush()
                cur.append(word)
            }
        }
        flush()
        return lines
    }
}
