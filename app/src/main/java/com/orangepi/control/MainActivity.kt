package com.orangepi.control

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Thin shell for the Orangepi control hub. On launch it probes the known addresses
 * (saved one first, then the board's hotspot and the USB cable) for /api/ping and
 * loads the hub from the first that answers. If none answers it asks for an address.
 * Everything else — the UI and all functions — lives on the board's hub page.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val port = 8088
    private val prefs by lazy { getSharedPreferences("orangepi", MODE_PRIVATE) }
    private val version by lazy {
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
    }

    // addresses tried in order; the saved one (if any) is prepended at runtime
    private val candidates = listOf("192.168.50.1", "192.168.7.1")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) discoverOrAsk(force = true)
            }
        }
        Toast.makeText(this, "Orangepi v$version", Toast.LENGTH_SHORT).show()
        discoverOrAsk(force = false)
    }

    /** Try the saved address, then the candidates; load the first that answers /api/ping. */
    private fun discoverOrAsk(force: Boolean) {
        val saved = prefs.getString("ip", null)
        val list = (listOfNotNull(saved) + candidates).distinct()
        thread {
            val hit = list.firstOrNull { ping(it) } ?: scanLan()
            runOnUiThread {
                if (hit != null) {
                    prefs.edit().putString("ip", hit).apply()
                    web.loadUrl("http://$hit:$port/")
                } else {
                    askAddress()
                }
            }
        }
    }

    /** The router assigns the board's address, so look through the phone's own /24. */
    private fun scanLan(): String? {
        // local links only, never the mobile-data interface
        val own = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.name.startsWith("wlan") || it.name.startsWith("swlan") || it.name.startsWith("ap") }
            .flatMap { it.inetAddresses.toList() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
        val hosts = own.flatMap { a -> (1..254).map { a.substringBeforeLast('.') + "." + it } - a }
        if (hosts.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(32)
        return try {
            pool.invokeAny(hosts.map { h -> Callable { if (ping(h)) h else error("no hub") } })
        } catch (e: ExecutionException) {
            null
        } finally {
            pool.shutdownNow()
        }
    }

    private fun ping(ip: String): Boolean = try {
        val c = (URL("http://$ip:$port/api/ping").openConnection() as HttpURLConnection).apply {
            connectTimeout = 1500; readTimeout = 1500; requestMethod = "GET"
        }
        val ok = c.responseCode == 200 && c.inputStream.bufferedReader().readText().contains("orangepi")
        c.disconnect(); ok
    } catch (e: Exception) { false }

    private fun askAddress() {
        val input = android.widget.EditText(this).apply {
            hint = "IP платы, напр. 192.168.50.1"
            setText(prefs.getString("ip", ""))
        }
        AlertDialog.Builder(this)
            .setTitle("Orangepi не найден · v$version")
            .setMessage("Подключите телефон к плате (Wi-Fi-точка OrangePi, кабель или общая сеть) и укажите адрес, либо повторите поиск.")
            .setView(input)
            .setPositiveButton("Открыть") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) {
                    prefs.edit().putString("ip", ip).apply()
                    web.loadUrl("http://$ip:$port/")
                }
            }
            .setNeutralButton("Поиск") { _, _ -> discoverOrAsk(force = true) }
            .setCancelable(false)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) { web.goBack(); return true }
        return super.onKeyDown(keyCode, event)
    }
}
