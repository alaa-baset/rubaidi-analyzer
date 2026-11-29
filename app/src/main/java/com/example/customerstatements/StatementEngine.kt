package com.example.customerstatements

import android.content.Context
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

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
    val finalBalance: Double
)

class StatementEngine {

    fun parseStatement(inputStream: InputStream): List<StatementEntry> {
        val entries = mutableListOf<StatementEntry>()
        WorkbookFactory.create(inputStream).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            for (i in 1..sheet.lastRowNum) {
                val row = sheet.getRow(i) ?: continue
                val date = row.getCell(0)?.toString()?.trim().orEmpty()
                val description = row.getCell(1)?.toString()?.trim().orEmpty()
                val debit = row.getCell(2)?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
                val credit = row.getCell(3)?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
                val balance = row.getCell(4)?.toString()?.trim()?.toDoubleOrNull() ?: 0.0

                if (date.isNotEmpty() || description.isNotEmpty() || debit != 0.0 || credit != 0.0) {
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
        return CustomerSummary(
            customerName = customerName.ifBlank { "عميل" },
            entryCount = entries.size,
            totalDebit = totalDebit,
            totalCredit = totalCredit,
            finalBalance = finalBalance
        )
    }

    fun exportSummaryToExcel(context: Context, summary: CustomerSummary, entries: List<StatementEntry>): File {
        val outFile = File(context.cacheDir, "CustomerStatementSummary.xlsx")
        XSSFWorkbook().use { workbook ->
            val summarySheet = workbook.createSheet("Summary")
            val headerRow = summarySheet.createRow(0)
            headerRow.createCell(0).setCellValue("Customer Name")
            headerRow.createCell(1).setCellValue("Entries Count")
            headerRow.createCell(2).setCellValue("Total Debit")
            headerRow.createCell(3).setCellValue("Total Credit")
            headerRow.createCell(4).setCellValue("Final Balance")

            val dataRow = summarySheet.createRow(1)
            dataRow.createCell(0).setCellValue(summary.customerName)
            dataRow.createCell(1).setCellValue(summary.entryCount.toDouble())
            dataRow.createCell(2).setCellValue(summary.totalDebit)
            dataRow.createCell(3).setCellValue(summary.totalCredit)
            dataRow.createCell(4).setCellValue(summary.finalBalance)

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
}
