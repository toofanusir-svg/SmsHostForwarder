package com.example.smsfrowarder

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.smsfrowarder.model.LogEntry
import com.example.smsfrowarder.model.LogStatus
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class LogActivity : BaseActivity() {

    private lateinit var logRepo:   LogRepository
    private lateinit var rulesRepo: RulesRepository
    private lateinit var adapter:   LogAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)

        val app = App.get(this)
        logRepo   = app.logRepository
        rulesRepo = app.rulesRepository

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbarLog))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        adapter = LogAdapter(
            onRetry  = { entry -> retryEntry(entry) },
            onDetail = { entry -> showDetail(entry) }
        )
        val rv = findViewById<RecyclerView>(R.id.rvLog)
        rv.layoutManager = LinearLayoutManager(this).apply { reverseLayout = true; stackFromEnd = true }
        rv.adapter = adapter

        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.log_clear_title))
                .setMessage(getString(R.string.log_clear_msg))
                .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        logRepo.clearAll()
                        refreshList()
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun refreshList() {
        lifecycleScope.launch(Dispatchers.IO) {
            val entries = logRepo.getAll().sortedByDescending { it.receivedAt }
            withContext(Dispatchers.Main) { adapter.submitList(entries) }
        }
    }

    private fun retryEntry(entry: LogEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val rules = rulesRepo.getRules()
            logRepo.updateStatus(entry.id, LogStatus.PENDING, "")
            withContext(Dispatchers.Main) { refreshList() }
            ForwardDispatcher(logRepo, applicationContext).retry(entry, rules)
            refreshList()
        }
    }

    private fun showDetail(entry: LogEntry) {
        val simLabel = when (entry.simSlot) { 1 -> "SIM 1"; 2 -> "SIM 2"; else -> "نامشخص" }
        val ruleInfo = if (entry.ruleName.isEmpty()) "بدون قانون" else entry.ruleName
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.log_detail_title))
            .setMessage(
                "فرستنده: ${entry.sender.ifEmpty { "SYSTEM" }}\n" +
                "سیم‌کارت: $simLabel\n" +
                "دریافت: ${formatTime(entry.receivedAt)}\n" +
                "قانون: $ruleInfo\n" +
                "مقصد: ${entry.destination.ifEmpty { "—" }}\n" +
                "ارسال: ${formatTime(entry.timestamp)}\n" +
                "وضعیت: ${statusLabel(entry.status)}\n" +
                "SMS خوانده‌شده: ${if (entry.smsMarkedRead) "✓ بله" else "خیر"}\n" +
                (if (entry.errorMessage.isNotEmpty()) "\nخطا: ${entry.errorMessage}\n" else "") +
                "\nمتن:\n${entry.messagePreview}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun statusLabel(status: LogStatus) = when (status) {
        LogStatus.SUCCESS -> "✅ موفق"
        LogStatus.FAILED  -> "❌ ناموفق"
        LogStatus.PENDING -> "⏳ در انتظار"
    }

    private fun formatTime(ts: Long): String =
        SimpleDateFormat("yyyy/MM/dd  HH:mm:ss", Locale.getDefault()).format(Date(ts))

    // ── Adapter ───────────────────────────────────────────────────────────────

    private inner class LogAdapter(
        private val onRetry:  (LogEntry) -> Unit,
        private val onDetail: (LogEntry) -> Unit
    ) : RecyclerView.Adapter<LogAdapter.VH>() {

        private var items: List<LogEntry> = emptyList()

        fun submitList(list: List<LogEntry>) { items = list; notifyDataSetChanged() }
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_log, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            private val tvStatus:   TextView = view.findViewById(R.id.tvLogStatus)
            private val tvReceived: TextView = view.findViewById(R.id.tvLogReceived)
            private val tvSent:     TextView = view.findViewById(R.id.tvLogSent)
            private val tvPreview:  TextView = view.findViewById(R.id.tvLogPreview)
            private val tvSmsRead:  TextView = view.findViewById(R.id.tvSmsRead)
            private val btnRetry:   Button   = view.findViewById(R.id.btnLogRetry)

            fun bind(entry: LogEntry) {
                // آیکون وضعیت
                tvStatus.text = when (entry.status) {
                    LogStatus.SUCCESS -> "✅"
                    LogStatus.FAILED  -> "❌"
                    LogStatus.PENDING -> "⏳"
                }

                // خط ۱: دریافت SMS
                val simLabel = when (entry.simSlot) { 1 -> "SIM 1"; 2 -> "SIM 2"; else -> "" }
                val simPart  = if (simLabel.isNotEmpty()) " از $simLabel" else ""
                tvReceived.text = "📥 ${formatTime(entry.receivedAt)}$simPart — از ${entry.sender.ifEmpty { "SYSTEM" }}"

                // خط ۲: ارسال با قانون
                tvSent.text = if (entry.ruleName.isEmpty()) {
                    "⚪ بدون قانون مطابق"
                } else {
                    val sentTime = formatTime(entry.timestamp)
                    when (entry.status) {
                        LogStatus.SUCCESS -> "📤 $sentTime با قانون «${entry.ruleName}» ارسال شد"
                        LogStatus.FAILED  -> "📤 $sentTime با قانون «${entry.ruleName}» — ناموفق"
                        LogStatus.PENDING -> "📤 در انتظار ارسال با قانون «${entry.ruleName}»"
                    }
                }

                // خط ۳: پیش‌نمایش
                tvPreview.text = entry.messagePreview.take(60)

                // نشان خوانده‌شده
                tvSmsRead.visibility = if (entry.smsMarkedRead) View.VISIBLE else View.GONE

                // دکمه retry — برای ناموفق و برای موفق (ارسال مجدد)
                btnRetry.visibility = if (entry.ruleName.isNotEmpty()) View.VISIBLE else View.GONE
                btnRetry.text = when (entry.status) {
                    LogStatus.FAILED  -> itemView.context.getString(R.string.log_retry)
                    LogStatus.SUCCESS -> itemView.context.getString(R.string.log_resend)
                    LogStatus.PENDING -> itemView.context.getString(R.string.log_retry)
                }
                btnRetry.setOnClickListener { onRetry(entry) }
                itemView.setOnClickListener { onDetail(entry) }
            }
        }
    }
}
