package com.example.smsfrowarder.model

import java.util.UUID

enum class LogStatus { PENDING, SUCCESS, FAILED }

data class LogEntry(
    val id: String = UUID.randomUUID().toString(),
    /** زمانی که پیام از شبکه رسید (epoch ms) */
    val receivedAt: Long = System.currentTimeMillis(),
    /** زمانی که ارسال به مقصد انجام شد یا آخرین تلاش صورت گرفت */
    val timestamp: Long = System.currentTimeMillis(),
    val sender: String,
    val messagePreview: String,
    /** نام قانون مطابق؛ خالی = هیچ قانونی اعمال نشد */
    val ruleName: String,
    val destination: String,
    var status: LogStatus = LogStatus.PENDING,
    var errorMessage: String = "",
    val fullMessage: String,
    val ruleId: String,
    /** شماره سیم‌کارتی که SMS روی آن دریافت شد (1، 2 یا 0 = نامشخص) */
    val simSlot: Int = 0,
    /** آیا SMS در inbox گوشی به‌عنوان خوانده‌شده علامت خورده */
    var smsMarkedRead: Boolean = false,
    /** URI ردیف SMS در ContentProvider برای mark-as-read */
    val smsUri: String = ""
)
