package com.example.smsfrowarder

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_BATTERY_LOW
import android.database.Cursor
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.CallLog
import android.provider.CallLog.Calls.MISSED_TYPE
import android.provider.Telephony
import android.telephony.*
import com.example.smsfrowarder.model.SimSlot
import kotlinx.coroutines.*
import java.util.*

class SMSReceiver(
    private val rulesRepository: RulesRepository,
    private val evaluator: RuleEvaluator,
    private val dispatcher: ForwardDispatcher
) : BroadcastReceiver() {

    companion object {
        private const val EXTRA_SUBSCRIPTION_ID = "android.telephony.extra.SUBSCRIPTION_INDEX"
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var telephonyCallback: TelephonyCallback? = null
    private var telephonyManager: TelephonyManager? = null
    private var previousCallState = -1
    private var legacyPhoneNumber: String? = null

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> {
                val subId = intent.getIntExtra(EXTRA_SUBSCRIPTION_ID, -1)
                val slot  = evaluator.resolveSlot(subId)
                processSMS(context, Telephony.Sms.Intents.getMessagesFromIntent(intent), slot)
            }
            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> registerCallStateListener(context)
            ACTION_BATTERY_LOW -> {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val rules = rulesRepository.getRules().filter { it.enabled }
                scope.launch { dispatcher.dispatch("Low battery! $level% left", "SYSTEM", rules) }
            }
        }
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyCallback?.let { telephonyManager?.unregisterTelephonyCallback(it) }
        }
        telephonyCallback = null
        telephonyManager  = null
        scope.cancel()
    }

    private fun processSMS(context: Context, messages: Array<SmsMessage>, slot: SimSlot?) {
        messages.firstOrNull()?.let { first ->
            val sender     = first.displayOriginatingAddress.orEmpty()
            val body       = messages.joinToString("") { it.displayMessageBody }.highlightCode()
            val receivedAt = first.timestampMillis
            val date       = Date(receivedAt)
            val simSlotInt = when (slot) { SimSlot.SIM_1 -> 1; SimSlot.SIM_2 -> 2; else -> 0 }
            val simTag     = when (slot) { SimSlot.SIM_1 -> "SIM 1"; SimSlot.SIM_2 -> "SIM 2"; else -> "SIM ?" }
            val text       = "📱 *$simTag* — From *${escapeMarkdown(sender)}* at $date\n\n$body"
            val preview    = "From: $sender\n${body.take(80)}"

            // پیدا کردن URI ردیف SMS در inbox برای mark-as-read بعداً
            val smsUri = findSmsUri(context, sender, receivedAt)

            val matched = evaluator.matching(rulesRepository.getRules(), sender, slot)
            if (matched.isNotEmpty()) {
                val ruleIds = matched.map { it.id }.joinToString(",")
                val confirmIntent = Intent(context, SendConfirmActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    putExtra(SendConfirmActivity.EXTRA_TEXT,       text)
                    putExtra(SendConfirmActivity.EXTRA_SENDER,     sender)
                    putExtra(SendConfirmActivity.EXTRA_RULE_IDS,   ruleIds)
                    putExtra(SendConfirmActivity.EXTRA_PREVIEW,    preview)
                    putExtra(SendConfirmActivity.EXTRA_RECEIVED_AT, receivedAt)
                    putExtra(SendConfirmActivity.EXTRA_SIM_SLOT,   simSlotInt)
                    putExtra(SendConfirmActivity.EXTRA_SMS_URI,    smsUri)
                }
                context.startActivity(confirmIntent)
            } else {
                // هیچ قانونی اعمال نشد — فقط در لاگ ثبت می‌کنیم
                scope.launch {
                    dispatcher.dispatch(
                        text, sender, emptyList(),
                        receivedAt = receivedAt,
                        simSlot = simSlotInt,
                        smsUri = smsUri
                    )
                }
            }
        }
    }

    /** پیدا کردن URI ردیف SMS در Telephony.Sms.Inbox */
    @SuppressLint("Range")
    private fun findSmsUri(context: Context, sender: String, timestampMs: Long): String {
        return try {
            val cursor: Cursor? = context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE),
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.DATE} >= ?",
                arrayOf(sender, (timestampMs - 5000).toString()),
                "${Telephony.Sms.DATE} DESC"
            )
            cursor?.use {
                if (it.moveToFirst()) {
                    val id = it.getLong(it.getColumnIndex(Telephony.Sms._ID))
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, id.toString()).toString()
                } else ""
            } ?: ""
        } catch (e: Exception) { "" }
    }

    private fun registerCallStateListener(context: Context) {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        telephonyManager = tm
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyCallback?.let { tm.unregisterTelephonyCallback(it) }
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    if (state == TelephonyManager.CALL_STATE_IDLE && previousCallState == TelephonyManager.CALL_STATE_RINGING)
                        readCallLogs(context)
                    previousCallState = state
                }
            }
            telephonyCallback = cb
            tm.registerTelephonyCallback(context.mainExecutor, cb)
        } else {
            @Suppress("DEPRECATION")
            tm.listen(object : PhoneStateListener() {
                @Deprecated("Deprecated in API 31")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    if (state == TelephonyManager.CALL_STATE_IDLE && previousCallState == TelephonyManager.CALL_STATE_RINGING) {
                        val rules = rulesRepository.getRules().filter { it.enabled }
                        scope.launch { dispatcher.dispatch("📞 Missed call from `${escapeMarkdown(legacyPhoneNumber)}`", legacyPhoneNumber ?: "", rules) }
                    }
                    legacyPhoneNumber = phoneNumber ?: legacyPhoneNumber
                    previousCallState = state
                }
            }, PhoneStateListener.LISTEN_CALL_STATE)
        }
    }

    @SuppressLint("Range", "MissingPermission")
    private fun readCallLogs(context: Context) {
        val cursor = context.contentResolver.query(CallLog.Calls.CONTENT_URI, null, null, null, CallLog.Calls.DEFAULT_SORT_ORDER)
        try {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    val number = cursor.getString(cursor.getColumnIndex(CallLog.Calls.NUMBER))
                    val name   = cursor.getString(cursor.getColumnIndex(CallLog.Calls.CACHED_NAME))
                    val type   = cursor.getInt(cursor.getColumnIndex(CallLog.Calls.TYPE))
                    val date   = cursor.getLong(cursor.getColumnIndex(CallLog.Calls.DATE))
                    if (type == MISSED_TYPE) {
                        val rules = rulesRepository.getRules().filter { it.enabled }
                        scope.launch { dispatcher.dispatch("📞 Missed call from `${escapeMarkdown(number)}` ($name). ${Date(date)}", number ?: "", rules) }
                        break
                    }
                } while (cursor.moveToNext())
                cursor.close()
            } else {
                val rules = rulesRepository.getRules().filter { it.enabled }
                scope.launch { dispatcher.dispatch("📞 Missed call from unknown", "", rules) }
            }
        } catch (_: Exception) {}
    }

    private fun String.highlightCode(): String {
        var result = this
        "\\d{4,}|[A-Z\\d]{4,}".toRegex().findAll(result).forEach { result = result.replace(it.value, "`${it.value}`") }
        return result
    }

    private fun escapeMarkdown(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        return input.replace("_", "\\_").replace("*", "\\*").replace("`", "\\`").replace("[", "\\[")
    }
}
