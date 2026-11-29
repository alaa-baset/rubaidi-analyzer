package com.example.customerstatements

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.DecimalFormat
import java.text.Normalizer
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

    fun parseDetailedCustomersFromPdf(
        context: Context,
        inputStream: InputStream,
        onProgress: ((Int, Int) -> Unit)? = null
    ): List<CustomerDetailedRecord> {
        PDFBoxResourceLoader.init(context.applicationContext)

        // Extract one page at a time. There is deliberately no fixed page limit:
        // the total is read from the PDF itself (91, 300, or more pages).
        val pagesByCustomer = linkedMapOf<String, MutableList<String>>()
        val namesByCustomer = linkedMapOf<String, String>()
        var currentCustomerCode: String? = null
        val accountNumberRegex = Regex("\\d{3,8}")
        val accountLabelTokens = listOf("رقم الحساب", "رقم العميل")

        inputStream.use { stream ->
            PDDocument.load(stream).use { doc ->
                val totalPages = doc.numberOfPages
                val stripper = PDFTextStripper().apply { sortByPosition = true }
                for (pageNumber in 1..totalPages) {
                    stripper.startPage = pageNumber
                    stripper.endPage = pageNumber
                    val pageText = normalizeArabicDigits(stripper.getText(doc))
                        .replace("\r\n", "\n")
                        .replace("\r", "\n")
                    // PDF text extraction can reorder the account code and its label depending
                    // on RTL layout. Inspect the whole header line instead of assuming a fixed order.
                    val header = pageText.lineSequence().mapNotNull { line ->
                        val normalizedLine = normalizeArabicDescription(line)
                        if (accountLabelTokens.none { normalizedLine.contains(normalizeArabicDescription(it)) }) {
                            return@mapNotNull null
                        }
                        val numbers = accountNumberRegex.findAll(line).map { it.value }.toList()
                        if (numbers.isEmpty()) return@mapNotNull null
                        val code = numbers.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: numbers.first()
                        val rawName = line.substringAfterLast(code, "")
                            .replace(Regex("""رقم\s*العميل.*$"""), "")
                            .replace(Regex("""رقم\s*الحساب.*$"""), "")
                        code to cleanCustomerName(rawName)
                    }.firstOrNull()

                    if (header == null) {
                        // Some statement layouts omit the account heading on a continuation page.
                        currentCustomerCode?.let { code ->
                            pagesByCustomer.getOrPut(code) { mutableListOf() }.add(pageText)
                        }
                    } else {
                        val (code, rawName) = header
                        val name = rawName.ifBlank { namesByCustomer[code] ?: "عميل $code" }
                        if (name.isNotBlank() && !isTableNoise(name)) {
                            val oldName = namesByCustomer[code]
                            if (oldName.isNullOrBlank() || name.length > oldName.length) {
                                namesByCustomer[code] = name
                            }
                        }
                        val headerLineEnd = pageText.lineSequence().takeWhile { line ->
                            val normalizedLine = normalizeArabicDescription(line)
                            accountLabelTokens.none { normalizedLine.contains(normalizeArabicDescription(it)) }
                        }.sumOf { it.length + 1 }
                        val section = pageText.substring(headerLineEnd.coerceAtMost(pageText.length))
                        pagesByCustomer.getOrPut(code) { mutableListOf() }.add(section)
                        currentCustomerCode = code
                    }
                    onProgress?.invoke(pageNumber, totalPages)
                }
            }
        }

        if (pagesByCustomer.isEmpty()) return emptyList()

        return pagesByCustomer.map { (code, sections) ->
            buildCustomerRecord(
                customerCode = code,
                customerName = namesByCustomer[code] ?: "عميل $code",
                sectionText = sections.joinToString("\n")
            )
        }
    }

    fun buildCustomerRecord(
        customerCode: String,
        customerName: String,
        sectionText: String
    ): CustomerDetailedRecord {
        val openingBalance = extractOpeningBalance(sectionText)
        val entries = parseLinesToEntries(sectionText, openingBalance)
        val closingBalance = extractClosingBalance(sectionText)
            ?: entries.lastOrNull()?.balance
            ?: openingBalance

        // A sales return is not a sales invoice. Do not infer invoice type from
        // a debit amount alone: journal entries and other adjustments can be debit.
        val lastInvoice = entries.lastOrNull { entry ->
            val type = normalizeArabicDescription(entry.docType)
            val description = normalizeArabicDescription(entry.description)
            type.contains("فاتوره المبيعات اجل") &&
                !type.contains("مردود") &&
                !description.contains("مردود") &&
                entry.debit > 0.0
        }

        // In this statement format, cash receipts are often posted as a
        // general journal entry; the description identifies the cash receipt.
        val lastPayment = entries.lastOrNull { entry ->
            val description = normalizeArabicDescription(entry.description)
            (description.contains("بسند تحصيل نقدي") ||
                description.contains("بسند قبض نقدي") ||
                normalizeArabicDescription(entry.docType).contains("سند قبض نقدي")) && entry.credit > 0.0
        }

        // Never substitute the running balance for a transaction amount.
        val lastInvoiceAmount = lastInvoice?.debit ?: 0.0
        val lastPaymentAmount = lastPayment?.credit ?: 0.0

        return CustomerDetailedRecord(
            customerCode = customerCode,
            customerName = customerName,
            openingBalance = openingBalance,
            closingBalance = closingBalance,
            lastInvoiceAmount = lastInvoiceAmount,
            lastInvoiceDate = lastInvoice?.date.orEmpty(),
            lastPaymentAmount = lastPaymentAmount,
            lastPaymentDate = lastPayment?.date.orEmpty(),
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
            textSize = 15f
            isFakeBoldText = true
            textAlign = Paint.Align.RIGHT
        }

        val subHeaderPaint = Paint().apply {
            color = Color.parseColor("#334155")
            textSize = 10.5f
            textAlign = Paint.Align.RIGHT
        }

        val boldPaint = Paint().apply {
            color = Color.parseColor("#0F172A")
            textSize = 10.5f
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
            val invText = if (record.lastInvoiceDate.isNotBlank()) {
                "${fmt.format(record.lastInvoiceAmount)}$ (${record.lastInvoiceDate})"
            } else {
                "${fmt.format(record.lastInvoiceAmount)}$"
            }
            val payText = if (record.lastPaymentDate.isNotBlank()) {
                "${fmt.format(record.lastPaymentAmount)}$ (${record.lastPaymentDate})"
            } else {
                "${fmt.format(record.lastPaymentAmount)}$"
            }
            canvas.drawText(
                "الرصيد: ${fmt.format(record.closingBalance)}$ | آخر فاتورة: $invText | آخر سند: $payText",
                pageWidth - margin,
                y,
                subHeaderPaint
            )
            y += 12f
            canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
            y += 18f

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
                "الرصيد الافتتاحي: ${fmt.format(record.openingBalance)}$ — الرصيد الحالي: ${fmt.format(record.closingBalance)}$",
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

        val lastPayment = entries.lastOrNull {
            val description = normalizeArabicDescription(it.description)
            it.credit > 0.0 && (description.contains("بسند تحصيل نقدي") ||
                description.contains("بسند قبض نقدي") ||
                normalizeArabicDescription(it.docType).contains("سند قبض نقدي"))
        }
        val lastInvoice = entries.lastOrNull {
            val type = normalizeArabicDescription(it.docType)
            val description = normalizeArabicDescription(it.description)
            it.debit > 0.0 && type.contains("فاتوره المبيعات اجل") &&
                !type.contains("مردود") && !description.contains("مردود")
        }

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

    private fun parseLinesToEntries(text: String, openingBalance: Double): List<StatementEntry> {
        val entries = mutableListOf<StatementEntry>()
        var previousBalance: Double? = openingBalance
        // In the source report the date is at the far right, while balance and
        // debit/credit values appear to its left. Do not assume numbers follow the date.
        val dateRegex = Regex("""(\d{1,2}[/-]\d{1,2}[/-]\d{2,4})""")
        val numberRegex = Regex("""-?\d[\d,]*\.\d{1,2}|-?\d[\d,]*""")

        text.lineSequence().forEach { rawLine ->
            val line = normalizeArabicDigits(rawLine).trim()
            if (line.isEmpty()) return@forEach

            val dateMatch = dateRegex.find(line) ?: return@forEach
            val dateStr = normalizeShortDate(dateMatch.groupValues[1])
            val lineBeforeDate = line.substring(0, dateMatch.range.first)
            val lineAfterDate = line.substring(dateMatch.range.last + 1)
            val numbers = numberRegex.findAll(lineBeforeDate)
                .map { parseAmount(it.value) }
                .toList()

            // First numeric column from the left is the running balance; the next
            // is the actual debit or credit amount. Document/reference numbers follow.
            if (numbers.size < 2) return@forEach
            val balance = numbers.first()
            val amount = abs(numbers[1])

            val normalizedLine = normalizeArabicDescription(line)
            val normalizedAfterDate = normalizeArabicDescription(lineAfterDate)
            if (normalizedLine.contains("طبع بواسطة") || normalizedLine.contains("تاريخ التقرير") ||
                normalizedLine.contains("الى تاريخ") || normalizedLine.contains("من تاريخ")) return@forEach

            val baseDescription = numberRegex.replace(lineBeforeDate, " ")
                .replace("|", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            // Preserve document/reference numbers for reliable duplicate detection.
            val referenceNumbers = numbers.drop(2).joinToString("/") { value ->
                if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
            }
            val desc = if (referenceNumbers.isBlank()) baseDescription
                else "$baseDescription [مرجع: $referenceNumbers]"
            val normalizedDesc = normalizeArabicDescription(desc)
            val isReturn = normalizedLine.contains("مردود")
            val docType = when {
                isReturn -> "فاتورة مردود المبيعات أجل"
                normalizedAfterDate.contains("فاتوره") || normalizedDesc.contains("عليكم فاتوره") -> "فاتورة المبيعات أجل"
                normalizedAfterDate.contains("سند قبض") -> "سند قبض نقدي"
                normalizedAfterDate.contains("قيد يوميه") -> "قيد يومية إدارة عامة"
                else -> "حركة"
            }

            val isCreditDoc = isReturn ||
                normalizedLine.contains("سند قبض") ||
                normalizedDesc.contains("بسند تحصيل نقدي") ||
                normalizedDesc.contains("بسند قبض نقدي") ||
                normalizedDesc.contains("لكم دفعه") ||
                normalizedDesc.contains("لكم سداد") ||
                normalizedDesc.contains("لكم مقابل") ||
                normalizedDesc.contains("لكم مردود")

            val isDebitDoc = !isReturn && (
                normalizedAfterDate.contains("فاتوره") ||
                    normalizedDesc.contains("عليكم فاتوره")
                )

            // Prefer the running-balance movement when it agrees with the row amount.
            // This also correctly classifies journal entries whose descriptions are generic.
            val priorBalance = previousBalance
            val delta = priorBalance?.let { balance - it }
            val deltaMatchesAmount = delta != null &&
                kotlin.math.abs(kotlin.math.abs(delta) - amount) <= maxOf(0.02, amount * 0.00001)
            val debit = when {
                deltaMatchesAmount -> if (delta!! > 0.0) amount else 0.0
                isDebitDoc -> amount
                normalizedDesc.contains("عليكم") && !isCreditDoc -> amount
                else -> 0.0
            }
            val credit = when {
                deltaMatchesAmount -> if (delta!! < 0.0) amount else 0.0
                isCreditDoc -> amount
                else -> 0.0
            }
            previousBalance = balance
            // Ignore report headers, footers, and ambiguous rows rather than
            // fabricating a transaction amount from the running balance.
            if (debit == 0.0 && credit == 0.0) return@forEach

            entries.add(
                StatementEntry(
                    date = dateStr,
                    docType = docType,
                    description = desc.ifBlank { lineAfterDate.trim() },
                    debit = debit,
                    credit = credit,
                    balance = balance
                )
            )
        }

        return entries
    }

    private fun extractOpeningBalance(sectionText: String): Double {
        val normalized = normalizeArabicDescription(normalizeArabicDigits(sectionText))
        val numberRegex = Regex("""-?\d[\d,]*\.\d{1,2}|-?\d[\d,]*""")
        val label = Regex("""الرصيد\s*(?:الإفتتاحي|الافتتاحي)""")
        val line = normalized.lineSequence().firstOrNull { label.containsMatchIn(it) } ?: return 0.0
        val labelStart = label.find(line)?.range?.first ?: return 0.0
        val beforeLabel = line.substring(0, labelStart)
        val amountBefore = numberRegex.findAll(beforeLabel).lastOrNull()?.value
        if (amountBefore != null) return parseAmount(amountBefore)
        val afterLabel = line.substring(label.find(line)!!.range.last + 1)
        return parseAmount(numberRegex.find(afterLabel)?.value)
    }

    private fun extractClosingBalance(sectionText: String): Double? {
        val normalized = normalizeArabicDescription(normalizeArabicDigits(sectionText))
        val numberRegex = Regex("""-?\d[\d,]*\.\d{1,2}|-?\d[\d,]*""")
        val labels = listOf(
            Regex("""اجمالي\s*الرصيد\s*عليكم"""),
            Regex("""الرصيد\s*الحالي""")
        )
        for (label in labels) {
            val line = normalized.lineSequence().lastOrNull { label.containsMatchIn(it) } ?: continue
            val match = label.find(line) ?: continue
            val before = numberRegex.findAll(line.substring(0, match.range.first)).lastOrNull()?.value
            if (before != null) return parseAmount(before)
            val after = numberRegex.find(line.substring(match.range.last + 1))?.value
            if (after != null) return parseAmount(after)
        }
        return null
    }

    private fun normalizeArabicDescription(value: String): String {
        return value
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ة', 'ه')
            .replace('ی', 'ي')
            .replace('ک', 'ك')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun cleanCustomerName(raw: String): String {
        return normalizeArabicDigits(raw)
            .replace('ی', 'ي')
            .replace('ک', 'ك')
            .replace(Regex("""^\s*\d{3,8}\s*"""), "")
            .replace(Regex("""رقم\s*العميل.*$"""), "")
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
        // Normalize Arabic Presentation Forms and remove bidirectional control marks
        // emitted by many accounting-system PDFs before applying numeric normalization.
        val normalizedInput = Normalizer.normalize(input, Normalizer.Form.NFKC)
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
        val sb = StringBuilder(normalizedInput.length)
        for (ch in normalizedInput) {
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
