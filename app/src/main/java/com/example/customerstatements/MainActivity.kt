package com.example.customerstatements

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : AppCompatActivity() {

    private val engine = StatementEngine()
    private var loadedEntries: List<StatementEntry> = emptyList()
    private var lastExportedFile: File? = null

    private lateinit var etCustomerName: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvSummary: TextView

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            handlePickedFile(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrollView = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        val tvTitle = TextView(this).apply {
            text = "CustomerStatementAnalyzer"
            textSize = 22f
        }

        etCustomerName = EditText(this).apply {
            hint = "اسم العميل (اختياري)"
        }

        val btnPickFile = Button(this).apply {
            text = "اختيار ملف كشف الحساب (Excel)"
            setOnClickListener {
                pickFileLauncher.launch("*/*")
            }
        }

        val btnExportExcel = Button(this).apply {
            text = "تصدير الملخص إلى Excel"
            setOnClickListener {
                exportSummary()
            }
        }

        val btnShareFile = Button(this).apply {
            text = "مشاركة ملف التصدير"
            setOnClickListener {
                shareExportedFile()
            }
        }

        tvStatus = TextView(this).apply {
            text = "الحالة: جاهز لاختيار ملف"
            setPadding(0, 24, 0, 12)
        }

        tvSummary = TextView(this).apply {
            text = ""
            textSize = 15f
        }

        root.addView(tvTitle)
        root.addView(etCustomerName)
        root.addView(btnPickFile)
        root.addView(btnExportExcel)
        root.addView(btnShareFile)
        root.addView(tvStatus)
        root.addView(tvSummary)

        scrollView.addView(root)
        setContentView(scrollView)
    }

    private fun handlePickedFile(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                loadedEntries = engine.parseStatement(stream)
            }
            val customerName = etCustomerName.text.toString()
            val summary = engine.summarizeCustomer(customerName, loadedEntries)
            tvStatus.text = "الحالة: تم تحليل ${summary.entryCount} حركة بنجاح"
            tvSummary.text = """
                العميل: ${summary.customerName}
                عدد الحركات: ${summary.entryCount}
                إجمالي المدين: ${summary.totalDebit}
                إجمالي الدائن: ${summary.totalCredit}
                الرصيد النهائي: ${summary.finalBalance}
            """.trimIndent()
        } catch (e: Exception) {
            tvStatus.text = "خطأ أثناء قراءة الملف: ${e.message}"
        }
    }

    private fun exportSummary() {
        if (loadedEntries.isEmpty()) {
            Toast.makeText(this, "اختر ملف كشف حساب أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val customerName = etCustomerName.text.toString()
            val summary = engine.summarizeCustomer(customerName, loadedEntries)
            val file = engine.exportSummaryToExcel(this, summary, loadedEntries)
            lastExportedFile = file
            tvStatus.text = "تم إنشاء الملف: ${file.name}"
            Toast.makeText(this, "تم تصدير الملخص بنجاح", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            tvStatus.text = "خطأ أثناء التصدير: ${e.message}"
        }
    }

    private fun shareExportedFile() {
        val file = lastExportedFile
        if (file == null || !file.exists()) {
            Toast.makeText(this, "قم بتصدير الملف أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                file
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "مشاركة ملف Excel"))
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر مشاركة الملف: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
