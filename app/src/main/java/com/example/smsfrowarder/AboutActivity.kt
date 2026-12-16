package com.example.smsfrowarder

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class AboutActivity : BaseActivity() {

    companion object {
        private const val RELEASES_API =
            "https://api.github.com/repos/toofanusir-svg/SmsHostForwarder/releases/latest"
        private const val APK_FILENAME = "SmsForwarder-update.apk"

        fun checkAndPromptUpdate(activity: BaseActivity, silent: Boolean = false) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val info = fetchLatestRelease()
                withContext(Dispatchers.Main) {
                    when {
                        info == null -> {
                            if (!silent)
                                Toast.makeText(activity, activity.getString(R.string.update_check_failed), Toast.LENGTH_SHORT).show()
                        }
                        info.isNewer -> showUpdateDialog(activity, info)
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
                .setMessage(activity.getString(R.string.update_available_msg,
                    info.tagName, info.body.take(300)))
                .setPositiveButton(activity.getString(R.string.update_btn_download)) { _, _ ->
                    if (activity is AboutActivity) {
                        activity.startDownloadAndInstall(info)
                    } else {
                        // از MainActivity — باز کردن AboutActivity برای دانلود
                        activity.startActivity(Intent(activity, AboutActivity::class.java).apply {
                            putExtra("auto_download_url", info.apkUrl)
                            putExtra("auto_download_tag", info.tagName)
                        })
                    }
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

                // پیدا کردن APK در assets
                val assets = json.getJSONArray("assets")
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.getString("name")
                    if (name.endsWith(".apk") && !name.contains("decoder", ignoreCase = true)) {
                        apkUrl = asset.getString("browser_download_url")
                        break
                    }
                }

                ReleaseInfo(
                    tagName  = json.getString("tag_name"),
                    body     = json.optString("body", ""),
                    htmlUrl  = json.getString("html_url"),
                    apkUrl   = apkUrl,
                    isNewer  = isVersionNewer(tag, BuildConfig.VERSION_NAME)
                )
            } catch (e: Exception) { null }
        }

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

    data class ReleaseInfo(
        val tagName: String,
        val body: String,
        val htmlUrl: String,
        val apkUrl: String,
        val isNewer: Boolean
    )

    private var downloadId: Long = -1L
    private var installLaunched = false
    private lateinit var tvUpdateInfo: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnCheck: Button

    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id == downloadId) installDownloadedApk()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbarAbout))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        tvUpdateInfo = findViewById(R.id.tvUpdateInfo)
        progressBar  = findViewById(R.id.progressUpdate)
        btnCheck     = findViewById(R.id.btnCheckUpdate)

        findViewById<TextView>(R.id.tvAboutVersion).text =
            getString(R.string.about_version, BuildConfig.VERSION_NAME)

        btnCheck.setOnClickListener { runUpdateCheck() }

        // ثبت receiver برای اتمام دانلود
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        }

        // اگر از MainActivity با auto_download_url آمدیم
        val autoUrl = intent.getStringExtra("auto_download_url")
        val autoTag = intent.getStringExtra("auto_download_tag")
        if (!autoUrl.isNullOrEmpty() && !autoTag.isNullOrEmpty()) {
            startDownloadAndInstall(ReleaseInfo(autoTag, "", "", autoUrl, true))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(downloadReceiver) }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun runUpdateCheck() {
        tvUpdateInfo.text = getString(R.string.update_checking)
        tvUpdateInfo.visibility = View.VISIBLE
        progressBar.visibility = View.GONE
        btnCheck.isEnabled = false

        lifecycleScope.launch(Dispatchers.IO) {
            val info = fetchLatestRelease()
            withContext(Dispatchers.Main) {
                btnCheck.isEnabled = true
                when {
                    info == null -> tvUpdateInfo.text = getString(R.string.update_check_failed)
                    info.isNewer -> {
                        tvUpdateInfo.text = getString(R.string.update_available_badge, info.tagName)
                        showUpdateDialog(this@AboutActivity, info)
                    }
                    else -> tvUpdateInfo.text = getString(R.string.update_up_to_date)
                }
            }
        }
    }

    fun startDownloadAndInstall(info: ReleaseInfo) {
        if (info.apkUrl.isEmpty()) {
            Toast.makeText(this, getString(R.string.update_no_apk), Toast.LENGTH_LONG).show()
            return
        }

        installLaunched = false
        tvUpdateInfo.text = getString(R.string.update_downloading)
        tvUpdateInfo.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        btnCheck.isEnabled = false

        // حذف APK قدیمی اگر وجود داشت
        val dlDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
        val dest = File(dlDir, APK_FILENAME)
        if (dest.exists()) dest.delete()

        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle(getString(R.string.app_name))
            setDescription(getString(R.string.update_downloading_desc, info.tagName))
            setDestinationUri(Uri.fromFile(dest))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setMimeType("application/vnd.android.package-archive")
        }
        downloadId = dm.enqueue(request)

        // polling progress
        lifecycleScope.launch(Dispatchers.IO) {
            while (true) {
                val query  = DownloadManager.Query().setFilterById(downloadId)
                val cursor = dm.query(query)
                if (cursor == null || !cursor.moveToFirst()) break

                val status    = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total      = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                cursor.close()

                withContext(Dispatchers.Main) {
                    if (total > 0) {
                        progressBar.max = 100
                        progressBar.progress = ((downloaded * 100) / total).toInt()
                        tvUpdateInfo.text = getString(R.string.update_downloading_pct,
                            ((downloaded * 100) / total).toInt())
                    }
                }

                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> { withContext(Dispatchers.Main) { installDownloadedApk() }; break }
                    DownloadManager.STATUS_FAILED     -> { withContext(Dispatchers.Main) { onDownloadFailed() }; break }
                }
                Thread.sleep(500)
            }
        }
    }

    private fun installDownloadedApk() {
        if (installLaunched) return   // polling loop و receiver هر دو صدا می‌زنند — فقط یک‌بار
        installLaunched = true
        progressBar.visibility = View.GONE
        btnCheck.isEnabled = true
        tvUpdateInfo.text = getString(R.string.update_installing)

        val apkFile = File(
            getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir,
            APK_FILENAME
        )
        if (!apkFile.exists()) {
            tvUpdateInfo.text = getString(R.string.update_install_failed)
            return
        }

        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(this,
                "${applicationContext.packageName}.provider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(installIntent)
    }

    private fun onDownloadFailed() {
        progressBar.visibility = View.GONE
        btnCheck.isEnabled = true
        tvUpdateInfo.text = getString(R.string.update_download_failed)
    }
}
