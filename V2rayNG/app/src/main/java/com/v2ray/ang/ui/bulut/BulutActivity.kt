package com.v2ray.ang.ui.bulut

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.BulutSync
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.main.MainActivity
import com.v2ray.ang.util.Utils
import org.json.JSONArray
import org.json.JSONObject

/** Bulut VPN: prototipiň dizaýny (HTML) WebView-de görkezilýär, VPN ýadrosy v2rayNG-den. */
class BulutActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var running = false
    @Volatile private var errorText = ""

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val i = intent ?: return
            when (i.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> running = true
                AppConfig.MSG_STATE_NOT_RUNNING, AppConfig.MSG_STATE_STOP_SUCCESS -> running = false
                AppConfig.MSG_STATE_START_FAILURE -> {
                    running = false
                    errorText = i.getStringExtra("content") ?: "Birikip bolmady"
                }
            }
        }
    }

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startCore()
        }

    private val syncTask = object : Runnable {
        override fun run() {
            Thread {
                val changed = try { BulutSync.sync() } catch (e: Exception) { false }
                if (changed) notifyServersChanged()
            }.start()
            handler.postDelayed(this, 5 * 60 * 1000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bg = if (night) 0xFF15132B.toInt() else 0xFFF4F1FF.toInt()
        window.decorView.setBackgroundColor(bg)
        web = WebView(this).apply {
            setBackgroundColor(bg)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(Bridge(), "BulutBridge")
            loadUrl("file:///android_asset/bulut/index.html")
        }
        setContentView(web)
        Thread { SettingsManager.initAssets(applicationContext, assets) }.start()
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), Utils.receiverFlags()
        )
        MessageHelper.sendMsg2Service(this, AppConfig.MSG_REGISTER_CLIENT, "")
        handler.post(syncTask)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(syncTask)
        runCatching { unregisterReceiver(receiver) }
        MessageHelper.sendMsg2Service(this, AppConfig.MSG_UNREGISTER_CLIENT, "")
    }

    private fun notifyServersChanged() {
        runOnUiThread { web.evaluateJavascript("window.onServers && window.onServers()", null) }
    }

    private fun bulutServers(): List<String> = MmkvManager.decodeServerList("bulut-cloud")

    private fun ensureSelection() {
        val list = bulutServers()
        val sel = MmkvManager.getSelectServer()
        if (list.isNotEmpty() && (sel.isNullOrEmpty() || sel !in list)) {
            MmkvManager.setSelectServer(list.first())
        }
    }

    private fun requestStart() {
        ensureSelection()
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            errorText = "Serwer ýok"
            return
        }
        if (!SettingsManager.isVpnMode()) {
            startCore()
            return
        }
        val intent = VpnService.prepare(this)
        if (intent == null) startCore() else vpnPermission.launch(intent)
    }

    private fun startCore() {
        // geosite.dat / geoip.dat faýllaryny programmanyň bukjasyna göçürýär (diňe ilkinji gezek)
        SettingsManager.initAssets(applicationContext, assets)
        LauncherManager.startService(this)
    }

    inner class Bridge {
        @JavascriptInterface
        fun isRunning(): Boolean = running

        @JavascriptInterface
        fun takeError(): String {
            val e = errorText
            errorText = ""
            return e
        }

        @JavascriptInterface
        fun getServers(): String {
            ensureSelection()
            val sel = MmkvManager.getSelectServer()
            val arr = JSONArray()
            for (guid in bulutServers()) {
                val p = MmkvManager.decodeServerConfig(guid) ?: continue
                arr.put(
                    JSONObject()
                        .put("id", guid)
                        .put("name", p.remarks)
                        .put("host", p.server ?: "")
                        .put("selected", guid == sel)
                )
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun selectServer(id: String) {
            if (!running) MmkvManager.setSelectServer(id)
        }

        @JavascriptInterface
        fun toggle() {
            runOnUiThread {
                if (running) LauncherManager.stopService(this@BulutActivity) else requestStart()
            }
        }

        @JavascriptInterface
        fun refresh() {
            Thread {
                val changed = try { BulutSync.sync(true) } catch (e: Exception) { false }
                if (changed) notifyServersChanged()
            }.start()
        }

        @JavascriptInterface
        fun openAdvanced() {
            runOnUiThread { startActivity(Intent(this@BulutActivity, MainActivity::class.java)) }
        }
    }
}
