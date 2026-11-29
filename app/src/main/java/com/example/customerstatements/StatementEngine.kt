package com.example.customerstatements

import android.content.Context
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
    val description: String,
    val debit: Double,
    val credit: Double,
    val balance: Double
)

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
) {
    fun formattedRow(): String {
        val fmt = DecimalFormat("#,##0.##")
        val balStr = "${fmt.format(finalBalance)}$"
        val payStr = "${fmt.format(lastPaymentAmount)}$"
        val payDate = lastPaymentDate.ifBlank { "--/--" }
        val invStr = "${fmt.format(lastInvoiceAmount)}$"
        val invDate = lastInvoiceDate.ifBlank { "--/--" }
        return "$balStr  $payStr  $payDate  $invStr  $invDate"
    }
}

class StatementEngine {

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
                    entries.add(StatementEntry(date, description, debit, credit, balance))
                }
            }
        }
        return entries
    }

    fun parsePdfStatement(context: Context, inputStream: InputStream): List<StatementEntry> {
        val rawBytes = inputStream.use { it.readBytes() }
        val rawText = String(rawBytes, StandardCharsets.ISO_8859_1)
        val extractedChunks = mutableListOf<String>()

        val parenthesizedRegex = Regex("""\(([^()\r\n]{2,})\)""")
        parenthesizedRegex.findAll(rawText).forEach { match ->
            val cleaned = match.groupValues[1]
                .replace(Regex("""[^\p{Print}\p{L}\p{N}\s$/.,:-]"""), " ")
                .trim()
            if (cleaned.isNotEmpty()) {
                extractedChunks.add(cleaned)
            }
        }

        val combinedText = if (extractedChunks.isNotEmpty()) {
            extractedChunks.joinToString("\n")
        } else {
            String(rawBytes, StandardCharsets.UTF_8)
                .replace(Regex("""[^\p{Print}\p{L}\p{N}\s$/.,:-\n]"""), " ")
        }

        val entries = mutableListOf<StatementEntry>()
        val numberRegex = Regex("""-?\d[\d,]*\.?\d*""")
        val dateRegex = Regex("""\b\d{1,2}[/-]\d{1,2}(?:[/-]\d{2,4})?\b""")

        combinedText.lines().forEach { rawLine: String ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            val numbers: List<Double> = numberRegex.findAll(line)
                .map { matchResult -> parseAmount(matchResult.value) }
                .filter { amount -> amount != 0.0 || line.contains("0") }
                .toList()

            if (numbers.size >= 2) {
                val dateMatch = dateRegex.find(line)
                val date = normalizeShortDate(dateMatch?.value.orEmpty())
                val description = line
                    .replace(dateMatch?.value.orEmpty(), "")
                    .replace(numberRegex, "")
                    .replace(Regex("""\s+"""), " ")
                    .trim()

                val isPaymentLine = description.contains("دفعة", ignoreCase = true) ||
                    description.contains("سداد", ignoreCase = true) ||
                    description.contains("تحصيل", ignoreCase = true) ||
                    description.contains("payment", ignoreCase = true) ||
                    description.contains("credit", ignoreCase = true)

                val isInvoiceLine = description.contains("فاتورة", ignoreCase = true) ||
                    description.contains("مبيعات", ignoreCase = true) ||
                    description.contains("invoice", ignoreCase = true) ||
                    description.contains("debit", ignoreCase = true)

                val primaryAmount = abs(numbers[numbers.size - 2])
                val balance = numbers.last()

                val debit = when {
                    numbers.size >= 3 && !isPaymentLine -> abs(numbers[numbers.size - 3])
                    isInvoiceLine && !isPaymentLine -> primaryAmount
                    else -> 0.0
                }

                val credit = when {
                    numbers.size >= 3 && isPaymentLine -> primaryAmount
                    isPaymentLine -> primaryAmount
                    numbers.size == 2 && !isInvoiceLine -> primaryAmount
                    else -> 0.0
                }

                if (description.isNotEmpty() || debit != 0.0 || credit != 0.0) {
                    entries.add(StatementEntry(date, description, debit, credit, balance))
                }
            }
        }
        return entries
    }

    fun summarizeCustomer(customerName: String, entries: List<StatementEntry>): CustomerSummary {
        val totalDebit = entries.sumOf { it.debit }
        val totalCredit = entries.sumOf { it.credit }
        val finalBalance = entries.lastOrNull()?.balance ?: (totalCredit - totalDebit)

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
            headerRow.createCell(6).setCellValue("Final Balance")

            val dataRow = summarySheet.createRow(1)
            dataRow.createCell(0).setCellValue(summary.customerName)
            dataRow.createCell(1).setCellValue(summary.finalBalance)
            dataRow.createCell(2).setCellValue(summary.lastPaymentAmount)
            dataRow.createCell(3).setCellValue(summary.lastPaymentDate)
            dataRow.createCell(4).setCellValue(summary.lastInvoiceAmount)
            dataRow.createCell(5).setCellValue(summary.lastInvoiceDate)
            dataRow.createCell(6).setCellValue(summary.finalBalance)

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

    private fun parseAmount(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val cleaned = raw.replace("$", "")
            .replace("ر.ي", "")
            .replace(",", "")
            .trim()
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    private fun normalizeShortDate(rawDate: String): String {
        if (rawDate.isBlank()) return ""
        val parts = rawDate.split("/", "-")
        return if (parts.size >= 2) {
            val d = parts[0].padStart(2, '0')
            val m = parts[1].padStart(2, '0')
            "$d/$m"
        } else {
            rawDate
        }
    }
}
