package com.example.customerstatements

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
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
import java.text.DecimalFormat

class MainActivity : AppCompatActivity() {

    private val engine = StatementEngine()
    private var loadedEntries: List<StatementEntry> = emptyList()
    private var summariesList: MutableList<CustomerSummary> = mutableListOf()
    private var lastExportedFile: File? = null

    private lateinit var etCustomerName: EditText
    private lateinit var tvTotalCredit: TextView
    private lateinit var tvTotalDebit: TextView
    private lateinit var tvCurrentBalance: TextView
    private lateinit var tvCustomerList: TextView
    private lateinit var tvStatus: TextView

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            handlePickedFile(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val bgColor = Color.parseColor("#F4F6F9")
        val cardBg = Color.WHITE
        val navyColor = Color.parseColor("#1B365D")
        val tealColor = Color.parseColor("#2A6F7B")
        val textDark = Color.parseColor("#1E293B")
        val textMuted = Color.parseColor("#64748B")

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(bgColor)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 48)
            setBackgroundColor(bgColor)
        }

        // شريط عنوان الدخول المباشر إلى العملاء والأرصدة
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 32, 36, 32)
            background = GradientDrawable().apply {
                setColor(navyColor)
                cornerRadius = 28f
            }
        }

        val tvScreenTitle = TextView(this).apply {
            text = "العملاء والأرصدة"
            setTextColor(Color.WHITE)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.START
        }

        val tvSubtitle = TextView(this).apply {
            text = "ملخص الحسابات وقائمة العملاء (PDF اختياري / Excel)"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, 8, 0, 0)
            gravity = Gravity.START
        }

        headerCard.addView(tvScreenTitle)
        headerCard.addView(tvSubtitle)
        root.addView(headerCard)
        addSpace(root, 24)

        // بطاقتا إجمالي الدائن وإجمالي المدين
        val topMetricsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }

        val creditCard = createMetricCard(cardBg, "إجمالي الدائن", "0$", tealColor)
        tvTotalCredit = creditCard.second
        val creditParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = 12
        }
        topMetricsRow.addView(creditCard.first, creditParams)

        val debitCard = createMetricCard(cardBg, "إجمالي المدين", "0$", Color.parseColor("#B91C1C"))
        tvTotalDebit = debitCard.second
        val debitParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = 12
        }
        topMetricsRow.addView(debitCard.first, debitParams)

        root.addView(topMetricsRow)
        addSpace(root, 18)

        // بطاقة الرصيد الحالي
        val balanceCard = createMetricCard(cardBg, "الرصيد الحالي", "0$", navyColor)
        tvCurrentBalance = balanceCard.second
        root.addView(balanceCard.first)
        addSpace(root, 24)

        // بطاقة قائمة العملاء بالتنسيق المطلوب
        val customersSectionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 26, 30, 26)
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#E2E8F0"))
            }
        }

        val tvCustomersHeading = TextView(this).apply {
            text = "قائمة العملاء (الرصيد | آخر دفعة | تاريخها | آخر فاتورة | تاريخها)"
            setTextColor(textDark)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, 14)
        }

        tvCustomerList = TextView(this).apply {
            text = "لا توجد بيانات عملاء بعد. اختر ملف كشف حساب لعرض القائمة."
            setTextColor(textMuted)
            textSize = 14f
            setLineSpacing(10f, 1.15f)
        }

        customersSectionCard.addView(tvCustomersHeading)
        customersSectionCard.addView(tvCustomerList)
        root.addView(customersSectionCard)
        addSpace(root, 20)

        // حقل اسم العميل (اختياري)
        etCustomerName = EditText(this).apply {
            hint = "اسم العميل (اختياري)"
            setTextColor(textDark)
            setHintTextColor(textMuted)
            textSize = 15f
            setPadding(28, 24, 28, 24)
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 20f
                setStroke(2, Color.parseColor("#CBD5E1"))
            }
        }
        root.addView(etCustomerName)
        addSpace(root, 20)

        // زر اختيار ملف كشف الحساب (PDF اختياري / Excel)
        val btnPickFile = createActionButton("اختيار ملف كشف الحساب (PDF اختياري / Excel)", navyColor).apply {
            setOnClickListener {
                pickFileLauncher.launch("*/*")
            }
        }
        root.addView(btnPickFile)
        addSpace(root, 14)

        // زر تصدير الملخص إلى Excel
        val btnExportExcel = createActionButton("تصدير الملخص إلى Excel", tealColor).apply {
            setOnClickListener {
                exportSummary()
            }
        }
        root.addView(btnExportExcel)
        addSpace(root, 14)

        // زر مشاركة ملف التصدير
        val btnShareFile = createActionButton("مشاركة ملف التصدير", Color.parseColor("#235863")).apply {
            setOnClickListener {
                shareExportedFile()
            }
        }
        root.addView(btnShareFile)
        addSpace(root, 22)

        // منطقة الحالة
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 22, 28, 22)
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 20f
                setStroke(2, Color.parseColor("#E2E8F0"))
            }
        }

        tvStatus = TextView(this).apply {
            text = "الحالة: جاهز لاختيار ملف كشف حساب (PDF اختياري أو Excel)"
            setTextColor(textDark)
            textSize = 14f
        }

        statusCard.addView(tvStatus)
        root.addView(statusCard)

        scrollView.addView(root)
        setContentView(scrollView)
    }

    private fun createMetricCard(
        bgColor: Int,
        label: String,
        initialValue: String,
        valueColor: Int
    ): Pair<LinearLayout, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(26, 22, 26, 22)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 22f
                setStroke(2, Color.parseColor("#E2E8F0"))
            }
        }

        val tvLabel = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#64748B"))
            textSize = 13f
        }

        val tvValue = TextView(this).apply {
            text = initialValue
            setTextColor(valueColor)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 8, 0, 0)
        }

        card.addView(tvLabel)
        card.addView(tvValue)
        return card to tvValue
    }

    private fun createActionButton(textLabel: String, bgColor: Int): Button {
        return Button(this).apply {
            text = textLabel
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(28, 26, 28, 26)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 22f
            }
        }
    }

    private fun addSpace(parent: LinearLayout, heightPx: Int) {
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                heightPx
            )
        }
        parent.addView(spacer)
    }

    private fun handlePickedFile(uri: Uri) {
        try {
            val mimeType = contentResolver.getType(uri).orEmpty()
            val isPdf = mimeType.contains("pdf", ignoreCase = true) ||
                uri.toString().endsWith(".pdf", ignoreCase = true)

            contentResolver.openInputStream(uri)?.use { stream ->
                loadedEntries = if (isPdf) {
                    engine.parsePdfStatement(this, stream)
                } else {
                    engine.parseStatement(stream)
                }
            }

            val customerName = etCustomerName.text.toString()
            val summary = engine.summarizeCustomer(customerName, loadedEntries)
            summariesList.add(0, summary)

            val fmt = DecimalFormat("#,##0.##")
            tvTotalCredit.text = "${fmt.format(summary.totalCredit)}$"
            tvTotalDebit.text = "${fmt.format(summary.totalDebit)}$"
            tvCurrentBalance.text = "${fmt.format(summary.finalBalance)}$"

            tvCustomerList.text = summariesList.joinToString("\n\n") { item ->
                "• ${item.customerName}: ${item.formattedRow()}"
            }

            val fileTypeLabel = if (isPdf) "PDF" else "Excel"
            tvStatus.text = "الحالة: تم تحليل ${summary.entryCount} حركة من ملف $fileTypeLabel بنجاح"
        } catch (e: Exception) {
            tvStatus.text = "الحالة: خطأ أثناء قراءة الملف (${e.message})"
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
            tvStatus.text = "الحالة: تم إنشاء ملف التصدير (${file.name})"
            Toast.makeText(this, "تم تصدير الملخص بنجاح", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            tvStatus.text = "الحالة: خطأ أثناء التصدير (${e.message})"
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
            Toast.makeText(this, "تعذر مشاركة الملف (${e.message})", Toast.LENGTH_SHORT).show()
        }
    }
}
