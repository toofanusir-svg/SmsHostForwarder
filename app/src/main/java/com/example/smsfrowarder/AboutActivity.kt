package com.example.smsfrowarder

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class AboutActivity : BaseActivity() {

    companion object {
        private const val RELEASES_API =
            "https://api.github.com/repos/toofanusir-svg/SmsHostForwarder/releases/latest"
        private const val RELEASES_PAGE =
            "https://github.com/toofanusir-svg/SmsHostForwarder/releases"

        /** بررسی آپدیت و نمایش دیالوگ در صورت وجود نسخه جدید */
        fun checkAndPromptUpdate(activity: BaseActivity, silent: Boolean = false) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val result = fetchLatestRelease()
                withContext(Dispatchers.Main) {
                    when {
                        result == null -> {
                            if (!silent)
                                Toast.makeText(activity, activity.getString(R.string.update_check_failed), Toast.LENGTH_SHORT).show()
                        }
                        result.isNewer -> showUpdateDialog(activity, result)
                        else -> {
                            if (!silent)
                                Toast.makeText(activity, activity.getString(R.string.update_up_to_date), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        private fun showUpdateDialog(activity: BaseActivity, info: ReleaseInfo) {
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_available_title))
                .setMessage(activity.getString(R.string.update_available_msg, info.tagName, info.body.take(300)))
                .setPositiveButton(activity.getString(R.string.update_btn_download)) { _, _ ->
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                }
                .setNegativeButton(activity.getString(R.string.update_btn_later), null)
                .show()
        }

        fun fetchLatestRelease(): ReleaseInfo? {
            return try {
                val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.connectTimeout = 8_000
                conn.readTimeout = 8_000
                if (conn.responseCode != 200) return null
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag  = json.getString("tag_name").trimStart('v')
                ReleaseInfo(
                    tagName  = json.getString("tag_name"),
                    body     = json.optString("body", ""),
                    htmlUrl  = json.getString("html_url"),
                    isNewer  = isVersionNewer(tag, BuildConfig.VERSION_NAME)
                )
            } catch (e: Exception) { null }
        }

        /** مقایسه ساده x.y.z */
        private fun isVersionNewer(remote: String, local: String): Boolean {
            fun parse(v: String) = v.split(".").mapNotNull { it.toIntOrNull() }
            val r = parse(remote)
            val l = parse(local)
            for (i in 0 until maxOf(r.size, l.size)) {
                val rv = r.getOrElse(i) { 0 }
                val lv = l.getOrElse(i) { 0 }
                if (rv > lv) return true
                if (rv < lv) return false
            }
            return false
        }
    }

    data class ReleaseInfo(val tagName: String, val body: String, val htmlUrl: String, val isNewer: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbarAbout))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val tvVersion    = findViewById<TextView>(R.id.tvAboutVersion)
        val btnCheck     = findViewById<Button>(R.id.btnCheckUpdate)
        val tvUpdateInfo = findViewById<TextView>(R.id.tvUpdateInfo)

        tvVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)

        btnCheck.setOnClickListener {
            tvUpdateInfo.text = getString(R.string.update_checking)
            tvUpdateInfo.visibility = View.VISIBLE
            btnCheck.isEnabled = false

            lifecycleScope.launch(Dispatchers.IO) {
                val result = fetchLatestRelease()
                withContext(Dispatchers.Main) {
                    btnCheck.isEnabled = true
                    when {
                        result == null -> {
                            tvUpdateInfo.text = getString(R.string.update_check_failed)
                        }
                        result.isNewer -> {
                            tvUpdateInfo.text = getString(R.string.update_available_badge, result.tagName)
                            showUpdateDialog(this@AboutActivity, result)
                        }
                        else -> {
                            tvUpdateInfo.text = getString(R.string.update_up_to_date)
                        }
                    }
                }
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
}
