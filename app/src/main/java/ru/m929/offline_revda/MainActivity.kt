package ru.m929.offline_revda

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.io.IOException
import java.util.ArrayDeque

class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private val historyStack = ArrayDeque<String>()
    private var currentFile: String? = null
    private var isNight = false
    private var isRendered = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        restoreNavigationState(savedInstanceState)

        isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        setupSystemBars(findViewById(R.id.root))

        webView = findViewById(R.id.webView)
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.page_bg))
        webView.settings.apply {
            javaScriptEnabled = true // необходимо для локального Markdown-рендерера
            // Доступ к локальным статьям выполняется через assets из самого приложения.
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // Переход по якорю также вызывает onPageFinished; повторный рендер сбросил бы прокрутку.
                if (isRendered) return
                isRendered = true
                val file = currentFile ?: START.also { currentFile = it }
                render(file)
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                handleUrl(url)

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = handleUrl(request?.url?.toString())
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (historyStack.isEmpty()) {
                    finish()
                    return
                }

                val previous = historyStack.pop()
                currentFile = previous
                render(previous)
            }
        })

        // Передаём тему через hash: prefers-color-scheme отсутствует в части старых WebView.
        webView.loadUrl(TEMPLATE_URL + if (isNight) "#dark" else "#light")
    }

    private fun restoreNavigationState(state: Bundle?) {
        if (state == null) return

        val savedCurrent = state.getString(KEY_CURRENT)
        if (savedCurrent != null && isValidArticleName(savedCurrent) && articleExists(savedCurrent)) {
            currentFile = savedCurrent
        }

        val savedHistory = state.getStringArrayList(KEY_HISTORY) ?: return
        // Сохраняем исходный порядок: от вершины стека к его основанию.
        for (i in savedHistory.indices.reversed()) {
            val filename = savedHistory[i]
            if (isValidArticleName(filename) && articleExists(filename) && filename != currentFile) {
                historyStack.push(filename)
                if (historyStack.size >= MAX_HISTORY_ENTRIES) break
            }
        }
    }

    /**
     * На Android 15 (targetSdk 35+) окно работает edge-to-edge,
     * поэтому системные отступы задаются корневому View вручную.
     */
    @Suppress("DEPRECATION")
    private fun setupSystemBars(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight

        // Светлые значки навигационной панели доступны начиная с Android 8.0.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.navigationBarColor = Color.TRANSPARENT
            controller.isAppearanceLightNavigationBars = !isNight
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CURRENT, currentFile)
        // ArrayDeque итерируется от вершины стека к основанию.
        outState.putStringArrayList(KEY_HISTORY, ArrayList(historyStack))
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun handleUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return true

        val uri = Uri.parse(url)
        return when (uri.scheme?.lowercase()) {
            "mailto" -> {
                openExternal(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SENDTO, uri),
                        getString(R.string.send_email)
                    ),
                    R.string.no_mail_client
                )
                true
            }

            "http", "https", "tel", "sms", "geo" -> {
                openExternal(Intent(Intent.ACTION_VIEW, uri), R.string.cannot_open_link)
                true
            }

            "file" -> {
                val filename = uri.lastPathSegment
                if (filename != null && isValidArticleName(filename)) {
                    openArticle(filename)
                    true
                } else {
                    // Внутренние якоря template.html остаются в WebView.
                    !url.startsWith(TEMPLATE_URL)
                }
            }

            else -> true // Неизвестные схемы, включая intent: и javascript:, запрещены.
        }
    }

    private fun openExternal(intent: Intent, errorRes: Int) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, errorRes, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openArticle(filename: String) {
        if (!isValidArticleName(filename) || filename == currentFile) return

        val markdown = readAsset("articles/$filename")
        if (markdown == null) {
            Toast.makeText(this, R.string.page_not_found, Toast.LENGTH_SHORT).show()
            return
        }

        currentFile?.let { pushHistory(it) }
        currentFile = filename
        show(markdown)
    }

    private fun pushHistory(filename: String) {
        if (!isValidArticleName(filename)) return
        historyStack.push(filename)
        // Ограничиваем историю, чтобы она не росла бесконечно при долгой работе приложения.
        while (historyStack.size > MAX_HISTORY_ENTRIES) historyStack.removeLast()
    }

    private fun render(filename: String) {
        if (!isValidArticleName(filename)) {
            currentFile = START
            show(readAsset("articles/$START") ?: getString(R.string.page_not_found))
            return
        }

        val markdown = readAsset("articles/$filename")
        if (markdown == null) {
            currentFile = START
            show(readAsset("articles/$START") ?: getString(R.string.page_not_found))
        } else {
            show(markdown)
        }
    }

    private fun show(markdown: String) {
        // JSONObject.quote экранирует строку для JS. U+2028/U+2029 дополнительно
        // экранируются для совместимости со старыми версиями Android System WebView.
        val literal = JSONObject.quote(markdown)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        webView.evaluateJavascript("renderMarkdown($literal)", null)
    }

    private fun isValidArticleName(filename: String): Boolean =
        ARTICLE_NAME_REGEX.matches(filename) && !filename.contains("..")

    private fun articleExists(filename: String): Boolean =
        isValidArticleName(filename) && readAsset("articles/$filename") != null

    private fun readAsset(path: String): String? = try {
        assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val TEMPLATE_URL = "file:///android_asset/template.html"
        const val START = "welcome.md"
        const val KEY_CURRENT = "current_file"
        const val KEY_HISTORY = "history_stack"
        const val MAX_HISTORY_ENTRIES = 50
        val ARTICLE_NAME_REGEX = Regex("[A-Za-z0-9_-]+\\.md")
    }
}
