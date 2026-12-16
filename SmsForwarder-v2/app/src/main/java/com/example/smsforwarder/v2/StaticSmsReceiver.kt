package com.example.smsforwarder.v2

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import android.util.Log

/**
 * Static receiver declared in AndroidManifest — required for Xiaomi HyperOS / MIUI.
 *
 * IMPORTANT: This receiver ONLY processes the SMS when SmsService is NOT running.
 * If the service is already running its dynamic SMSReceiver will handle the broadcast
 * (it was registered with RECEIVER_EXPORTED so the system delivers to it directly).
 * Processing here while the service is also running causes duplicate dispatches.
 *
 * Flow:
 *   • Service running  → start-service no-op; return immediately (dynamic receiver handles it)
 *   • Service NOT running → start service, then process this SMS ourselves because the
 *     dynamic receiver is not yet registered.
 */
class StaticSmsReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "StaticSmsReceiver"
        private const val EXTRA_SUBSCRIPTION_ID = "android.telephony.extra.SUBSCRIPTION_INDEX"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages: Array<SmsMessage> =
            Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // If the service is already running, its dynamic receiver (registered with
        // RECEIVER_EXPORTED) will handle this same broadcast. Do NOT process here too.
        if (SmsService.isRunning(context)) {
            Log.d(TAG, "Service running — letting dynamic SMSReceiver handle this broadcast")
            return
        }

        // Service is not running: wake it and process this SMS ourselves.
        Log.i(TAG, "Service not running — starting and processing SMS in StaticSmsReceiver")
        SmsService.start(context)

        val subId = intent.getIntExtra(
            EXTRA_SUBSCRIPTION_ID,
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        )

        val app       = App.get(context)
        val evaluator = RuleEvaluator(context)
        val slot      = evaluator.resolveSlot(subId)

        val first   = messages.first()
        val sender  = first.displayOriginatingAddress.orEmpty()
        val body    = messages.joinToString("") { it.displayMessageBody.orEmpty() }
            .highlightCode()
        val date    = java.util.Date(first.timestampMillis)
        val simTag  = when (slot) {
            com.example.smsforwarder.v2.model.SimSlot.SIM_1 -> "SIM 1"
            com.example.smsforwarder.v2.model.SimSlot.SIM_2 -> "SIM 2"
            else -> "SIM ?"
        }
        val text    = "\uD83D\uDCF1 *$simTag* — From *${escapeMarkdown(sender)}* at $date\n\n$body"
        val preview = "From: $sender\n${body.take(80)}"

        val matched = evaluator.matching(app.rulesRepository.getRules(), sender, slot)
        if (matched.isEmpty()) return

        val ruleIds = matched.map { it.id }.joinToString(",")

        val confirmIntent = Intent(context, SendConfirmActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(SendConfirmActivity.EXTRA_TEXT,     text)
            putExtra(SendConfirmActivity.EXTRA_SENDER,   sender)
            putExtra(SendConfirmActivity.EXTRA_RULE_IDS, ruleIds)
            putExtra(SendConfirmActivity.EXTRA_PREVIEW,  preview)
        }
        context.startActivity(confirmIntent)
    }

    private fun String.highlightCode(): String {
        var result = this
        "\\d{4,}|[A-Z\\d]{4,}".toRegex()
            .findAll(result)
            .forEach { result = result.replace(it.value, "`${it.value}`") }
        return result
    }

    private fun escapeMarkdown(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        return input
            .replace("_", "\\_")
            .replace("*", "\\*")
            .replace("`", "\\`")
            .replace("[", "\\[")
    }
}
