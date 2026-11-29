package com.example.customerstatements

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.text.DecimalFormat
import kotlin.math.abs

data class StatementEntry(
    val date: String,
    val docType: String,
    val description: String,
    val debit: Double,
    val credit: Double,
    val balance: Double
)

data class CustomerDetailedRecord(
    val customerCode: String,
    val customerName: String,
    val openingBalance: Double,
    val closingBalance: Double,
    val lastInvoiceAmount: Double,
    val lastInvoiceDate: String,
    val lastPaymentAmount: Double,
    val lastPaymentDate: String,
    val entries: List<StatementEntry>
) {
    val displayTitle: String
        get() = if (customerCode.isNotBlank()) "$customerCode - $customerName" else customerName
}

data class CustomerSummary(
    val customerName: String,
    val entryCount: Int,
    val totalDebit: Double,
    val totalCredit: Double,
    val finalBalance: Double,
    val lastPaymentAmount: Double,
    val lastPaymentDate: String,
    val lastInvoiceAmount: Double,
    val lastInvoiceDate: String
)

class StatementEngine {

    fun parseDetailedCustomersFromPdf(inputStream: InputStream): List<CustomerDetailedRecord> {
        val rawBytes = inputStream.use { it.readBytes() }
        val text = extractReadableTextFromPdfBytes(rawBytes)

        val customerHeaderRegex = Regex(
            """(?:رقم\s*العميل|رقم\s*الحساب)\s*[:\-]?\s*(\d{3,6})\s*([^\r\n]+)"""
        )

        data class HeaderMatch(val range: IntRange, val code: String, val name: String)

        val headers = mutableListOf<HeaderMatch>()
        customerHeaderRegex.findAll(text).forEach { match ->
            val code = normalizeArabicDigits(match.groupValues[1].trim())
            val rawName = cleanCustomerName(match.groupValues[2])
            if (rawName.isNotBlank() && !isTableNoise(rawName)) {
                val prev = headers.lastOrNull()
                val sameCustomerNearby = prev != null &&
                    prev.code == code &&
                    (match.range.first - prev.range.last) < 600
                if (!sameCustomerNearby) {
                    headers.add(HeaderMatch(match.range, code, rawName))
                }
            }
        }

        if (headers.isEmpty()) {
            val fallbackEntries = parseGenericLinesToEntries(text)
            val fallbackSummary = summarizeCustomer("عميل", fallbackEntries)
            return listOf(
                CustomerDetailedRecord(
                    customerCode = "",
                    customerName = "عميل",
                    openingBalance = 0.0,
                    closingBalance = fallbackSummary.finalBalance,
                    lastInvoiceAmount = fallbackSummary.lastInvoiceAmount,
                    lastInvoiceDate = fallbackSummary.lastInvoiceDate,
                    lastPaymentAmount = fallbackSummary.lastPaymentAmount,
                    lastPaymentDate = fallbackSummary.lastPaymentDate,
                    entries = fallbackEntries
                )
            )
        }

        val groupedByCustomer = linkedMapOf<String, MutableList<String>>()
        headers.forEachIndexed { idx, header ->
            val startIdx = header.range.last + 1
            val endIdx = if (idx + 1 < headers.size) headers[idx + 1].range.first else text.length
            val section = if (startIdx < endIdx) text.substring(startIdx, endIdx) else ""
            val key = "${header.code}|${header.name}"
            groupedByCustomer.getOrPut(key) { mutableListOf() }.add(section)
        }

        return groupedByCustomer.map { (key, sections) ->
            val parts = key.split("|", limit = 2)
            val code = parts[0]
            val name = parts.getOrElse(1) { "عميل" }
            val mergedSection = sections.joinToString("\n")
            buildCustomerRecord(code, name, mergedSection)
        }
    }

    fun buildCustomerRecord(
        customerCode: String,
        customerName: String,
        sectionText: String
    ): CustomerDetailedRecord {
        val entries = parseGenericLinesToEntries(sectionText)

        val openingBalance = extractOpeningBalance(sectionText)
        val closingBalance = extractClosingBalance(sectionText)
            ?: entries.lastOrNull()?.balance
            ?: openingBalance

        val lastInvoiceEntry = entries.lastOrNull { entry ->
            entry.debit > 0.0 ||
                entry.docType.contains("فاتورة", ignoreCase = true) ||
                entry.description.contains("فاتورة", ignoreCase = true)
        }

        val lastPaymentEntry = entries.lastOrNull { entry ->
            entry.credit > 0.0 ||
                entry.docType.contains("سند", ignoreCase = true) ||
                entry.description.contains("سند", ignoreCase = true) ||
                entry.description.contains("دفعه", ignoreCase = true) ||
                entry.description.contains("دفعة", ignoreCase = true) ||
                entry.description.contains("سداد", ignoreCase = true)
        }

        val lastInvoiceAmount = lastInvoiceEntry?.debit?.takeIf { it > 0.0 }
            ?: lastInvoiceEntry?.balance
            ?: 0.0

        val lastPaymentAmount = lastPaymentEntry?.credit?.takeIf { it > 0.0 }
            ?: lastPaymentEntry?.balance
            ?: 0.0

        return CustomerDetailedRecord(
            customerCode = customerCode,
            customerName = customerName,
            openingBalance = openingBalance,
            closingBalance = closingBalance,
            lastInvoiceAmount = lastInvoiceAmount,
            lastInvoiceDate = lastInvoiceEntry?.date.orEmpty(),
            lastPaymentAmount = lastPaymentAmount,
            lastPaymentDate = lastPaymentEntry?.date.orEmpty(),
            entries = entries
        )
    }

    fun generateCustomerStatementPdf(
        context: Context,
        record: CustomerDetailedRecord
    ): File {
        val safeName = record.displayTitle
            .replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
            .take(40)
            .ifBlank { "statement" }
        val outFile = File(context.cacheDir, "كشف_حساب_$safeName.pdf")

        val pdfDocument = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 36f
        val fmt = DecimalFormat("#,##0.##")

        var pageNumber = 1
        var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        var page = pdfDocument.startPage(pageInfo)
        var canvas: Canvas = page.canvas

        val titlePaint = Paint().apply {
            color = Color.parseColor("#1E3A5F")
            textSize = 16f
            isFakeBoldText = true
            textAlign = Paint.Align.RIGHT
        }

        val subHeaderPaint = Paint().apply {
            color = Color.parseColor("#334155")
            textSize = 11f
            textAlign = Paint.Align.RIGHT
        }

        val boldPaint = Paint().apply {
            color = Color.parseColor("#0F172A")
            textSize = 11f
            isFakeBoldText = true
            textAlign = Paint.Align.RIGHT
        }

        val cellPaint = Paint().apply {
            color = Color.parseColor("#1E293B")
            textSize = 9.5f
            textAlign = Paint.Align.RIGHT
        }

        val linePaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 1f
        }

        fun drawPageTop(yStart: Float): Float {
            var y = yStart
            canvas.drawText("مؤسسة الربيدي للمستلزمات الطبية - كشف حساب عميل", pageWidth - margin, y, titlePaint)
            y += 20f
            canvas.drawText("العميل: ${record.displayTitle}", pageWidth - margin, y, boldPaint)
            y += 16f
            val invInfo = if (record.lastInvoiceDate.isNotBlank()) {
                "${fmt.format(record.lastInvoiceAmount)}$ (${record.lastInvoiceDate})"
            } else {
                "${fmt.format(record.lastInvoiceAmount)}$"
            }
            val payInfo = if (record.lastPaymentDate.isNotBlank()) {
                "${fmt.format(record.lastPaymentAmount)}$ (${record.lastPaymentDate})"
            } else {
                "${fmt.format(record.lastPaymentAmount)}$"
            }
            canvas.drawText(
                "الرصيد الحالي: ${fmt.format(record.closingBalance)}$   |   آخر فاتورة: $invInfo   |   آخر سند: $payInfo",
                pageWidth - margin,
                y,
                subHeaderPaint
            )
            y += 14f
            canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
            y += 18f

            // ترويسة الجدول
            canvas.drawText("التاريخ", pageWidth - margin, y, boldPaint)
            canvas.drawText("البيان / المستند", pageWidth - margin - 75f, y, boldPaint)
            canvas.drawText("مدين", pageWidth - margin - 310f, y, boldPaint)
            canvas.drawText("دائن", pageWidth - margin - 380f, y, boldPaint)
            canvas.drawText("الرصيد", pageWidth - margin - 450f, y, boldPaint)
            y += 8f
            canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
            return y + 16f
        }

        var currentY = drawPageTop(margin + 12f)

        if (record.entries.isEmpty()) {
            canvas.drawText(
                "الرصيد الافتتاحي: ${fmt.format(record.openingBalance)}$  —  الرصيد الحالي: ${fmt.format(record.closingBalance)}$",
                pageWidth - margin,
                currentY + 10f,
                subHeaderPaint
            )
        } else {
            for (entry in record.entries) {
                if (currentY > pageHeight - 60f) {
                    pdfDocument.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    page = pdfDocument.startPage(pageInfo)
                    canvas = page.canvas
                    currentY = drawPageTop(margin + 12f)
                }

                val descShort = entry.description.ifBlank { entry.docType }.take(34)
                canvas.drawText(entry.date.ifBlank { "--" }, pageWidth - margin, currentY, cellPaint)
                canvas.drawText(descShort, pageWidth - margin - 75f, currentY, cellPaint)
                canvas.drawText(
                    if (entry.debit != 0.0) fmt.format(entry.debit) else "-",
                    pageWidth - margin - 310f,
                    currentY,
                    cellPaint
                )
                canvas.drawText(
                    if (entry.credit != 0.0) fmt.format(entry.credit) else "-",
                    pageWidth - margin - 380f,
                    currentY,
                    cellPaint
                )
                canvas.drawText(fmt.format(entry.balance), pageWidth - margin - 450f, currentY, cellPaint)

                currentY += 18f
                canvas.drawLine(margin, currentY - 6f, pageWidth - margin, currentY - 6f, linePaint)
            }
        }

        pdfDocument.finishPage(page)
        FileOutputStream(outFile).use { fos ->
            pdfDocument.writeTo(fos)
        }
        pdfDocument.close()
        return outFile
    }

    fun parseStatement(inputStream: InputStream): List<StatementEntry> {
        val entries = mutableListOf<StatementEntry>()
        WorkbookFactory.create(inputStream).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            for (i in 1..sheet.lastRowNum) {
                val row = sheet.getRow(i) ?: continue
                val date = normalizeShortDate(row.getCell(0)?.toString()?.trim().orEmpty())
                val description = row.getCell(1)?.toString()?.trim().orEmpty()
                val debit = parseAmount(row.getCell(2)?.toString())
                val credit = parseAmount(row.getCell(3)?.toString())
                val balance = parseAmount(row.getCell(4)?.toString())

                if (date.isNotEmpty() || description.isNotEmpty() || debit != 0.0 || credit != 0.0) {
                    entries.add(StatementEntry(date, "", description, debit, credit, balance))
                }
            }
        }
        return entries
    }

    fun summarizeCustomer(customerName: String, entries: List<StatementEntry>): CustomerSummary {
        val totalDebit = entries.sumOf { it.debit }
        val totalCredit = entries.sumOf { it.credit }
        val finalBalance = entries.lastOrNull()?.balance ?: (totalDebit - totalCredit)

        val lastPayment = entries.lastOrNull { it.credit > 0.0 }
        val lastInvoice = entries.lastOrNull { it.debit > 0.0 }

        return CustomerSummary(
            customerName = customerName.ifBlank { "عميل" },
            entryCount = entries.size,
            totalDebit = totalDebit,
            totalCredit = totalCredit,
            finalBalance = finalBalance,
            lastPaymentAmount = lastPayment?.credit ?: 0.0,
            lastPaymentDate = lastPayment?.date.orEmpty(),
            lastInvoiceAmount = lastInvoice?.debit ?: 0.0,
            lastInvoiceDate = lastInvoice?.date.orEmpty()
        )
    }

    fun exportSummaryToExcel(context: Context, summary: CustomerSummary, entries: List<StatementEntry>): File {
        val outFile = File(context.cacheDir, "CustomerStatementSummary.xlsx")
        XSSFWorkbook().use { workbook ->
            val summarySheet = workbook.createSheet("Summary")
            val headerRow = summarySheet.createRow(0)
            headerRow.createCell(0).setCellValue("Customer Name")
            headerRow.createCell(1).setCellValue("Balance")
            headerRow.createCell(2).setCellValue("Last Payment")
            headerRow.createCell(3).setCellValue("Last Payment Date")
            headerRow.createCell(4).setCellValue("Last Invoice")
            headerRow.createCell(5).setCellValue("Last Invoice Date")

            val dataRow = summarySheet.createRow(1)
            dataRow.createCell(0).setCellValue(summary.customerName)
            dataRow.createCell(1).setCellValue(summary.finalBalance)
            dataRow.createCell(2).setCellValue(summary.lastPaymentAmount)
            dataRow.createCell(3).setCellValue(summary.lastPaymentDate)
            dataRow.createCell(4).setCellValue(summary.lastInvoiceAmount)
            dataRow.createCell(5).setCellValue(summary.lastInvoiceDate)

            val entriesSheet = workbook.createSheet("Entries")
            val eHeader = entriesSheet.createRow(0)
            eHeader.createCell(0).setCellValue("Date")
            eHeader.createCell(1).setCellValue("Description")
            eHeader.createCell(2).setCellValue("Debit")
            eHeader.createCell(3).setCellValue("Credit")
            eHeader.createCell(4).setCellValue("Balance")

            entries.forEachIndexed { idx, entry ->
                val r = entriesSheet.createRow(idx + 1)
                r.createCell(0).setCellValue(entry.date)
                r.createCell(1).setCellValue(entry.description)
                r.createCell(2).setCellValue(entry.debit)
                r.createCell(3).setCellValue(entry.credit)
                r.createCell(4).setCellValue(entry.balance)
            }

            FileOutputStream(outFile).use { fos ->
                workbook.write(fos)
            }
        }
        return outFile
    }

    private fun extractReadableTextFromPdfBytes(rawBytes: ByteArray): String {
        val latinText = String(rawBytes, StandardCharsets.ISO_8859_1)
        val utf8Text = String(rawBytes, StandardCharsets.UTF_8)

        val chunks = mutableListOf<String>()
        val parenRegex = Regex("""\(([^()\r\n]{1,300})\)""")
        parenRegex.findAll(latinText).forEach { match ->
            val rawChunk = match.groupValues[1]
            val decoded = try {
                String(rawChunk.toByteArray(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
            } catch (_: Exception) {
                rawChunk
            }
            val candidate = if (decoded.any { it in '\u0600'..'\u06FF' }) decoded else rawChunk
            val cleaned = normalizeArabicDigits(candidate)
                .replace(Regex("""[^\p{Print}\u0600-\u06FF\s$/.,:|\-–]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (cleaned.isNotEmpty()) {
                chunks.add(cleaned)
            }
        }

        val combined = if (chunks.size > 10) {
            chunks.joinToString("\n")
        } else {
            normalizeArabicDigits(utf8Text)
                .replace(Regex("""[^\p{Print}\u0600-\u06FF\s$/.,:|\-–\n]"""), " ")
        }

        return combined
    }

    private fun parseGenericLinesToEntries(text: String): List<StatementEntry> {
        val entries = mutableListOf<StatementEntry>()
        val dateRegex = Regex("""\b(\d{1,2}[/-]\d{1,2}[/-]\d{2,4})\b""")
        val numberRegex = Regex("""-?\d[\d,]*\.\d{1,2}|-?\d[\d,]*""")

        text.lines().forEach { rawLine ->
            val line = normalizeArabicDigits(rawLine).trim()
            if (line.isEmpty()) return@forEach

            val dateMatch = dateRegex.find(line) ?: return@forEach
            val dateStr = normalizeShortDate(dateMatch.groupValues[1])

            val lineAfterDate = line.substring(dateMatch.range.last + 1)
            val numbers = numberRegex.findAll(lineAfterDate)
                .map { parseAmount(it.value) }
                .toList()

            if (numbers.isEmpty()) return@forEach

            val docType = when {
                line.contains("فاتورة مردود", ignoreCase = true) || line.contains("مردود", ignoreCase = true) ->
                    "فاتورة مردود المبيعات أجل"
                line.contains("فاتورة", ignoreCase = true) ->
                    "فاتورة المبيعات أجل"
                line.contains("سند قبض", ignoreCase = true) ->
                    "سند قبض نقدي"
                line.contains("قيد يومية", ignoreCase = true) ->
                    "قيد يومية إدارة عامة"
                else -> "حركة"
            }

            val desc = lineAfterDate
                .replace(numberRegex, " ")
                .replace("|", " ")
                .replace(Regex("""\s+"""), " ")
                .trim()

            val isCreditDoc = docType.contains("سند", ignoreCase = true) ||
                docType.contains("مردود", ignoreCase = true) ||
                desc.contains("لكم دفعه", ignoreCase = true) ||
                desc.contains("لكم دفعة", ignoreCase = true) ||
                desc.contains("لكم سداد", ignoreCase = true) ||
                desc.contains("لكم مقابل", ignoreCase = true)

            val isDebitDoc = docType.contains("فاتورة", ignoreCase = true) && !docType.contains("مردود", ignoreCase = true) ||
                desc.contains("عليكم فاتورة", ignoreCase = true)

            val balance = numbers.last()
            val amount = if (numbers.size >= 2) abs(numbers[numbers.size - 2]) else abs(numbers.first())

            val debit = when {
                isDebitDoc -> amount
                !isCreditDoc && numbers.size >= 3 -> abs(numbers.first())
                else -> 0.0
            }

            val credit = when {
                isCreditDoc -> amount
                else -> 0.0
            }

            entries.add(
                StatementEntry(
                    date = dateStr,
                    docType = docType,
                    description = desc,
                    debit = debit,
                    credit = credit,
                    balance = balance
                )
            )
        }

        return entries
    }

    private fun extractOpeningBalance(sectionText: String): Double {
        val normalized = normalizeArabicDigits(sectionText)
        val regex = Regex("""الرصيد\s*الإفتتاحي[^\d\-]*(-?\d[\d,]*\.?\d*)""")
        val match = regex.find(normalized)
        return parseAmount(match?.groupValues?.getOrNull(1))
    }

    private fun extractClosingBalance(sectionText: String): Double? {
        val normalized = normalizeArabicDigits(sectionText)
        val totalRegex = Regex("""إجمالي\s*الرصيد\s*عليكم[^\d\-]*(-?\d[\d,]*\.?\d*)""")
        totalRegex.find(normalized)?.groupValues?.getOrNull(1)?.let {
            return parseAmount(it)
        }
        val currentRegex = Regex("""الرصيد\s*الحالي[^\d\-]*(-?\d[\d,]*\.?\d*)""")
        currentRegex.find(normalized)?.groupValues?.getOrNull(1)?.let {
            return parseAmount(it)
        }
        return null
    }

    private fun cleanCustomerName(raw: String): String {
        return normalizeArabicDigits(raw)
            .replace(Regex("""رقم\s*الحساب.*$"""), "")
            .replace(Regex("""العملة.*$"""), "")
            .replace(Regex("""من\s*تاريخ.*$"""), "")
            .replace("|", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun isTableNoise(name: String): Boolean {
        val lower = name.trim()
        return lower.startsWith("التاريخ") ||
            lower.startsWith("نوع المستند") ||
            lower.startsWith("الرصيد") ||
            lower.startsWith("مدين") ||
            lower.startsWith("دائن")
    }

    private fun normalizeArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '٠', '۰' -> sb.append('0')
                '١', '۱' -> sb.append('1')
                '٢', '۲' -> sb.append('2')
                '٣', '۳' -> sb.append('3')
                '٤', '۴' -> sb.append('4')
                '٥', '۵' -> sb.append('5')
                '٦', '۶' -> sb.append('6')
                '٧', '۷' -> sb.append('7')
                '٨', '۸' -> sb.append('8')
                '٩', '۹' -> sb.append('9')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun parseAmount(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val cleaned = normalizeArabicDigits(raw)
            .replace("$", "")
            .replace("ر.ي", "")
            .replace(",", "")
            .trim()
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    private fun normalizeShortDate(rawDate: String): String {
        val normalized = normalizeArabicDigits(rawDate).trim()
        if (normalized.isBlank()) return ""
        val parts = normalized.split("/", "-")
        return if (parts.size >= 2) {
            val d = parts[0].trim().padStart(2, '0')
            val m = parts[1].trim().padStart(2, '0')
            "$d/$m"
        } else {
            normalized
        }
    }
}
