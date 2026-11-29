package com.example.customerstatements

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import java.io.File
import java.text.DecimalFormat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val engine = StatementEngine()
    private val importExecutor = Executors.newSingleThreadExecutor()
    private lateinit var store: CustomerStore
    private var allCustomers: List<CustomerDetailedRecord> = emptyList()
    private val checkBoxes: MutableList<CheckBox> = mutableListOf()
    private var scheduledCustomers: List<CustomerDetailedRecord> = emptyList()
    private var selectedStatementCustomer: CustomerDetailedRecord? = null
    private var lastGeneratedPdf: File? = null

    private lateinit var tvCustomersCount: TextView
    private lateinit var selectionListContainer: LinearLayout
    private lateinit var tableContainer: LinearLayout
    private lateinit var spinnerStatementCustomer: Spinner
    private lateinit var tvStatementPreview: TextView
    private lateinit var tvStatus: TextView

    private val pickPdfLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            handlePickedPdf(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val bgColor = Color.parseColor("#F1F5F9")
        val cardBg = Color.WHITE
        val navyColor = Color.parseColor("#1E3A5F")
        val tealColor = Color.parseColor("#1F6E78")
        val whatsappGreen = Color.parseColor("#15803D")
        val textDark = Color.parseColor("#0F172A")
        val textMuted = Color.parseColor("#475569")

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(bgColor)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 48)
            setBackgroundColor(bgColor)
        }

        // 1. الترويسة وزر رفع الملف التفصيلي
        val headerCard = createSectionCard(cardBg)
        headerCard.addView(TextView(this).apply {
            text = "محلل كشوفات العملاء - الربيدي"
            setTextColor(navyColor)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        })
        headerCard.addView(TextView(this).apply {
            text = "ارفع ملف الكشف التفصيلي (PDF) لاستخراج العملاء، جدولتها، وإخراج كشف حساب PDF لواتساب"
            setTextColor(textMuted)
            textSize = 12.5f
            setPadding(0, 6, 0, 14)
        })
        headerCard.addView(createActionButton("1. اختيار ملف كشف الحساب التفصيلي (PDF)", navyColor).apply {
            setOnClickListener { pickPdfLauncher.launch("application/pdf") }
        })
        headerCard.addView(createSmallButton("عرض سجل الاستيرادات", tealColor).apply {
            setOnClickListener {
                val history = if (::store.isInitialized) store.getImportHistory() else emptyList()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("سجل استيراد كشوف العملاء")
                    .setMessage(if (history.isEmpty()) "لا توجد عمليات استيراد محفوظة بعد." else history.joinToString("\n\n"))
                    .setPositiveButton("إغلاق", null)
                    .show()
            }
        })
        root.addView(headerCard)
        addSpace(root, 16)

        // 2. قائمة العملاء وتحديد من سيتم جدولته
        val selectionCard = createSectionCard(cardBg)
        tvCustomersCount = TextView(this).apply {
            text = "2. العملاء المستخرجون من الملف (0 عميل)"
            setTextColor(textDark)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        }
        selectionCard.addView(tvCustomersCount)
        addSpace(selectionCard, 10)

        val selectActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        selectActionsRow.addView(createSmallButton("تحديد الكل", Color.parseColor("#334155")).apply {
            setOnClickListener { setAllCheckBoxes(true) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = 8
        })
        selectActionsRow.addView(createSmallButton("إلغاء التحديد", Color.parseColor("#64748B")).apply {
            setOnClickListener { setAllCheckBoxes(false) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = 8
        })
        selectionCard.addView(selectActionsRow)
        addSpace(selectionCard, 10)

        selectionListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 8, 8, 8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = 14f
                setStroke(1, Color.parseColor("#CBD5E1"))
            }
        }
        selectionListContainer.addView(TextView(this).apply {
            text = "لم يتم رفع ملف بعد."
            setTextColor(textMuted)
            textSize = 13f
            setPadding(12, 12, 12, 12)
        })
        selectionCard.addView(selectionListContainer)
        addSpace(selectionCard, 12)

        selectionCard.addView(createActionButton("جدولة العملاء المحددين", tealColor).apply {
            setOnClickListener { scheduleSelectedCustomers() }
        })

        root.addView(selectionCard)
        addSpace(root, 16)

        // 3. جدول العملاء المجدولين بالخانات المطلوبة
        val tableCard = createSectionCard(cardBg)
        tableCard.addView(TextView(this).apply {
            text = "3. جدول العملاء المحددين (الرصيد | آخر فاتورة وتاريخها | آخر سند وتاريخه)"
            setTextColor(textDark)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 10)
        })

        val hScroll = HorizontalScrollView(this)
        tableContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rebuildScheduledTable()
        hScroll.addView(tableContainer)
        tableCard.addView(hScroll)

        root.addView(tableCard)
        addSpace(root, 16)

        // 4. كشف حساب عميل محدد بصيغة PDF ومشاركته عبر واتساب
        val statementCard = createSectionCard(cardBg)
        statementCard.addView(TextView(this).apply {
            text = "4. كشف حساب عميل محدد (تصدير PDF وحفظ أو مشاركة واتساب)"
            setTextColor(textDark)
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 10)
        })

        spinnerStatementCustomer = Spinner(this).apply {
            setPadding(12, 16, 12, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = 14f
                setStroke(1, Color.parseColor("#CBD5E1"))
            }
        }
        spinnerStatementCustomer.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedStatementCustomer = allCustomers.getOrNull(position)
                updateStatementPreview()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                selectedStatementCustomer = null
            }
        }
        statementCard.addView(spinnerStatementCustomer)
        addSpace(statementCard, 10)

        tvStatementPreview = TextView(this).apply {
            text = "اختر عميلاً لعرض ملخص كشف حسابه قبل إخراج ملف PDF."
            setTextColor(textMuted)
            textSize = 13f
            setPadding(12, 10, 12, 10)
            setLineSpacing(6f, 1.15f)
        }
        statementCard.addView(tvStatementPreview)
        addSpace(statementCard, 10)

        statementCard.addView(createActionButton("إخراج كشف حساب العميل بصيغة PDF", navyColor).apply {
            setOnClickListener { generatePdfForSelectedCustomer() }
        })
        addSpace(statementCard, 10)

        statementCard.addView(createActionButton("مشاركة / حفظ كشف الحساب (واتساب)", whatsappGreen).apply {
            setOnClickListener { sharePdfViaWhatsApp() }
        })

        root.addView(statementCard)
        addSpace(root, 16)

        // 5. شريط الحالة
        tvStatus = TextView(this).apply {
            text = "الحالة: جاهز لاستقبال ملف كشف الحساب التفصيلي (PDF)"
            setTextColor(textDark)
            textSize = 13f
            setPadding(20, 16, 20, 16)
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 16f
                setStroke(1, Color.parseColor("#CBD5E1"))
            }
        }
        root.addView(tvStatus)

        scrollView.addView(root)
        setContentView(scrollView)
        store = CustomerStore(this)
        allCustomers = store.getCustomers()
        scheduledCustomers = allCustomers.filter { it.customerCode in store.getScheduledCodes() }
        if (allCustomers.isNotEmpty()) {
            tvCustomersCount.text = "2. العملاء المحفوظون (${allCustomers.size} عميل)"
            rebuildSelectionCheckBoxes()
            populateCustomerSpinner()
            rebuildScheduledTable()
            tvStatus.text = "الحالة: تم استعادة بيانات العملاء والجدول المحفوظة على الجهاز."
        }
    }

    private fun handlePickedPdf(uri: Uri) {
        val sourceName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "كشف PDF"
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val progressText = TextView(this).apply {
            text = "جارٍ تجهيز ملف PDF..."
            setPadding(0, 0, 0, 12)
        }
        val progressLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
            addView(progressText)
            addView(progressBar)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("استيراد كشف العملاء")
            .setView(progressLayout)
            .setCancelable(false)
            .create()
        dialog.show()
        tvStatus.text = "الحالة: جارٍ قراءة ملف PDF صفحة بصفحة..."

        importExecutor.execute {
            try {
                val parsed = contentResolver.openInputStream(uri)?.use { inputStream ->
                    engine.parseDetailedCustomersFromPdf(this, inputStream) { page, total ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                progressBar.progress = ((page * 100f) / total).toInt()
                                progressText.text = "تمت معالجة الصفحة $page من $total"
                            }
                        }
                    }
                } ?: emptyList()

                if (parsed.isEmpty() || parsed.none { it.customerCode.isNotBlank() }) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            dialog.dismiss()
                            tvStatus.text = "الحالة: لم يتم العثور على أرقام حسابات واضحة. لم تُغيّر قاعدة البيانات."
                            Toast.makeText(this, "لم يتم استيراد أي بيانات؛ تحقق من ملف PDF.", Toast.LENGTH_LONG).show()
                        }
                    }
                    return@execute
                }

                // Database merge also runs off the UI thread for large customer files.
                val result = store.mergeImport(parsed, sourceName)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    dialog.dismiss()
                    allCustomers = result.customers
                    tvCustomersCount.text = "2. العملاء المحفوظون (${allCustomers.size} عميل)"
                    rebuildSelectionCheckBoxes()
                    populateCustomerSpinner()
                    scheduledCustomers = allCustomers.filter { it.customerCode in store.getScheduledCodes() }
                    rebuildScheduledTable()
                    tvStatus.text = "الحالة: اكتمل استيراد ${parsed.size} حساباً. جديد: ${result.added}، محدث: ${result.changed}، دون تغيير: ${result.unchanged}. لم تُحذف الحسابات الغائبة."
                    Toast.makeText(this, "اكتمل الاستيراد بنجاح", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        dialog.dismiss()
                        tvStatus.text = "الحالة: تعذر قراءة الملف (${e.message ?: "خطأ غير معروف"})"
                        Toast.makeText(this, "فشل الاستيراد؛ لم تُحذف البيانات السابقة.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        importExecutor.shutdown()
        super.onDestroy()
    }

    private fun rebuildSelectionCheckBoxes() {
        selectionListContainer.removeAllViews()
        checkBoxes.clear()

        if (allCustomers.isEmpty()) {
            selectionListContainer.addView(TextView(this).apply {
                text = "لم يتم العثور على عملاء في الملف."
                setTextColor(Color.parseColor("#475569"))
                textSize = 13f
                setPadding(12, 12, 12, 12)
            })
            return
        }

        val fmt = DecimalFormat("#,##0.##")
        allCustomers.forEachIndexed { idx, customer ->
            val cb = CheckBox(this).apply {
                text = "${idx + 1}. ${customer.displayTitle}  (الرصيد: ${fmt.format(customer.closingBalance)}$)"
                setTextColor(Color.parseColor("#0F172A"))
                textSize = 13f
                isChecked = ::store.isInitialized && customer.customerCode in store.getScheduledCodes()
                setPadding(8, 10, 8, 10)
            }
            checkBoxes.add(cb)
            selectionListContainer.addView(cb)
        }
    }

    private fun setAllCheckBoxes(checked: Boolean) {
        checkBoxes.forEach { it.isChecked = checked }
    }

    private fun scheduleSelectedCustomers() {
        val selected = mutableListOf<CustomerDetailedRecord>()
        for (i in checkBoxes.indices) {
            if (checkBoxes[i].isChecked && i < allCustomers.size) {
                selected.add(allCustomers[i])
            }
        }
        scheduledCustomers = selected
        store.setScheduled(scheduledCustomers.map { it.customerCode })
        rebuildScheduledTable()
        tvStatus.text = "الحالة: تم حفظ جدولة ${scheduledCustomers.size} عميل على الجهاز."
    }

    private fun rebuildScheduledTable() {
        val navyColor = Color.parseColor("#1E3A5F")
        val textDark = Color.parseColor("#0F172A")
        val fmt = DecimalFormat("#,##0.##")

        tableContainer.removeAllViews()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(navyColor)
        }

        val cols = listOf(
            "اسم العميل" to 340,
            "رصيد العميل الحالي" to 190,
            "آخر فاتورة وتاريخها" to 250,
            "آخر سند وتاريخه" to 250
        )

        cols.forEach { (title, widthPx) ->
            headerRow.addView(TextView(this).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(12, 16, 12, 16)
                layoutParams = LinearLayout.LayoutParams(widthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
        }
        tableContainer.addView(headerRow)

        if (scheduledCustomers.isEmpty()) {
            tableContainer.addView(TextView(this).apply {
                text = "لا يوجد عملاء مجدولون حالياً. اختر عملاء ثم اضغط «جدولة العملاء المحددين»."
                setTextColor(Color.parseColor("#475569"))
                textSize = 13f
                setPadding(16, 20, 16, 20)
            })
            return
        }

        scheduledCustomers.forEachIndexed { index, item ->
            val rowBg = if (index % 2 == 0) Color.WHITE else Color.parseColor("#F8FAFC")
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(rowBg)
            }

            val lastInvoiceStr = if (item.lastInvoiceAmount > 0.0 || item.lastInvoiceDate.isNotBlank()) {
                val d = item.lastInvoiceDate.ifBlank { "--/--" }
                "${fmt.format(item.lastInvoiceAmount)}$  ($d)"
            } else {
                "لا توجد فاتورة"
            }

            val lastPaymentStr = if (item.lastPaymentAmount > 0.0 || item.lastPaymentDate.isNotBlank()) {
                val d = item.lastPaymentDate.ifBlank { "--/--" }
                "${fmt.format(item.lastPaymentAmount)}$  ($d)"
            } else {
                "لا يوجد سند"
            }

            val cells = listOf(
                item.displayTitle to 340,
                "${fmt.format(item.closingBalance)}$" to 190,
                lastInvoiceStr to 250,
                lastPaymentStr to 250
            )

            cells.forEach { (value, widthPx) ->
                rowView.addView(TextView(this).apply {
                    text = value
                    setTextColor(textDark)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(12, 14, 12, 14)
                    layoutParams = LinearLayout.LayoutParams(widthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
                })
            }

            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2)
            }

            rowView.addView(createSmallButton("إزالة", Color.parseColor("#B91C1C")).apply {
                setOnClickListener {
                    scheduledCustomers = scheduledCustomers.filterNot { it.customerCode == item.customerCode }
                    store.setScheduled(scheduledCustomers.map { it.customerCode })
                    rebuildScheduledTable()
                    tvStatus.text = "الحالة: أزيل العميل من الجدول فقط، وبياناته ما زالت محفوظة."
                }
            }, LinearLayout.LayoutParams(150, LinearLayout.LayoutParams.WRAP_CONTENT))
            tableContainer.addView(rowView)
            tableContainer.addView(divider)
        }
    }

    private fun populateCustomerSpinner() {
        val labels = allCustomers.map { it.displayTitle }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinnerStatementCustomer.adapter = adapter
        selectedStatementCustomer = allCustomers.firstOrNull()
        updateStatementPreview()
    }

    private fun updateStatementPreview() {
        val customer = selectedStatementCustomer ?: return
        val fmt = DecimalFormat("#,##0.##")
        val invDate = customer.lastInvoiceDate.ifBlank { "--/--" }
        val payDate = customer.lastPaymentDate.ifBlank { "--/--" }
        tvStatementPreview.text =
            "العميل: ${customer.displayTitle}\n" +
            "الرصيد الحالي: ${fmt.format(customer.closingBalance)}$  |  عدد الحركات: ${customer.entries.size}\n" +
            "آخر فاتورة: ${fmt.format(customer.lastInvoiceAmount)}$ ($invDate)  |  آخر سند: ${fmt.format(customer.lastPaymentAmount)}$ ($payDate)"
    }

    private fun generatePdfForSelectedCustomer() {
        val customer = selectedStatementCustomer
        if (customer == null) {
            Toast.makeText(this, "اختر عميلاً أولاً بعد رفع الملف", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val pdfFile = engine.generateCustomerStatementPdf(this, customer)
            lastGeneratedPdf = pdfFile
            tvStatus.text = "الحالة: تم إنشاء ملف PDF لكشف حساب (${customer.displayTitle}) باسم ${pdfFile.name}"
            Toast.makeText(this, "تم إنشاء ملف PDF بنجاح", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            tvStatus.text = "الحالة: خطأ أثناء إنشاء PDF (${e.message})"
        }
    }

    private fun sharePdfViaWhatsApp() {
        val file = lastGeneratedPdf
        if (file == null || !file.exists()) {
            val customer = selectedStatementCustomer
            if (customer != null) {
                generatePdfForSelectedCustomer()
            } else {
                Toast.makeText(this, "اختر عميلاً وأنشئ ملف PDF أولاً", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val targetFile = lastGeneratedPdf ?: return
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                targetFile
            )

            val whatsAppIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setPackage("com.whatsapp")
            }

            try {
                startActivity(whatsAppIntent)
            } catch (_: Exception) {
                val chooser = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(chooser, "مشاركة أو حفظ كشف الحساب PDF"))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر مشاركة ملف PDF (${e.message})", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createSectionCard(bgColor: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 20, 22, 20)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#CBD5E1"))
            }
        }
    }

    private fun createActionButton(label: String, bgColor: Int): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(20, 20, 20, 20)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 16f
            }
        }
    }

    private fun createSmallButton(label: String, bgColor: Int): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(12, 12, 12, 12)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 14f
            }
        }
    }

    private fun addSpace(parent: LinearLayout, heightPx: Int) {
        parent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, heightPx)
        })
    }
}
