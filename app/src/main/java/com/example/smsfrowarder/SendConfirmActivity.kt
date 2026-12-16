package com.example.smsfrowarder

import android.os.Bundle
import android.os.CountDownTimer
import android.widget.Button
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SendConfirmActivity : BaseActivity() {

    companion object {
        const val EXTRA_TEXT        = "confirm_text"
        const val EXTRA_SENDER      = "confirm_sender"
        const val EXTRA_RULE_IDS    = "confirm_rule_ids"
        const val EXTRA_PREVIEW     = "confirm_preview"
        const val EXTRA_RECEIVED_AT = "confirm_received_at"
        const val EXTRA_SIM_SLOT    = "confirm_sim_slot"
        const val EXTRA_SMS_URI     = "confirm_sms_uri"
    }

    private var timer: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_send_confirm)

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        val text       = intent.getStringExtra(EXTRA_TEXT)       ?: return finish()
        val sender     = intent.getStringExtra(EXTRA_SENDER)     ?: ""
        val ruleIds    = intent.getStringExtra(EXTRA_RULE_IDS)   ?: return finish()
        val preview    = intent.getStringExtra(EXTRA_PREVIEW)    ?: text.take(60)
        val receivedAt = intent.getLongExtra(EXTRA_RECEIVED_AT,  System.currentTimeMillis())
        val simSlot    = intent.getIntExtra(EXTRA_SIM_SLOT,      0)
        val smsUri     = intent.getStringExtra(EXTRA_SMS_URI)    ?: ""

        val tvCountdown = findViewById<TextView>(R.id.tvCountdown)
        val tvPreview   = findViewById<TextView>(R.id.tvPreview)
        val tvFrom      = findViewById<TextView>(R.id.tvFrom)
        val btnCancel   = findViewById<Button>(R.id.btnCancel)

        tvFrom.text    = getString(R.string.send_confirm_from, sender)
        tvPreview.text = preview

        val delaySecs = AppSettings(this).sendDelaySeconds
        if (delaySecs <= 0) {
            // ارسال فوری بدون تایمر
            tvCountdown.text = "0"
            sendNow(text, sender, ruleIds, receivedAt, simSlot, smsUri)
            return
        }

        timer = object : CountDownTimer(delaySecs * 1_000L, 1_000L) {
            override fun onTick(ms: Long) { tvCountdown.text = (ms / 1000).toString() }
            override fun onFinish() {
                tvCountdown.text = "0"
                sendNow(text, sender, ruleIds, receivedAt, simSlot, smsUri)
            }
        }.start()

        btnCancel.setOnClickListener {
            timer?.cancel()
            SmsService.stop(this)
            finish()
        }
    }

    private fun sendNow(
        text: String, sender: String, ruleIdsStr: String,
        receivedAt: Long, simSlot: Int, smsUri: String
    ) {
        val ruleIdSet = ruleIdsStr.split(",").map { it.trim() }.toSet()
        val app = App.get(this)
        lifecycleScope.launch(Dispatchers.IO) {
            val rules = app.rulesRepository.getRules()
                .filter { it.id in ruleIdSet && it.enabled }
            if (rules.isNotEmpty()) {
                ForwardDispatcher(app.logRepository, applicationContext)
                    .dispatch(text, sender, rules,
                        receivedAt = receivedAt,
                        simSlot = simSlot,
                        smsUri = smsUri)
            }
        }
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        timer?.cancel()
    }
}
