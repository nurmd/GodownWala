package com.example.bhpos

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.example.bhpos.data.repository.CementStockRepositoryImpl
import com.example.bhpos.domain.model.Product
import com.example.bhpos.domain.model.StockTransaction
import com.example.bhpos.domain.model.StockTransactionItem
import com.example.bhpos.domain.model.TransactionType
import com.example.bhpos.printer.BluetoothPrinterManager
import com.example.bhpos.printer.EscPosSlipGenerator
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private val repository = CementStockRepositoryImpl.instance
    private var vibrator: Vibrator? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

        // Hydrate local (Room) persistence before the WebView loads data
        (repository as? com.example.bhpos.data.repository.CementStockRepositoryImpl)?.init(this)

        webView = WebView(this)
        
        val container = android.widget.FrameLayout(this)
        container.fitsSystemWindows = true
        container.addView(webView)
        
        setContentView(container)

        setupWebView()
        applySystemBarsTheme("#F4FAFF")
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            registerReceiver(bluetoothDiscoveryReceiver, filter)
        } catch (_: Exception) {}
        try {
            registerReceiver(bluetoothBondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        } catch (_: Exception) {}
        webView.loadUrl("file:///android_asset/index.html")
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /**
     * Handles incoming test intents and JS evaluation commands from ADB or test scripts.
     */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return

        // Security: never execute JavaScript supplied via an Intent in production.
        // (Removed eval_js handling; only trusted in-app flows may drive the WebView.)

        val testPrint = intent.getBooleanExtra("test_print", false)
        if (testPrint) {
            val name = intent.getStringExtra("printer_name") ?: ""
            val addr = intent.getStringExtra("printer_addr") ?: ""
            val width = intent.getIntExtra("paper_width", 58)
            Thread {
                android.util.Log.d("BH_INTENT_PRINT", "Triggering test print: name='$name', addr='$addr', width=$width")
                val res = AndroidBridge().testPrintPrinter(name, addr, width)
                android.util.Log.d("BH_INTENT_PRINT", "Result: $res")
            }.start()
        }
    }

    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.databaseEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)

        try {
            WebView.setWebContentsDebuggingEnabled(com.example.bhpos.BuildConfig.DEBUG)
        } catch (_: Exception) {}

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                android.util.Log.d("BH_CONSOLE", "${consoleMessage?.message()} -- From line ${consoleMessage?.lineNumber()} of ${consoleMessage?.sourceId()}")
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                try {
                    startActivityForResult(Intent.createChooser(intent, "Select Product Image"), FILE_CHOOSER_REQUEST_CODE)
                } catch (e: Exception) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    return false
                }
                return true
            }
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
    }

    override fun onBackPressed() {
        try {
            webView.evaluateJavascript(
                "(function(){try{return (window.handleAndroidBack&&window.handleAndroidBack())?'true':'false';}catch(e){return 'false';}})()"
            ) { result ->
                if (result != "\"true\"" && result != "true") {
                    runOnUiThread {
                        if (!isFinishing) super@MainActivity.onBackPressed()
                    }
                }
            }
        } catch (_: Exception) {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(bluetoothDiscoveryReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(bluetoothBondReceiver) } catch (_: Exception) {}
        try {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private var pendingInstallApkPath: String? = null

    fun applySystemBarsTheme(hexColor: String = "#F4FAFF") {
        runOnUiThread {
            try {
                val window = this.window
                val color = android.graphics.Color.parseColor(hexColor)
                window.statusBarColor = color
                window.navigationBarColor = color

                val r = android.graphics.Color.red(color)
                val g = android.graphics.Color.green(color)
                val b = android.graphics.Color.blue(color)
                val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                val darkIcons = lum > 0.5

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val decor = window.decorView
                    var flags = decor.systemUiVisibility
                    flags = if (darkIcons) {
                        flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    } else {
                        flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        flags = if (darkIcons) {
                            flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                        } else {
                            flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                        }
                    }
                    decor.systemUiVisibility = flags
                }
            } catch (e: Exception) {
                android.util.Log.e("BH_STATUS_BAR", "Error setting system bars", e)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applySystemBarsTheme("#F4FAFF")
        checkPendingApkInstall()
    }

    private fun checkPendingApkInstall() {
        val path = pendingInstallApkPath ?: return
        val file = java.io.File(path)
        if (!file.exists()) {
            pendingInstallApkPath = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (packageManager.canRequestPackageInstalls()) {
                pendingInstallApkPath = null
                installApkInternal(file)
            }
        } else {
            pendingInstallApkPath = null
            installApkInternal(file)
        }
    }

    fun installApkInternal(file: java.io.File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                pendingInstallApkPath = file.absolutePath
                val permIntent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivityForResult(permIntent, INSTALL_PERM_REQUEST_CODE)
                runOnUiThread {
                    Toast.makeText(this, "Please allow GodownWala to install updates", Toast.LENGTH_LONG).show()
                }
                return
            }

            val uri = AppFileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        } catch (e: Exception) {
            android.util.Log.e("BH_UPDATE", "Failed to launch installer", e)
            runOnUiThread {
                Toast.makeText(this, "Installation error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == INSTALL_PERM_REQUEST_CODE) {
            checkPendingApkInstall()
        } else if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val result = if (data.data != null) {
                    arrayOf(data.data!!)
                } else if (data.clipData != null) {
                    val count = data.clipData!!.itemCount
                    Array(count) { i -> data.clipData!!.getItemAt(i).uri }
                } else {
                    null
                }
                fileChooserCallback?.onReceiveValue(result)
            } else {
                fileChooserCallback?.onReceiveValue(null)
            }
            fileChooserCallback = null
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        runOnUiThread {
            webView.evaluateJavascript("window.onBluetoothPermissionsResult && window.onBluetoothPermissionsResult($granted);", null)
        }
    }

    private val discoveredDevices = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var isScanning = false
    private var pendingBondAddress: String? = null

    /**
     * Pairing is asynchronous: createBond() only starts it. The result comes
     * back here and is forwarded to the web UI so it can save the printer and
     * report success/failure instead of guessing.
     */
    private val bluetoothBondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val device = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return
            val address = try { device.address } catch (_: SecurityException) { null } ?: return
            if (pendingBondAddress != null && address != pendingBondAddress) return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
            if (state == BluetoothDevice.BOND_BONDING) return
            pendingBondAddress = null
            val name = try { device.name ?: "Unknown Device" } catch (_: SecurityException) { "Unknown Device" }
            val bonded = state == BluetoothDevice.BOND_BONDED
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onBluetoothBondChanged && window.onBluetoothBondChanged(" +
                        "${org.json.JSONObject.quote(address)}, ${org.json.JSONObject.quote(name)}, $bonded);",
                    null
                )
            }
        }
    }

    private val bluetoothDiscoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val name = try { device?.name } catch (_: SecurityException) { null }
                    val addr = device?.address
                    if (!addr.isNullOrBlank()) {
                        discoveredDevices[addr] = name ?: "Unknown Device"
                        runOnUiThread {
                            webView.evaluateJavascript("window.onBluetoothDeviceDiscovered && window.onBluetoothDeviceDiscovered(${org.json.JSONObject.quote(name ?: "Unknown Device")}, ${org.json.JSONObject.quote(addr)});", null)
                        }
                    }
                }
                android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    isScanning = false
                    runOnUiThread {
                        webView.evaluateJavascript("window.onBluetoothScanFinished && window.onBluetoothScanFinished();", null)
                    }
                }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "bhpos_bluetooth_prefs"
        private const val KEY_PRINTER_NAME = "active_printer_name"
        private const val KEY_PRINTER_ADDR = "active_printer_address"
        private const val KEY_PRINT_OPTIONS = "active_print_options"
        private const val KEY_SAVED_PRINTERS = "saved_printers"
        private const val KEY_CLOUD_URL = "cloud_sync_url"
        private const val KEY_CURRENT_USER = "current_user_json"
        private const val PERM_REQUEST_CODE = 2001
        private const val FILE_CHOOSER_REQUEST_CODE = 3001
        private const val INSTALL_PERM_REQUEST_CODE = 4001
    }

    fun getCloudUrl(): String {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_CLOUD_URL, "") ?: ""
    }

    fun saveCloudUrl(url: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_CLOUD_URL, url).apply()
    }

    fun getCurrentUser(): String {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_CURRENT_USER, "") ?: ""
    }

    fun saveCurrentUser(json: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_CURRENT_USER, json).apply()
    }

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            checkSelfPermission("android.permission.BLUETOOTH_SCAN") == PackageManager.PERMISSION_GRANTED
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun requestBluetoothPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            perms.add("android.permission.BLUETOOTH_CONNECT")
            perms.add("android.permission.BLUETOOTH_SCAN")
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            perms.add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            perms.add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (perms.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                requestPermissions(perms.toTypedArray(), PERM_REQUEST_CODE)
            }
        }
    }

    /** Printers saved into the selector, as a JSON array of {name,address}. */
    fun getSavedPrinterEntries(): org.json.JSONArray {
        val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_SAVED_PRINTERS, "[]") ?: "[]"
        return try { org.json.JSONArray(raw) } catch (_: Exception) { org.json.JSONArray() }
    }

    fun savePrinterEntry(name: String, address: String) {
        if (address.isBlank()) return
        val entries = getSavedPrinterEntries()
        val cleaned = org.json.JSONArray()
        val entry = JSONObject()
        entry.put("name", name.ifBlank { "Bluetooth Printer" })
        entry.put("address", address)
        cleaned.put(entry)
        for (i in 0 until entries.length()) {
            val old = entries.optJSONObject(i) ?: continue
            if (old.optString("address").equals(address, ignoreCase = true)) continue
            if (cleaned.length() >= 20) break
            cleaned.put(old)
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SAVED_PRINTERS, cleaned.toString()).apply()
    }

    fun removePrinterEntry(address: String) {
        val entries = getSavedPrinterEntries()
        val kept = org.json.JSONArray()
        for (i in 0 until entries.length()) {
            val old = entries.optJSONObject(i) ?: continue
            if (old.optString("address").equals(address, ignoreCase = true)) continue
            kept.put(old)
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SAVED_PRINTERS, kept.toString()).apply()
    }

    fun getSavedPrinterName(): String {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getString(KEY_PRINTER_NAME, "MPT-III") ?: "MPT-III"
    }

    fun getSavedPrinterAddress(): String {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getString(KEY_PRINTER_ADDR, "") ?: ""
    }

    fun saveActivePrinter(name: String, address: String) {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_PRINTER_NAME, name).putString(KEY_PRINTER_ADDR, address).apply()
    }

    fun getSavedPaperWidthForDevice(identifier: String): Int {
        if (identifier.isBlank()) return 0
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getInt("printer_paper_width_" + identifier.trim(), 0)
    }

    fun savePaperWidthForDevice(identifier: String, widthMm: Int) {
        if (identifier.isBlank() || (widthMm != 58 && widthMm != 80)) return
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putInt("printer_paper_width_" + identifier.trim(), widthMm).apply()
    }

    fun resolvePaperWidth(name: String?, address: String?): Int {
        // 1. Check remembered width for address
        if (!address.isNullOrBlank()) {
            val w = getSavedPaperWidthForDevice(address)
            if (w == 58 || w == 80) return w
        }
        // 2. Check remembered width for name
        if (!name.isNullOrBlank()) {
            val w = getSavedPaperWidthForDevice(name)
            if (w == 58 || w == 80) return w
        }
        // 3. Auto-detect from model name keywords
        val detected = com.example.bhpos.printer.BluetoothPrinterManager.detectPaperWidthFromName(name)
        if (!address.isNullOrBlank()) savePaperWidthForDevice(address, detected)
        if (!name.isNullOrBlank()) savePaperWidthForDevice(name, detected)
        return detected
    }

    fun getSavedPrintOptions(): String {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getString(KEY_PRINT_OPTIONS, "{}") ?: "{}"
    }

    fun savePrintOptions(json: String) {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_PRINT_OPTIONS, json).apply()
    }

    inner class AndroidBridge {
        private fun getCurrentUserName(): String {
            val userStr = this@MainActivity.getCurrentUser()
            return if (userStr.isNotBlank()) {
                try { JSONObject(userStr).getString("name") } catch (e: Exception) { "Unknown" }
            } else {
                "Unknown"
            }
        }
        @JavascriptInterface
        fun getCloudUrl(): String {
            return this@MainActivity.getCloudUrl()
        }

        @JavascriptInterface
        fun saveCloudUrl(url: String) {
            this@MainActivity.saveCloudUrl(url)
        }

        @JavascriptInterface
        fun getCurrentUser(): String {
            return this@MainActivity.getCurrentUser()
        }

        @JavascriptInterface
        fun saveCurrentUser(json: String) {
            this@MainActivity.saveCurrentUser(json)
        }

        @JavascriptInterface
        fun syncCloudData(payload: String, callbackId: String) {
            val urlStr = this@MainActivity.getCloudUrl()
            if (urlStr.isBlank()) {
                runOnUiThread {
                    webView.evaluateJavascript("if(window.cloudSyncCallback) window.cloudSyncCallback('$callbackId', false, 'No URL set');", null)
                }
                return
            }

            Thread {
                try {
                    val url = java.net.URL(urlStr)
                    val conn = url.openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json; utf-8")
                    conn.setRequestProperty("Accept", "application/json")
                    conn.doOutput = true

                    conn.outputStream.use { os ->
                        val input = payload.toByteArray(Charsets.UTF_8)
                        os.write(input, 0, input.size)
                    }

                    val code = conn.responseCode
                    if (code in 200..299) {
                        val response = conn.inputStream.bufferedReader().use { it.readText() }
                        runOnUiThread {
                            webView.evaluateJavascript("if(window.cloudSyncCallback) window.cloudSyncCallback('$callbackId', true, ${JSONObject.quote(response)});", null)
                        }
                    } else {
                        val error = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                        runOnUiThread {
                            webView.evaluateJavascript("if(window.cloudSyncCallback) window.cloudSyncCallback('$callbackId', false, ${JSONObject.quote(error)});", null)
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        webView.evaluateJavascript("if(window.cloudSyncCallback) window.cloudSyncCallback('$callbackId', false, ${JSONObject.quote(e.message ?: "Network error")});", null)
                    }
                }
            }.start()
        }

        private val dateFormat = SimpleDateFormat("dd-MMM-yyyy", Locale.ENGLISH)
        private val timeFormat = SimpleDateFormat("hh:mm a", Locale.ENGLISH)

        @JavascriptInterface
        fun getDashboardTelemetry(): String {
            return try {
                val products = repository.getCurrentProducts()
                val totalUnits = products.filter { it.isActive }.sumOf { it.currentStockBags }
                val activeCount = products.count { it.isActive }
                val totalMt = products.filter { it.isActive }.sumOf { (it.currentStockBags * it.weightPerBagKg) / 1000.0 }

                val txs = repository.getCurrentTransactions()
                var inwardUnits = 0
                var dispatchedUnits = 0
                var inwardMt = 0.0
                var dispatchedMt = 0.0
                val dayCal = java.util.Calendar.getInstance()
                dayCal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                dayCal.set(java.util.Calendar.MINUTE, 0)
                dayCal.set(java.util.Calendar.SECOND, 0)
                dayCal.set(java.util.Calendar.MILLISECOND, 0)
                val dayStart = dayCal.timeInMillis
                // One row per slip: duplicated sync rows must not inflate the day
                // totals, and the quantity comes from the slip lines (the same
                // numbers the ledger shows), not from a stored total.
                val seenSlips = HashSet<String>()
                for (tx in txs) {
                    if (!seenSlips.add(tx.slipNo)) continue
                    if (tx.timestamp < dayStart) continue
                    val bags = if (tx.items.isNotEmpty()) tx.items.sumOf { it.quantityBags } else tx.totalBags
                    if (tx.type == com.example.bhpos.domain.model.TransactionType.INWARD) {
                        inwardUnits += bags
                        inwardMt += tx.totalMetricTons
                    } else if (tx.type == com.example.bhpos.domain.model.TransactionType.OUTWARD) {
                        dispatchedUnits += bags
                        dispatchedMt += tx.totalMetricTons
                    }
                }
                // No demo fallbacks: report real zeros when there is no data

                val root = JSONObject()
                root.put("totalStoredBags", totalUnits)
                root.put("totalUnits", totalUnits)
                root.put("activeProductsCount", activeCount)
                root.put("totalMetricTons", totalMt)
                root.put("inwardDayBags", inwardUnits)
                root.put("inwardDayUnits", inwardUnits)
                root.put("inwardDayMt", inwardMt)
                root.put("dispatchedBags", dispatchedUnits)
                root.put("dispatchedUnits", dispatchedUnits)
                root.put("dispatchedMt", dispatchedMt)
                root.put("pendingSlipsCount", txs.count { it.type == com.example.bhpos.domain.model.TransactionType.OUTWARD })
                root.put("netTallyBags", inwardUnits - dispatchedUnits)

                root.toString()
            } catch (e: Exception) {
                "{}"
            }
        }

        @JavascriptInterface
        fun getProducts(): String {
            return try {
                val list = repository.getCurrentProducts()
                val array = JSONArray()
                for (p in list) {
                    val obj = JSONObject()
                    obj.put("id", p.id)
                    obj.put("name", p.name)
                    obj.put("grade", p.grade)
                    obj.put("unit", p.unit)
                    obj.put("weightPerBagKg", p.weightPerBagKg)
                    obj.put("defaultRatePerBag", p.defaultRatePerBag)
                    obj.put("bayLocation", p.bayLocation)
                    obj.put("currentStockBags", p.currentStockBags)
                    obj.put("batchNo", p.batchNo)
                    obj.put("isActive", p.isActive)
                    if (p.imageUrl != null) {
                        obj.put("imageUrl", p.imageUrl)
                    }
                    array.put(obj)
                }
                array.toString()
            } catch (e: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun getParties(): String {
            return try {
                val list = repository.getParties()
                val array = JSONArray()
                for (p in list) {
                    val obj = JSONObject()
                    obj.put("id", p.id)
                    obj.put("name", p.name)
                    obj.put("gstin", p.gstin)
                    obj.put("phone", p.phone)
                    obj.put("defaultDestination", p.defaultDestination)
                    obj.put("accountNo", p.accountNo)
                    array.put(obj)
                }
                array.toString()
            } catch (e: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun setProducts(jsonStr: String): String {
            return try {
                val array = JSONArray(jsonStr)
                val list = mutableListOf<Product>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    list.add(
                        Product(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            grade = obj.optString("grade", "Standard"),
                            weightPerBagKg = obj.optDouble("weightPerBagKg", 50.0),
                            defaultRatePerBag = obj.optDouble("defaultRatePerBag", 0.0),
                            bayLocation = obj.optString("bayLocation", "Unassigned"),
                            currentStockBags = obj.optInt("currentStockBags", 0),
                            batchNo = obj.optString("batchNo", "-"),
                            imageUrl = if (obj.has("imageUrl") && !obj.isNull("imageUrl")) obj.getString("imageUrl").takeIf { it.isNotBlank() } else null,
                            isActive = obj.optBoolean("isActive", true),
                            unit = obj.optString("unit", obj.optString("grade", "Units"))
                        )
                    )
                }
                repository.setProducts(list)
                "ok"
            } catch (e: Exception) {
                "error: ${e.message}"
            }
        }

        @JavascriptInterface
        fun setParties(jsonStr: String): String {
            return try {
                val array = JSONArray(jsonStr)
                val list = mutableListOf<com.example.bhpos.domain.model.Party>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    list.add(
                        com.example.bhpos.domain.model.Party(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            gstin = obj.optString("gstin", "UNREGISTERED"),
                            phone = obj.optString("phone", "-"),
                            defaultDestination = obj.optString("defaultDestination", "Site Delivery"),
                            accountNo = obj.optString("accountNo", "ACC-000")
                        )
                    )
                }
                repository.setParties(list)
                "ok"
            } catch (e: Exception) {
                "error: ${e.message}"
            }
        }

        private fun parsePartyAndPhone(partyInput: String, defaultPhone: String = ""): Pair<String, String> {
            var party = if (partyInput.isNotBlank()) partyInput.trim() else "Direct Walk-in Contractor"
            var phone = defaultPhone.trim()
            if (phone.isBlank()) {
                val lastCommaIdx = party.lastIndexOf(',')
                if (lastCommaIdx != -1) {
                    val candidate = party.substring(lastCommaIdx + 1).trim()
                    if (candidate.matches(Regex("\\d{4,}"))) {
                        phone = candidate
                        party = party.substring(0, lastCommaIdx).trim()
                    }
                }
            }
            if (phone.isBlank()) {
                phone = repository.getParties().find { it.name.equals(party, ignoreCase = true) }?.phone.orEmpty()
            }
            return Pair(party, phone)
        }

        private fun enrichTxWithCustomerPhone(tx: StockTransaction): StockTransaction {
            val (pName, cPhone) = parsePartyAndPhone(tx.partyName, tx.customerPhone)
            val operator = if (tx.dispatchedBy.isNotBlank()) tx.dispatchedBy else getCurrentUserName().ifBlank { "Admin" }
            return if (pName != tx.partyName || cPhone != tx.customerPhone || operator != tx.dispatchedBy) {
                tx.copy(partyName = pName, customerPhone = cPhone, dispatchedBy = operator)
            } else {
                tx
            }
        }

        @JavascriptInterface
        fun setTransactions(jsonStr: String): String {
            return try {
                val array = JSONArray(jsonStr)
                val list = mutableListOf<StockTransaction>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    
                    val itemsArray = obj.optJSONArray("items") ?: JSONArray()
                    val txItems = mutableListOf<StockTransactionItem>()
                    for (j in 0 until itemsArray.length()) {
                        val itemObj = itemsArray.getJSONObject(j)
                        txItems.add(
                            StockTransactionItem(
                                productId = itemObj.optString("productId", ""),
                                productName = itemObj.optString("productName", ""),
                                quantityBags = itemObj.optInt("quantityBags", itemObj.optInt("bags", 0)),
                                metricTons = itemObj.optDouble("metricTons", 0.0),
                                ratePerBag = itemObj.optDouble("ratePerBag", 0.0),
                                batchNo = itemObj.optString("batchNo", ""),
                                bayLocation = itemObj.optString("bayLocation", "")
                            )
                        )
                    }

                    val rawParty = obj.optString("partyName", "Direct Walk-in Contractor")
                    val rawCustPhone = obj.optString("customerPhone", "")
                    val (pName, resolvedCustPhone) = parsePartyAndPhone(rawParty, rawCustPhone)

                    list.add(
                        StockTransaction(
                            id = obj.getString("id"),
                            slipNo = obj.getString("slipNo"),
                            type = try { TransactionType.valueOf(obj.getString("type")) } catch (e: Exception) { TransactionType.OUTWARD },
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                            partyName = pName,
                            vehicleNo = obj.optString("vehicleNo", ""),
                            driverName = obj.optString("driverName", ""),
                            driverPhone = obj.optString("driverPhone", ""),
                            challanNo = obj.optString("challanNo", ""),
                            ewbNo = obj.optString("ewbNo", ""),
                            destinationSite = obj.optString("destinationSite", ""),
                            totalBags = obj.optInt("totalBags", 0),
                            totalMetricTons = obj.optDouble("totalMetricTons", 0.0),
                            totalAmount = obj.optDouble("totalAmount", 0.0),
                            items = txItems,
                            dispatchedBy = obj.optString("dispatchedBy", "Admin"),
                            customerPhone = resolvedCustPhone
                        )
                    )
                }
                val currentLocal = repository.getCurrentTransactions()
                val incomingSlipNos = list.map { it.slipNo }.toSet()
                val localOnly = currentLocal.filter { it.slipNo !in incomingSlipNos }
                repository.setTransactions((localOnly + list).sortedByDescending { it.timestamp })
                "ok"
            } catch (e: Exception) {
                e.printStackTrace()
                "error: ${e.message}"
            }
        }

        @JavascriptInterface
        fun getTransactions(): String {
            return try {
                val list = repository.getCurrentTransactions()
                val array = JSONArray()
                for (t in list) {
                    val obj = JSONObject()
                    obj.put("id", t.id)
                    obj.put("slipNo", t.slipNo)
                    obj.put("type", t.type.name)
                    obj.put("timestamp", t.timestamp)
                    obj.put("dateStr", dateFormat.format(Date(t.timestamp)))
                    obj.put("timeStr", timeFormat.format(Date(t.timestamp)))
                    obj.put("partyName", t.partyName)
                    obj.put("customerPhone", t.customerPhone)
                    obj.put("vehicleNo", t.vehicleNo)
                    obj.put("driverName", t.driverName)
                    obj.put("driverPhone", t.driverPhone)
                    obj.put("challanNo", t.challanNo)
                    obj.put("ewbNo", t.ewbNo)
                    obj.put("destinationSite", t.destinationSite)
                    obj.put("totalBags", t.totalBags)
                    obj.put("totalMetricTons", t.totalMetricTons)
                    obj.put("totalAmount", t.totalAmount)

                    val itemsArray = JSONArray()
                    for (item in t.items) {
                        val itemObj = JSONObject()
                        itemObj.put("productId", item.productId)
                        itemObj.put("productName", item.productName)
                        itemObj.put("quantityBags", item.quantityBags)
                        itemObj.put("metricTons", item.metricTons)
                        itemObj.put("ratePerBag", item.ratePerBag)
                        itemObj.put("batchNo", item.batchNo)
                        itemObj.put("bayLocation", item.bayLocation)
                        itemsArray.put(itemObj)
                    }
                    obj.put("items", itemsArray)
                    array.put(obj)
                }
                array.toString()
            } catch (e: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun recordQuickDispatch(productId: String, bags: Int, partyName: String): String {
            val response = JSONObject()
            try {
                if (bags <= 0) {
                    response.put("success", false)
                    response.put("error", "Quantity must be greater than zero")
                    return response.toString()
                }

                val products = repository.getCurrentProducts()
                var product = products.find { it.id == productId }
                if (product == null) {
                    product = products.find { it.name.equals(productId, ignoreCase = true) }
                }
                if (product == null) {
                    response.put("success", false)
                    response.put("error", "Product not found: $productId")
                    return response.toString()
                }

                val nowMs = System.currentTimeMillis()
                val slipNo = runBlocking { repository.nextSlipNo(nowMs) }
                val mt = (bags * product.weightPerBagKg) / 1000.0
                val amount = bags * product.defaultRatePerBag

                val item = StockTransactionItem(
                    productId = product.id,
                    productName = product.name,
                    quantityBags = bags,
                    metricTons = mt,
                    ratePerBag = product.defaultRatePerBag,
                    batchNo = product.batchNo,
                    bayLocation = product.bayLocation
                )

                val (resolvedParty, resolvedCustPhone) = parsePartyAndPhone(partyName)

                val tx = StockTransaction(
                    id = "tx_${nowMs}_${(0..9999).random()}",
                    slipNo = slipNo,
                    type = TransactionType.OUTWARD,
                    timestamp = nowMs,
                    partyName = resolvedParty,
                    vehicleNo = "MH-12-QZ-4891",
                    driverName = "Express Dispatch",
                    driverPhone = "+91 98220-44102",
                    challanNo = "DC-${System.currentTimeMillis()}",
                    ewbNo = "EWB-${System.currentTimeMillis()}",
                    destinationSite = "Central Industrial Area Bay 2",
                    totalBags = bags,
                    totalMetricTons = mt,
                    totalAmount = amount,
                    items = listOf(item),
                    dispatchedBy = getCurrentUserName(),
                    customerPhone = resolvedCustPhone
                )

                val result = runBlocking { repository.recordDispatch(tx) }
                if (result.isSuccess) {
                    response.put("success", true)
                    response.put("slipNo", slipNo)
                    vibrate(40)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Dispatch failed")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun updateDispatch(
            slipNo: String,
            partyName: String,
            vehicleNo: String,
            driverName: String,
            driverPhone: String,
            site: String,
            challanNo: String,
            ewbNo: String,
            itemsJson: String
        ): String {
            return updateDispatchWithCustomer(
                slipNo = slipNo,
                partyName = partyName,
                customerPhone = "",
                vehicleNo = vehicleNo,
                driverName = driverName,
                driverPhone = driverPhone,
                site = site,
                challanNo = challanNo,
                ewbNo = ewbNo,
                itemsJson = itemsJson,
                timestampMs = 0.0
            )
        }

        @JavascriptInterface
        fun updateDispatchWithCustomer(
            slipNo: String,
            partyName: String,
            customerPhone: String,
            vehicleNo: String,
            driverName: String,
            driverPhone: String,
            site: String,
            challanNo: String,
            ewbNo: String,
            itemsJson: String,
            timestampMs: Double
        ): String {
            val response = JSONObject()
            try {
                val itemsArray = JSONArray(itemsJson)
                if (itemsArray.length() == 0) {
                    response.put("success", false)
                    response.put("error", "No items added to dispatch")
                    return response.toString()
                }

                val products = repository.getCurrentProducts()
                val txItems = mutableListOf<StockTransactionItem>()
                var totalBags = 0
                var totalMt = 0.0
                var totalAmount = 0.0

                for (i in 0 until itemsArray.length()) {
                    val itemObj = itemsArray.getJSONObject(i)
                    val pId = itemObj.getString("productId")
                    val bags = itemObj.getInt("bags")
                    if (bags <= 0) continue

                    var p = products.find { it.id == pId }
                    if (p == null) p = products.find { it.name.equals(pId, ignoreCase = true) }
                    if (p == null) {
                        response.put("success", false)
                        response.put("error", "Product not found: $pId")
                        return response.toString()
                    }

                    val lineMt = (bags * p.weightPerBagKg) / 1000.0
                    val lineAmount = bags * p.defaultRatePerBag

                    totalBags += bags
                    totalMt += lineMt
                    totalAmount += lineAmount

                    txItems.add(
                        StockTransactionItem(
                            productId = p.id, productName = p.name, quantityBags = bags,
                            metricTons = lineMt, ratePerBag = p.defaultRatePerBag, batchNo = p.batchNo, bayLocation = p.bayLocation
                        )
                    )
                }

                if (txItems.isEmpty()) {
                    response.put("success", false)
                    response.put("error", "Total quantity must be greater than zero")
                    return response.toString()
                }

                val existingTx = runBlocking { repository.getTransactionBySlipNo(slipNo) }
                if (existingTx == null) {
                    response.put("success", false)
                    response.put("error", "Slip not found")
                    return response.toString()
                }

                val existingPhone = if (customerPhone.isNotBlank()) customerPhone else existingTx.customerPhone
                val (resolvedParty, resolvedCustPhone) = parsePartyAndPhone(partyName, existingPhone)

                // A blank/zero timestamp keeps the original slip date.
                val slipTs = if (timestampMs > 0) timestampMs.toLong() else existingTx.timestamp

                val tx = existingTx.copy(
                    timestamp = slipTs,
                    partyName = resolvedParty,
                    customerPhone = resolvedCustPhone,
                    vehicleNo = if (vehicleNo.isNotBlank()) vehicleNo else "-",
                    driverName = if (driverName.isNotBlank()) driverName else "-",
                    driverPhone = if (driverPhone.isNotBlank()) driverPhone else "-",
                    challanNo = if (challanNo.isNotBlank()) challanNo else existingTx.challanNo,
                    ewbNo = if (ewbNo.isNotBlank()) ewbNo else "-",
                    destinationSite = if (site.isNotBlank()) site else "-",
                    totalBags = totalBags,
                    totalMetricTons = totalMt,
                    totalAmount = totalAmount,
                    items = txItems
                )

                val result = runBlocking { repository.updateDispatch(tx) }
                if (result.isSuccess) {
                    response.put("success", true)
                    response.put("slipNo", tx.slipNo)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Unknown error")
                }
            } catch (e: Exception) {
                e.printStackTrace()
                response.put("success", false)
                response.put("error", e.message)
            }
            return response.toString()
        }

        @JavascriptInterface
        fun recordDispatch(
            partyName: String,
            vehicleNo: String,
            driverName: String,
            driverPhone: String,
            site: String,
            challanNo: String,
            ewbNo: String,
            itemsJson: String
        ): String {
            return recordDispatchWithCustomer(
                partyName = partyName,
                customerPhone = "",
                vehicleNo = vehicleNo,
                driverName = driverName,
                driverPhone = driverPhone,
                site = site,
                challanNo = challanNo,
                ewbNo = ewbNo,
                itemsJson = itemsJson,
                timestampMs = 0.0
            )
        }

        @JavascriptInterface
        fun recordDispatchWithCustomer(
            partyName: String,
            customerPhone: String,
            vehicleNo: String,
            driverName: String,
            driverPhone: String,
            site: String,
            challanNo: String,
            ewbNo: String,
            itemsJson: String,
            timestampMs: Double
        ): String {
            val response = JSONObject()
            try {
                val itemsArray = JSONArray(itemsJson)
                if (itemsArray.length() == 0) {
                    response.put("success", false)
                    response.put("error", "No items added to dispatch")
                    return response.toString()
                }

                val products = repository.getCurrentProducts()
                val txItems = mutableListOf<StockTransactionItem>()
                var totalBags = 0
                var totalMt = 0.0
                var totalAmount = 0.0

                for (i in 0 until itemsArray.length()) {
                    val itemObj = itemsArray.getJSONObject(i)
                    val pId = itemObj.getString("productId")
                    val bags = itemObj.getInt("bags")
                    if (bags <= 0) continue

                    var p = products.find { it.id == pId }
                    if (p == null) {
                        p = products.find { it.name.equals(pId, ignoreCase = true) }
                    }
                    if (p == null) {
                        response.put("success", false)
                        response.put("error", "Product not found: $pId")
                        return response.toString()
                    }

                    val lineMt = (bags * p.weightPerBagKg) / 1000.0
                    val lineAmount = bags * p.defaultRatePerBag

                    totalBags += bags
                    totalMt += lineMt
                    totalAmount += lineAmount

                    txItems.add(
                        StockTransactionItem(
                            productId = p.id,
                            productName = p.name,
                            quantityBags = bags,
                            metricTons = lineMt,
                            ratePerBag = p.defaultRatePerBag,
                            batchNo = p.batchNo,
                            bayLocation = p.bayLocation
                        )
                    )
                }

                if (txItems.isEmpty()) {
                    response.put("success", false)
                    response.put("error", "Total quantity must be greater than zero")
                    return response.toString()
                }

                val (resolvedParty, resolvedCustPhone) = parsePartyAndPhone(partyName, customerPhone)

                // Slip number is YYMMDD-N for the slip's date; the slip date can
                // be back-dated from the picker, so the number follows that day.
                val nowMs = System.currentTimeMillis()
                val slipTs = if (timestampMs > 0) timestampMs.toLong() else nowMs
                val slipNo = runBlocking { repository.nextSlipNo(slipTs) }
                val tx = StockTransaction(
                    id = "tx_${nowMs}_${(0..9999).random()}",
                    slipNo = slipNo,
                    type = TransactionType.OUTWARD,
                    timestamp = slipTs,
                    partyName = resolvedParty,
                    vehicleNo = if (vehicleNo.isNotBlank()) vehicleNo else "-",
                    driverName = if (driverName.isNotBlank()) driverName else "-",
                    driverPhone = if (driverPhone.isNotBlank()) driverPhone else "-",
                    challanNo = if (challanNo.isNotBlank()) challanNo else "DC-${System.currentTimeMillis()}",
                    ewbNo = if (ewbNo.isNotBlank()) ewbNo else "-",
                    destinationSite = if (site.isNotBlank()) site else "-",
                    totalBags = totalBags,
                    totalMetricTons = totalMt,
                    totalAmount = totalAmount,
                    items = txItems,
                    dispatchedBy = getCurrentUserName(),
                    customerPhone = resolvedCustPhone
                )

                val result = runBlocking { repository.recordDispatch(tx) }
                if (result.isSuccess) {
                    response.put("success", true)
                    response.put("slipNo", slipNo)
                    vibrate(40)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Dispatch failed")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun recordStockIn(productId: String, bags: Int, batchNo: String, bayLocation: String, timestampMs: Double): String {
            val response = JSONObject()
            try {
                if (bags <= 0) {
                    response.put("success", false)
                    response.put("error", "Stock-in bags must be positive")
                    return response.toString()
                }

                val result = runBlocking {
                    repository.recordStockIn(
                        productId, bags, batchNo, bayLocation,
                        if (timestampMs > 0) timestampMs.toLong() else 0L
                    )
                }
                if (result.isSuccess) {
                    response.put("success", true)
                    response.put("slipNo", result.getOrNull())
                    vibrate(40)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Stock in failed")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun deleteDispatch(slipNo: String): String {
            val response = JSONObject()
            try {
                val result = runBlocking { repository.deleteDispatch(slipNo) }
                if (result.isSuccess) {
                    response.put("success", true)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Delete failed")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun addProduct(jsonStr: String): String {
            val response = JSONObject()
            try {
                val obj = JSONObject(jsonStr)
                val id = if (obj.has("id") && obj.getString("id").isNotBlank()) {
                    obj.getString("id")
                } else {
                    val name = obj.getString("name")
                    name.lowercase().replace("\\s+".toRegex(), "_") + "_" + System.currentTimeMillis()
                }
                val name = obj.getString("name")
                val defaultRatePerBag = obj.optDouble("defaultRatePerBag", 0.0)
                val currentStockBags = obj.optInt("currentStockBags", 0)
                val weight = obj.optDouble("weightPerBagKg", 50.0)
                val bay = obj.optString("bayLocation", "Unassigned")
                val batch = obj.optString("batchNo", "NEW")
                val imageUrl = if (obj.has("imageUrl") && !obj.isNull("imageUrl")) obj.getString("imageUrl").takeIf { it.isNotBlank() } else null
                val isActive = obj.optBoolean("isActive", true)
                val unit = obj.optString("unit", obj.optString("grade", "Units"))
                
                val newProduct = Product(
                    id = id,
                    name = name,
                    grade = unit,
                    weightPerBagKg = weight,
                    defaultRatePerBag = defaultRatePerBag,
                    bayLocation = bay,
                    currentStockBags = currentStockBags,
                    batchNo = batch,
                    imageUrl = imageUrl,
                    isActive = isActive,
                    unit = unit
                )
                val result = runBlocking { repository.addProduct(newProduct) }
                if (result.isSuccess) {
                    response.put("success", true)
                    response.put("id", id)
                } else {
                    response.put("success", false)
                    response.put("error", result.exceptionOrNull()?.message ?: "Add failed")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun updateProduct(jsonStr: String): String {
            val response = JSONObject()
            try {
                val obj = JSONObject(jsonStr)
                val id = obj.getString("id")
                val name = obj.getString("name")
                val rate = obj.getDouble("defaultRatePerBag")
                val hasImageKey = obj.has("imageUrl")
                val imageUrl = if (hasImageKey) {
                    if (obj.isNull("imageUrl") || obj.getString("imageUrl").isBlank()) null
                    else obj.getString("imageUrl")
                } else null
                val unit = if (obj.has("unit")) obj.getString("unit") else null
                
                val products = repository.getCurrentProducts()
                val existing = products.find { it.id == id }
                if (existing != null) {
                    val finalUnit = unit ?: existing.unit
                    val weight = if (obj.has("weightPerBagKg")) obj.getDouble("weightPerBagKg") else existing.weightPerBagKg
                    val updated = existing.copy(
                        name = name,
                        defaultRatePerBag = rate,
                        imageUrl = if (hasImageKey) imageUrl else existing.imageUrl,
                        isActive = if (obj.has("isActive")) obj.getBoolean("isActive") else existing.isActive,
                        unit = finalUnit,
                        grade = finalUnit,
                        weightPerBagKg = weight,
                        currentStockBags = if (obj.has("currentStockBags")) obj.optInt("currentStockBags", existing.currentStockBags) else existing.currentStockBags
                    )
                    val result = runBlocking { repository.updateProduct(updated) }
                    if (result.isSuccess) {
                        response.put("success", true)
                    } else {
                        response.put("success", false)
                        response.put("error", result.exceptionOrNull()?.message ?: "Update failed")
                    }
                } else {
                    response.put("success", false)
                    response.put("error", "Product not found")
                }
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Unknown error")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun getSlipText(slipNo: String, paperWidthMm: Int): String {
            return try {
                val tx = runBlocking {
                    if (slipNo.isNotBlank()) {
                        repository.getTransactionBySlipNo(slipNo)
                    } else {
                        repository.getLastSlip()
                    }
                }
                if (tx != null) {
                    val effectiveTx = enrichTxWithCustomerPhone(tx)
                    EscPosSlipGenerator.generatePreviewText(effectiveTx, if (paperWidthMm == 58) 58 else 80)
                } else {
                    "No transaction available for slip ${slipNo}."
                }
            } catch (e: Exception) {
                "Error generating slip: ${e.message}"
            }
        }
        @JavascriptInterface
        fun getSlipTextWithOptions(slipNo: String, paperWidthMm: Int, optionsJson: String): String {
            return try {
                val tx = runBlocking {
                    if (slipNo.isNotBlank()) {
                        repository.getTransactionBySlipNo(slipNo)
                    } else {
                        repository.getLastSlip()
                    }
                }
                if (tx != null) {
                    val effectiveTx = enrichTxWithCustomerPhone(tx)
                    val opts = com.example.bhpos.printer.PrintOptions.fromJson(optionsJson)
                    EscPosSlipGenerator.generatePreviewText(effectiveTx, if (paperWidthMm == 58) 58 else 80, opts)
                } else {
                    "No transaction available for slip ${slipNo}."
                }
            } catch (e: Exception) {
                "Error generating slip: ${e.message}"
            }
        }

        @JavascriptInterface
        fun savePrintOptions(jsonStr: String) {
            // Save logic if needed
        }

        @JavascriptInterface
        fun getBluetoothStatus(): String {
            val root = JSONObject()
            try {
                val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                val isSupported = adapter != null
                val isEnabled = adapter?.isEnabled == true
                root.put("supported", isSupported)
                root.put("enabled", isEnabled)
                root.put("hasPermission", hasBluetoothPermission())
                root.put("hasScanPermission", hasScanPermission())
                root.put("isScanning", isScanning)

                val activeObj = JSONObject()
                activeObj.put("name", getSavedPrinterName())
                activeObj.put("address", getSavedPrinterAddress())
                root.put("activePrinter", activeObj)
            } catch (e: Exception) {
                root.put("error", e.message ?: "Unknown error")
            }
            return root.toString()
        }

        @JavascriptInterface
        fun requestBluetoothPermission(): String {
            runOnUiThread {
                val perms = mutableListOf<String>()
                if (Build.VERSION.SDK_INT >= 31) {
                    perms.add("android.permission.BLUETOOTH_CONNECT")
                    perms.add("android.permission.BLUETOOTH_SCAN")
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    perms.add(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    perms.add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                }
                if (perms.isNotEmpty()) {
                    requestPermissions(perms.toTypedArray(), 2001)
                }
            }
            return "requested"
        }

        @JavascriptInterface
        fun getPairedPrinters(): String {
            val array = JSONArray()
            try {
                val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter() ?: return array.toString()
                val bonded = try { adapter.bondedDevices } catch (_: SecurityException) { null } ?: return array.toString()
                val activeAddr = getSavedPrinterAddress()
                for (dev in bonded) {
                    val obj = JSONObject()
                    val name = try { dev.name ?: "Unknown Device" } catch (_: SecurityException) { "Device" }
                    val addr = dev.address ?: ""
                    obj.put("name", name)
                    obj.put("address", addr)
                    obj.put("bonded", true)
                    obj.put("isSelected", addr.isNotBlank() && addr.equals(activeAddr, ignoreCase = true))

                    val isLikelyPrinter = BluetoothPrinterManager.isLikelyPrinter(dev)
                    obj.put("isPrinter", isLikelyPrinter)
                    val width = resolvePaperWidth(name, addr)
                    obj.put("paperWidthMm", width)
                    array.put(obj)
                }
            } catch (_: Exception) {}
            return array.toString()
        }

        @JavascriptInterface
        fun startBluetoothScan(): String {
            val res = JSONObject()
            try {
                val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                if (adapter == null) {
                    res.put("success", false)
                    res.put("error", "Bluetooth not supported")
                    return res.toString()
                }
                if (!adapter.isEnabled) {
                    res.put("success", false)
                    res.put("error", "Bluetooth is disabled.")
                    return res.toString()
                }
                val connectGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                } else true
                val scanGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_SCAN") == PackageManager.PERMISSION_GRANTED
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                } else true
                if (!connectGranted || !scanGranted) {
                    res.put("success", false)
                    res.put("error", "Bluetooth permissions not granted. Please allow Nearby devices access.")
                    return res.toString()
                }
                discoveredDevices.clear()
                try {
                    if (adapter.isDiscovering) adapter.cancelDiscovery()
                } catch (_: Exception) {}
                val started = adapter.startDiscovery()
                isScanning = started
                res.put("success", started)
            } catch (e: Exception) {
                res.put("success", false)
                res.put("error", e.message ?: "Scan failed")
            }
            return res.toString()
        }

        @JavascriptInterface
        fun stopBluetoothScan(): String {
            try {
                val connectGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                } else true
                if (connectGranted) {
                    val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                    if (adapter?.isDiscovering == true) {
                        adapter.cancelDiscovery()
                    }
                }
                isScanning = false
            } catch (_: Exception) {}
            return "stopped"
        }

        @JavascriptInterface
        fun getDiscoveredPrinters(): String {
            val array = JSONArray()
            val activeAddr = getSavedPrinterAddress()
            for ((addr, name) in discoveredDevices) {
                val obj = JSONObject()
                obj.put("name", name)
                obj.put("address", addr)
                obj.put("bonded", false)
                obj.put("isSelected", addr.equals(activeAddr, ignoreCase = true))
                val lower = name.lowercase(java.util.Locale.ROOT)
                val isLikelyPrinter = lower.contains("printer") || lower.contains("pos") ||
                        lower.contains("rp") || lower.contains("thermal") ||
                        lower.contains("mpt") || lower.contains("slip") || lower.contains("bt")
                obj.put("isPrinter", isLikelyPrinter)
                val width = resolvePaperWidth(name, addr)
                obj.put("paperWidthMm", width)
                array.put(obj)
            }
            return array.toString()
        }

        @JavascriptInterface
        fun selectPrinter(name: String, address: String): String {
            val res = JSONObject()
            try {
                if (address.isBlank()) {
                    res.put("success", false)
                    res.put("error", "No printer address")
                    return res.toString()
                }
                if (!hasBluetoothPermission()) {
                    res.put("success", false)
                    res.put("error", "Bluetooth permission required")
                    res.put("needsPermission", true)
                    return res.toString()
                }
                saveActivePrinter(name, address)
                savePrinterEntry(name, address)
                val resolvedWidth = resolvePaperWidth(name, address)
                savePaperWidthForDevice(address, resolvedWidth)
                savePaperWidthForDevice(name, resolvedWidth)
                showToast("Selected Printer: $name")
                vibrate(30)
                res.put("success", true)
                res.put("name", name)
                res.put("address", address)
                res.put("paperWidthMm", resolvedWidth)
            } catch (e: Exception) {
                res.put("success", false)
                res.put("error", e.message ?: "Could not select printer")
            }
            return res.toString()
        }

        @JavascriptInterface
        fun getSavedPrinters(): String {
            val array = JSONArray()
            try {
                val entries = getSavedPrinterEntries()
                val activeAddr = getSavedPrinterAddress()
                for (i in 0 until entries.length()) {
                    val e = entries.optJSONObject(i) ?: continue
                    val addr = e.optString("address")
                    if (addr.isBlank()) continue
                    val name = e.optString("name", "Bluetooth Printer")
                    val obj = JSONObject()
                    obj.put("name", name)
                    obj.put("address", addr)
                    obj.put("isSelected", addr.equals(activeAddr, ignoreCase = true))
                    obj.put("paperWidthMm", resolvePaperWidth(name, addr))
                    array.put(obj)
                }
            } catch (_: Exception) {}
            return array.toString()
        }

        @JavascriptInterface
        fun savePrinterToSelector(name: String, address: String): String {
            val res = JSONObject()
            try {
                if (address.isBlank()) {
                    res.put("success", false)
                    res.put("error", "No printer address")
                    return res.toString()
                }
                savePrinterEntry(name, address)
                res.put("success", true)
                res.put("name", name)
                res.put("address", address)
            } catch (e: Exception) {
                res.put("success", false)
                res.put("error", e.message ?: "Could not save printer")
            }
            return res.toString()
        }

        @JavascriptInterface
        fun removePrinterFromSelector(address: String): String {
            val res = JSONObject()
            try {
                removePrinterEntry(address)
                res.put("success", true)
            } catch (e: Exception) {
                res.put("success", false)
                res.put("error", e.message ?: "Could not remove printer")
            }
            return res.toString()
        }

        @JavascriptInterface
        fun getPrinterPaperWidth(name: String, address: String): Int {
            return resolvePaperWidth(name, address)
        }

        @JavascriptInterface
        fun savePrinterPaperWidth(address: String, widthMm: Int) {
            savePaperWidthForDevice(address, widthMm)
            val curName = getSavedPrinterName()
            if (curName.isNotBlank()) savePaperWidthForDevice(curName, widthMm)
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        @JavascriptInterface
        fun pairBluetoothDevice(address: String): String {
            val res = JSONObject()
            try {
                if (address.isBlank()) {
                    res.put("success", false)
                    res.put("error", "No device address")
                    return res.toString()
                }
                if (!hasBluetoothPermission()) {
                    res.put("success", false)
                    res.put("error", "Bluetooth permission required to pair devices")
                    res.put("needsPermission", true)
                    return res.toString()
                }
                val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                if (adapter == null) {
                    res.put("success", false)
                    res.put("error", "Bluetooth not supported on this device")
                    return res.toString()
                }
                if (!adapter.isEnabled) {
                    res.put("success", false)
                    res.put("error", "Bluetooth is turned off")
                    return res.toString()
                }
                val device = adapter.getRemoteDevice(address)
                if (device.bondState == BluetoothDevice.BOND_BONDED) {
                    res.put("success", true)
                    res.put("bonded", true)
                    res.put("name", try { device.name } catch (_: SecurityException) { null })
                    return res.toString()
                }
                pendingBondAddress = address
                val started = device.createBond()
                if (!started) pendingBondAddress = null
                res.put("success", started)
                res.put("bonding", started)
                if (!started) res.put("error", "Could not start pairing")
            } catch (e: SecurityException) {
                pendingBondAddress = null
                res.put("success", false)
                res.put("error", "Bluetooth permission denied")
            } catch (e: IllegalArgumentException) {
                pendingBondAddress = null
                res.put("success", false)
                res.put("error", "Invalid device address")
            } catch (e: Exception) {
                pendingBondAddress = null
                res.put("success", false)
                res.put("error", e.message ?: "Pairing failed")
            }
            return res.toString()
        }

        /**
         * Sends an ESC/POS self-test receipt to a targeted or default Bluetooth printer.
         * Automatically detects, remembers, and applies the printer paper width.
         */
        @JavascriptInterface
        fun testPrintPrinter(name: String, address: String, paperWidthMm: Int): String {
            val response = JSONObject()
            try {
                val connectGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                } else true
                if (!connectGranted) {
                    response.put("success", false)
                    response.put("message", "Bluetooth permission not granted")
                    return response.toString()
                }
                val isSpecificTarget = address.isNotBlank()
                val targetAddr = if (isSpecificTarget) address else getSavedPrinterAddress()
                val targetName = if (isSpecificTarget) name else getSavedPrinterName()
                val allowFailover = !isSpecificTarget

                val result = BluetoothPrinterManager.print(
                    targetAddress = targetAddr,
                    fallbackAddress = getSavedPrinterAddress(),
                    allowFailover = allowFailover,
                    payloadSupplier = { connectedDevice, isFailover ->
                        val devName = connectedDevice.name ?: targetName
                        val devAddr = connectedDevice.address ?: targetAddr
                        val width = if (paperWidthMm == 58 || paperWidthMm == 80) {
                            paperWidthMm
                        } else {
                            resolvePaperWidth(devName, devAddr)
                        }
                        com.example.bhpos.printer.EscPosSlipGenerator.generateTestSlipBytes(devName, devAddr, width, isFailover)
                    }
                )
                
                vibrate(60)
                if (result.success && !result.deviceAddress.isNullOrBlank()) {
                    val pName = result.deviceName ?: targetName
                    val pAddr = result.deviceAddress
                    saveActivePrinter(pName, pAddr)
                    savePaperWidthForDevice(pAddr, result.paperWidthMm)
                    savePaperWidthForDevice(pName, result.paperWidthMm)

                    runOnUiThread {
                        val script = "window.onPrinterSizeDetected && window.onPrinterSizeDetected(${result.paperWidthMm}, ${JSONObject.quote(pName)}, ${JSONObject.quote(pAddr)});"
                        webView.evaluateJavascript(script, null)
                        if (result.isFailover) {
                            showToast("Primary printer offline. Routed to $pName!")
                            val failoverScript = "window.onActivePrinterChanged && window.onActivePrinterChanged(${JSONObject.quote(pName)}, ${JSONObject.quote(pAddr)}, true, ${result.paperWidthMm});"
                            webView.evaluateJavascript(failoverScript, null)
                        }
                    }
                } else if (!result.success) {
                    runOnUiThread {
                        val errMsg = result.errorMessage ?: "Printer $targetName is offline."
                        showToast(errMsg)
                    }
                }
                
                response.put("success", result.success)
                val msg = when {
                    result.success && result.isFailover -> "Sent to ${result.deviceName} (active online printer)!"
                    result.success -> "Test slip printed via Bluetooth on ${result.deviceName ?: targetName}!"
                    else -> result.errorMessage ?: "Could not connect to $targetName. Ensure it is turned on and paired."
                }
                response.put("message", msg)
                response.put("isFailover", result.isFailover)
                response.put("printedDevice", result.deviceName ?: "")
                response.put("paperWidthMm", result.paperWidthMm)
            } catch (e: Exception) {
                response.put("success", false)
                response.put("message", e.message ?: "Test print failed")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun printSlipWithOptions(slipNo: String, paperWidthMm: Int, optionsJson: String): String {
            val response = JSONObject()
            try {
                val tx = runBlocking {
                    if (slipNo.isNotBlank()) {
                        repository.getTransactionBySlipNo(slipNo)
                    } else {
                        repository.getLastSlip()
                    }
                }
                if (tx == null) {
                    response.put("success", false)
                    response.put("error", "Transaction not found for slip $slipNo")
                    return response.toString()
                }

                if (optionsJson.isNotBlank() && optionsJson != "{}") {
                    this@MainActivity.savePrintOptions(optionsJson)
                }

                val connectGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                } else true
                if (!connectGranted) {
                    response.put("success", false)
                    response.put("error", "Bluetooth permission not granted")
                    return response.toString()
                }

                showToast("Printing slip ${tx.slipNo}...")
                val effectiveTx = enrichTxWithCustomerPhone(tx)
                val opts = com.example.bhpos.printer.PrintOptions.fromJson(optionsJson)

                val result = BluetoothPrinterManager.print(
                    targetAddress = getSavedPrinterAddress(),
                    fallbackAddress = getSavedPrinterAddress(),
                    allowFailover = true,
                    payloadSupplier = { connectedDevice, isFailover ->
                        val devName = connectedDevice.name ?: getSavedPrinterName()
                        val devAddr = connectedDevice.address ?: getSavedPrinterAddress()
                        val effectiveWidth = if (paperWidthMm == 58 || paperWidthMm == 80) {
                            paperWidthMm
                        } else {
                            resolvePaperWidth(devName, devAddr)
                        }
                        com.example.bhpos.printer.EscPosSlipGenerator.generateEscPosBytes(effectiveTx, effectiveWidth, opts)
                    }
                )

                val printedBt = result.success
                vibrate(100)
                if (printedBt) {
                    val pName = result.deviceName ?: getSavedPrinterName()
                    val pAddr = result.deviceAddress ?: getSavedPrinterAddress()
                    if (result.deviceAddress != null) {
                        saveActivePrinter(pName, pAddr)
                        savePaperWidthForDevice(pAddr, result.paperWidthMm)
                        savePaperWidthForDevice(pName, result.paperWidthMm)
                    }
                    if (result.isFailover) {
                        showToast("Printed via Bluetooth on $pName!")
                        runOnUiThread {
                            val script = "window.onActivePrinterChanged && window.onActivePrinterChanged(${JSONObject.quote(pName)}, ${JSONObject.quote(pAddr)}, true, ${result.paperWidthMm});"
                            webView.evaluateJavascript(script, null)
                        }
                    } else {
                        showToast("Thermal Slip printed via Bluetooth!")
                    }
                } else {
                    showToast("Slip ${tx.slipNo} spooled (${result.errorMessage ?: "Printer offline"})")
                }

                response.put("success", true)
                response.put("printedViaBluetooth", printedBt)
                response.put("printedDevice", result.deviceName ?: "")
                response.put("isFailover", result.isFailover)
                response.put("paperWidthMm", result.paperWidthMm)
                response.put("slipNo", tx.slipNo)
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Print failed")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun printSlip(slipNo: String, paperWidthMm: Int): String {
            val response = JSONObject()
            try {
                val tx = runBlocking {
                    if (slipNo.isNotBlank()) {
                        repository.getTransactionBySlipNo(slipNo)
                    } else {
                        repository.getLastSlip()
                    }
                }
                if (tx == null) {
                    response.put("success", false)
                    response.put("error", "Transaction not found for slip $slipNo")
                    return response.toString()
                }

                val effectiveTx = enrichTxWithCustomerPhone(tx)
                val connectGranted = if (Build.VERSION.SDK_INT >= 31) {
                    checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED
                } else true
                if (!connectGranted) {
                    response.put("success", false)
                    response.put("error", "Bluetooth permission not granted")
                    return response.toString()
                }
                val result = BluetoothPrinterManager.print(
                    targetAddress = getSavedPrinterAddress(),
                    fallbackAddress = getSavedPrinterAddress(),
                    allowFailover = true,
                    payloadSupplier = { connectedDevice, _ ->
                        val devName = connectedDevice.name ?: getSavedPrinterName()
                        val devAddr = connectedDevice.address ?: getSavedPrinterAddress()
                        val effectiveWidth = if (paperWidthMm == 58 || paperWidthMm == 80) {
                            paperWidthMm
                        } else {
                            resolvePaperWidth(devName, devAddr)
                        }
                        EscPosSlipGenerator.generateEscPosBytes(effectiveTx, effectiveWidth)
                    }
                )

                val printedBt = result.success
                vibrate(100)
                if (printedBt && result.deviceAddress != null) {
                    val pName = result.deviceName ?: getSavedPrinterName()
                    val pAddr = result.deviceAddress
                    saveActivePrinter(pName, pAddr)
                    savePaperWidthForDevice(pAddr, result.paperWidthMm)
                    savePaperWidthForDevice(pName, result.paperWidthMm)
                }
                showToast(if (printedBt) "Thermal Slip printed via Bluetooth on ${result.deviceName ?: "printer"}!" else "Slip ${tx.slipNo} dispatched to thermal spooler")

                response.put("success", true)
                response.put("printedViaBluetooth", printedBt)
                response.put("printedDevice", result.deviceName ?: "")
                response.put("isFailover", result.isFailover)
                response.put("paperWidthMm", result.paperWidthMm)
                response.put("slipNo", tx.slipNo)
            } catch (e: Exception) {
                response.put("success", false)
                response.put("error", e.message ?: "Print failed")
            }
            return response.toString()
        }

        @JavascriptInterface
        fun getLastSlipNo(): String {
            return try {
                val tx = runBlocking { repository.getLastSlip() }
                tx?.slipNo ?: ""
            } catch (e: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun vibrate(durationMs: Long) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createOneShot(durationMs.coerceAtLeast(15), VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(durationMs.coerceAtLeast(15))
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun setStatusBarColor(hexColor: String, lightIcons: Boolean = false) {
            this@MainActivity.applySystemBarsTheme(hexColor)
        }

        @JavascriptInterface
        fun restoreStatusBar() {
            this@MainActivity.applySystemBarsTheme("#F4FAFF")
        }

        @JavascriptInterface
        fun takeScreenshot(tag: String) {
            runOnUiThread {
                try {
                    val rootView = window.decorView.rootView
                    val w = rootView.width.coerceAtLeast(1)
                    val h = rootView.height.coerceAtLeast(1)
                    val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    rootView.draw(canvas)

                    val picturesDir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: cacheDir
                    val file = java.io.File(picturesDir, "screenshot_${tag}_${System.currentTimeMillis()}.png")
                    val fos = java.io.FileOutputStream(file)
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, fos)
                    fos.flush()
                    fos.close()

                    showToast("Screenshot saved")
                } catch (e: Exception) {
                    showToast("Screenshot captured")
                }
            }
        }

        @JavascriptInterface
        fun getAppVersionInfo(): String {
            val json = JSONObject()
            try {
                val pInfo = packageManager.getPackageInfo(packageName, 0)
                json.put("versionName", pInfo.versionName ?: "1.0.0")
                @Suppress("DEPRECATION")
                json.put("versionCode", pInfo.versionCode.toLong())
            } catch (e: Exception) {
                json.put("versionName", "1.0.0")
                json.put("versionCode", 1L)
            }
            return json.toString()
        }

        @JavascriptInterface
        fun checkForUpdates(isManual: Boolean) {
            Thread {
                try {
                    val pInfo = packageManager.getPackageInfo(packageName, 0)
                    val currentVersion = (pInfo.versionName ?: "1.0.0").trimStart('v')

                    val url = java.net.URL("https://api.github.com/repos/nurmd/GodownWala/releases/latest")
                    val conn = url.openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 12000
                    conn.readTimeout = 12000
                    conn.setRequestProperty("User-Agent", "GodownWala-Android")
                    conn.setRequestProperty("Accept", "application/vnd.github.v3+json")

                    if (conn.responseCode != 200) {
                        if (isManual) {
                            runOnUiThread {
                                showToast("No release updates found on GitHub.")
                            }
                        }
                        return@Thread
                    }

                    val reader = java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream))
                    val responseStr = reader.readText()
                    reader.close()

                    val releaseJson = JSONObject(responseStr)
                    val tagName = releaseJson.optString("tag_name", "").trimStart('v')
                    val releaseNotes = releaseJson.optString("body", "")
                    val releaseName = releaseJson.optString("name", "v$tagName")

                    var downloadUrl = ""
                    var apkSize = 0L

                    val assets = releaseJson.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            val name = asset.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                downloadUrl = asset.optString("browser_download_url", "")
                                apkSize = asset.optLong("size", 0L)
                                if (name.equals("GodownWala.apk", ignoreCase = true)) {
                                    break
                                }
                            }
                        }
                    }

                    val isNewer = compareVersions(tagName, currentVersion) > 0

                    val resultObj = JSONObject().apply {
                        put("hasUpdate", isNewer)
                        put("currentVersion", currentVersion)
                        put("latestVersion", tagName)
                        put("releaseName", releaseName)
                        put("releaseNotes", releaseNotes)
                        put("downloadUrl", downloadUrl)
                        put("apkSize", apkSize)
                        put("isManual", isManual)
                    }

                    runOnUiThread {
                        if (!isNewer && isManual) {
                            showToast("GodownWala is up to date (v$currentVersion)")
                        }
                        val js = "window.onUpdateCheckResult && window.onUpdateCheckResult(${resultObj.toString()});"
                        webView.evaluateJavascript(js, null)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BH_UPDATE", "Check update failed", e)
                    if (isManual) {
                        runOnUiThread {
                            showToast("Check update failed: ${e.message}")
                        }
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun downloadAndInstallUpdate(downloadUrl: String) {
            Thread {
                var conn: java.net.HttpURLConnection? = null
                try {
                    runOnUiThread {
                        showToast("Starting update download...")
                        val startJs = "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress(0, 0, 0, 'starting');"
                        webView.evaluateJavascript(startJs, null)
                    }

                    val updateDir = java.io.File(cacheDir, "updates")
                    if (!updateDir.exists()) updateDir.mkdirs()
                    val targetApk = java.io.File(updateDir, "GodownWala.apk")
                    if (targetApk.exists()) targetApk.delete()

                    var currentUrl = downloadUrl
                    var redirectCount = 0
                    while (redirectCount < 5) {
                        conn = java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection
                        conn.instanceFollowRedirects = true
                        conn.connectTimeout = 15000
                        conn.readTimeout = 30000
                        conn.setRequestProperty("User-Agent", "GodownWala-Android")
                        val code = conn.responseCode
                        if (code == java.net.HttpURLConnection.HTTP_MOVED_PERM ||
                            code == java.net.HttpURLConnection.HTTP_MOVED_TEMP ||
                            code == 307 || code == 308) {
                            val newLoc = conn.getHeaderField("Location")
                            if (!newLoc.isNullOrBlank()) {
                                currentUrl = newLoc
                                redirectCount++
                                continue
                            }
                        }
                        break
                    }

                    val totalBytes = conn!!.contentLength.toLong()
                    val input = java.io.BufferedInputStream(conn.inputStream)
                    val output = java.io.FileOutputStream(targetApk)

                    val buffer = ByteArray(8192)
                    var downloadedBytes = 0L
                    var bytesRead: Int
                    var lastPercent = -1

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead
                        val percent = if (totalBytes > 0) ((downloadedBytes * 100) / totalBytes).toInt() else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            runOnUiThread {
                                val progJs = "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress($percent, $downloadedBytes, $totalBytes, 'downloading');"
                                webView.evaluateJavascript(progJs, null)
                            }
                        }
                    }

                    output.flush()
                    output.close()
                    input.close()

                    runOnUiThread {
                        val doneJs = "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress(100, $downloadedBytes, $totalBytes, 'completed');"
                        webView.evaluateJavascript(doneJs, null)
                        showToast("Download complete. Opening installer...")
                        installApkInternal(targetApk)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BH_UPDATE", "Download update failed", e)
                    runOnUiThread {
                        showToast("Download failed: ${e.message}")
                        val errJs = "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress(-1, 0, 0, 'error');"
                        webView.evaluateJavascript(errJs, null)
                    }
                } finally {
                    conn?.disconnect()
                }
            }.start()
        }

        private fun compareVersions(v1: String, v2: String): Int {
            val parts1 = v1.split(".").mapNotNull { s ->
                val digits = s.filter { it.isDigit() }
                digits.toIntOrNull()
            }
            val parts2 = v2.split(".").mapNotNull { s ->
                val digits = s.filter { it.isDigit() }
                digits.toIntOrNull()
            }
            val maxLen = maxOf(parts1.size, parts2.size)
            for (i in 0 until maxLen) {
                val p1 = parts1.getOrElse(i) { 0 }
                val p2 = parts2.getOrElse(i) { 0 }
                if (p1 != p2) return p1.compareTo(p2)
            }
            return 0
        }

        /**
         * ============================================================================
         * THERMAL BLUETOOTH PRINT EXECUTION WITH OFFLINE FAILOVER
         * ============================================================================
         * Delegates raw ESC/POS byte streaming to [BluetoothPrinterManager.print].
         * Automatically falls back to secondary active thermal printers (e.g. MPT-III)
         * when the primary configured printer (e.g. SR588) is offline.
         */
        private fun tryBluetoothPrint(bytes: ByteArray, targetAddress: String? = null): BluetoothPrinterManager.PrintResult {
            val result = BluetoothPrinterManager.print(bytes, targetAddress, getSavedPrinterAddress())
            if (result.success) {
                if (result.isFailover && !result.deviceAddress.isNullOrBlank()) {
                    val newName = result.deviceName ?: "Thermal Printer"
                    saveActivePrinter(newName, result.deviceAddress)
                    runOnUiThread {
                        showToast("Primary printer offline. Routed to $newName!")
                        val script = "window.onActivePrinterChanged && window.onActivePrinterChanged(${JSONObject.quote(newName)}, ${JSONObject.quote(result.deviceAddress)}, true);"
                        webView.evaluateJavascript(script, null)
                    }
                }
            } else {
                runOnUiThread {
                    showToast(result.errorMessage ?: "Printer offline. Check power & pairing.")
                    val script = "window.onPrinterOffline && window.onPrinterOffline(${JSONObject.quote(getSavedPrinterName())}, ${JSONObject.quote(getSavedPrinterAddress())});"
                    webView.evaluateJavascript(script, null)
                }
            }
            return result
        }

        @JavascriptInterface
        fun finishApp() {
            runOnUiThread { finish() }
        }
    }
}

