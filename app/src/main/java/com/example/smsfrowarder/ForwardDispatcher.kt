package com.example.smsfrowarder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.example.smsfrowarder.model.ForwardRule
import com.example.smsfrowarder.model.LogEntry
import com.example.smsfrowarder.model.LogStatus
import com.example.smsfrowarder.model.TelegramDest
import com.example.smsfrowarder.model.WebhookDest
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ForwardDispatcher(
    private val logRepo: LogRepository,
    private val context: Context? = null
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG      = "ForwardDispatcher"
        private val JSON_TYPE      = "application/json".toMediaTypeOrNull()
        /** تأخیر قبل از جستجوی SMS در inbox — سیستم چند ثانیه طول می‌کشد تا SMS را DB کند */
        private const val SMS_DB_DELAY_MS = 3_000L
    }

    // ── Main dispatch ─────────────────────────────────────────────────────────

    suspend fun dispatch(
        text: String,
        sender: String,
        rules: List<ForwardRule>,
        receivedAt: Long = System.currentTimeMillis(),
        simSlot: Int = 0,
        smsUri: String = ""   // اگر خالی باشد، بعد از ارسال جستجو می‌کنیم
    ): List<LogEntry> {
        val entries = mutableListOf<LogEntry>()

        if (rules.isEmpty()) {
            // هیچ قانونی اعمال نشد — فقط ثبت می‌کنیم
            val entry = LogEntry(
                receivedAt = receivedAt,
                sender = sender,
                messagePreview = text.take(80),
                ruleName = "",
                destination = "",
                fullMessage = text,
                ruleId = "",
                simSlot = simSlot,
                smsUri = smsUri,
                status = LogStatus.SUCCESS
            )
            logRepo.add(entry)
            return listOf(entry)
        }

        rules.forEach { rule ->
            rule.telegram?.let { tg ->
                val entry = createEntry(sender, text, rule,
                    "Telegram (${tg.chatIds})", receivedAt, simSlot, smsUri)
                logRepo.add(entry)
                entries += entry
            }
            rule.webhook?.let { wh ->
                val entry = createEntry(sender, text, rule,
                    "Webhook (${wh.url.take(40)})", receivedAt, simSlot, smsUri)
                logRepo.add(entry)
                entries += entry
            }
        }

        entries.map { entry ->
            scope.async { trySend(entry, text, rules, sender, receivedAt) }
        }.awaitAll()

        return entries
    }

    fun retry(entry: LogEntry, rules: List<ForwardRule>) {
        val rule = rules.find { it.id == entry.ruleId } ?: run {
            logRepo.updateStatus(entry.id, LogStatus.FAILED, "Rule no longer exists")
            return
        }
        // وضعیت را به PENDING برگردان تا UI نشان دهد در حال تلاش است
        logRepo.updateStatus(entry.id, LogStatus.PENDING)
        scope.async {
            trySendWithRule(entry, entry.fullMessage, rule)
        }
    }

    // ── OTP ───────────────────────────────────────────────────────────────────

    fun sendOtpTelegram(otpMessage: String, dest: TelegramDest): String? = try {
        sendTelegram(otpMessage, dest); null
    } catch (e: Exception) { e.message ?: "Unknown error" }

    fun sendOtpWebhook(otpMessage: String, dest: WebhookDest): String? = try {
        val body = if (dest.encryptionKey.isNotBlank())
            JsonObject().apply {
                addProperty("message", Crypto.encrypt(otpMessage, dest.encryptionKey))
            }.toString()
        else
            JsonObject().apply { addProperty("message", otpMessage) }.toString()
        sendWebhookRaw(body, dest); null
    } catch (e: Exception) { e.message ?: "Unknown error" }

    // ── Internal ─────────────────────────────────────────────────────────────

    /**
     * ارسال entry — برای حالت dispatch اولیه؛
     * پس از ارسال موفق، URI را جستجو کرده و SMS را خوانده‌شده علامت می‌زند.
     */
    private fun trySend(
        entry: LogEntry,
        text: String,
        rules: List<ForwardRule>,
        sender: String,
        receivedAt: Long
    ) {
        val rule = rules.find { it.id == entry.ruleId } ?: return
        try {
            doSend(entry, text, rule)
            logRepo.updateStatus(entry.id, LogStatus.SUCCESS)
            Log.i(TAG, "Dispatched OK — entry=${entry.id} dest=${entry.destination}")

            // جستجوی URI و mark-as-read با تأخیر
            // (همه entry های یک SMS یک smsUri دارند؛ اولین موفق کافی است)
            markSmsAsReadDelayed(entry)
        } catch (e: Exception) {
            val msg = e.message ?: "Unknown error"
            Log.w(TAG, "Dispatch failed — entry=${entry.id}: $msg")
            logRepo.updateStatus(entry.id, LogStatus.FAILED, msg)
        }
    }

    /** ارسال برای retry — smsUri احتمالاً موجود است */
    private fun trySendWithRule(entry: LogEntry, text: String, rule: ForwardRule) {
        try {
            doSend(entry, text, rule)
            logRepo.updateStatus(entry.id, LogStatus.SUCCESS)
            Log.i(TAG, "Retry OK — entry=${entry.id}")
            if (entry.smsUri.isNotEmpty()) {
                markSmsAsRead(entry.id, entry.smsUri)
            }
        } catch (e: Exception) {
            val msg = e.message ?: "Unknown error"
            Log.w(TAG, "Retry failed — entry=${entry.id}: $msg")
            logRepo.updateStatus(entry.id, LogStatus.FAILED, msg)
        }
    }

    private fun doSend(entry: LogEntry, text: String, rule: ForwardRule) {
        if (entry.destination.startsWith("Telegram")) {
            rule.telegram?.let { sendTelegram(text, it) }
        } else {
            rule.webhook?.let { wh ->
                val value = if (wh.encryptionKey.isNotBlank())
                    Crypto.encrypt(text, wh.encryptionKey) else text
                val body = JsonObject().apply { addProperty("message", value) }.toString()
                sendWebhookRaw(body, wh)
            }
        }
    }

    /**
     * صبر می‌کند سیستم SMS را در inbox ثبت کند، سپس URI را جستجو و mark-as-read می‌کند.
     * اگر URI از قبل در entry موجود باشد، از همان استفاده می‌شود.
     */
    private fun markSmsAsReadDelayed(entry: LogEntry) {
        if (context == null) return
        scope.async {
            Thread.sleep(SMS_DB_DELAY_MS)

            val uri = entry.smsUri.ifEmpty {
                findSmsUri(entry.sender, entry.receivedAt)
            }

            if (uri.isEmpty()) {
                Log.w(TAG, "mark-as-read: could not find SMS URI for sender=${entry.sender}")
                return@async
            }

            // همه entry های مرتبط به این SMS را mark-as-read کن
            markSmsAsRead(entry.id, uri)
        }
    }

    private fun markSmsAsRead(logId: String, smsUri: String) {
        if (context == null) return
        try {
            val uri    = Uri.parse(smsUri)
            val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
            // Note: on Android 10+ only the default SMS app can reliably update READ flag.
            // We attempt it and log the result without crashing.
            val rows = context.contentResolver.update(uri, values, null, null)
            if (rows > 0) {
                logRepo.markSmsRead(logId)
                Log.i(TAG, "SMS marked as read: $smsUri")
            } else {
                // Try the broader inbox URI with a WHERE clause as fallback
                val id = smsUri.substringAfterLast("/")
                val fallbackRows = context.contentResolver.update(
                    Telephony.Sms.CONTENT_URI,
                    values,
                    "${Telephony.Sms._ID} = ?",
                    arrayOf(id)
                )
                if (fallbackRows > 0) {
                    logRepo.markSmsRead(logId)
                    Log.i(TAG, "SMS marked as read (fallback): id=$id")
                } else {
                    Log.w(TAG, "mark-as-read: 0 rows updated — likely not default SMS app (id=$id)")
                    // Still mark in log so UI shows honest state
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "mark-as-read failed: ${e.message}")
        }
    }

    /** جستجوی URI ردیف SMS در inbox بر اساس شماره و زمان */
    private fun findSmsUri(sender: String, timestampMs: Long): String {
        if (context == null) return ""
        return try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.DATE} BETWEEN ? AND ?",
                arrayOf(sender,
                    (timestampMs - 10_000).toString(),
                    (timestampMs + 30_000).toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, id.toString()).toString()
                } else ""
            } ?: ""
        } catch (e: Exception) {
            Log.w(TAG, "findSmsUri failed: ${e.message}")
            ""
        }
    }

    private fun createEntry(
        sender: String, fullMessage: String, rule: ForwardRule,
        destination: String, receivedAt: Long, simSlot: Int, smsUri: String
    ) = LogEntry(
        receivedAt = receivedAt,
        sender = sender,
        messagePreview = fullMessage.take(80),
        ruleName = rule.name,
        destination = destination,
        fullMessage = fullMessage,
        ruleId = rule.id,
        simSlot = simSlot,
        smsUri = smsUri
    )

    // ── Network ───────────────────────────────────────────────────────────────

    private fun sendTelegram(text: String, dest: TelegramDest) {
        dest.chatIds.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { chatId ->
            val payload = JsonObject().apply {
                addProperty("text", text)
                addProperty("parse_mode", "Markdown")
                addProperty("disable_web_page_preview", false)
                addProperty("disable_notification", false)
                addProperty("chat_id", chatId)
            }
            val req = Request.Builder()
                .url("https://api.telegram.org/bot${dest.botToken}/sendMessage")
                .post(payload.toString().toRequestBody(JSON_TYPE))
                .addHeader("accept", "application/json")
                .addHeader("content-type", "application/json")
                .build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            val code = resp.code
            resp.close()
            if (!resp.isSuccessful) throw Exception("HTTP $code: $body")
        }
    }

    private fun sendWebhookRaw(payload: String, dest: WebhookDest) {
        val builder = Request.Builder()
            .url(dest.url)
            .post(payload.toRequestBody(JSON_TYPE))
            .addHeader("content-type", "application/json")
        if (dest.authHeader.isNotBlank()) builder.addHeader("Authorization", dest.authHeader)
        val resp = client.newCall(builder.build()).execute()
        val body = resp.body?.string() ?: ""
        val code = resp.code
        resp.close()
        if (!resp.isSuccessful) throw Exception("HTTP $code: $body")
    }
}
