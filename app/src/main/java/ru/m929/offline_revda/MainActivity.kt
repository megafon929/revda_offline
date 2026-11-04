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

        // Восстановление состояния после пересоздания Activity
        savedInstanceState?.let { state ->
            currentFile = state.getString(KEY_CURRENT)
            state.getStringArrayList(KEY_HISTORY)?.let { saved ->
                // сохранили от вершины стека к дну, поэтому кладём в обратном порядке
                // (List.reversed() не используем: с compileSdk 35+ он падает на Android ниже 15)
                for (i in saved.indices.reversed()) historyStack.push(saved[i])
            }
        }

        isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        setupSystemBars(findViewById(R.id.root))

        webView = findViewById(R.id.webView)
        // Фон до загрузки страницы, чтобы не было белой вспышки в тёмной теме
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.page_bg))
        webView.settings.apply {
            javaScriptEnabled = true // нужен для рендеринга markdown
            // file:///android_asset/ доступен и без этих разрешений
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true // приложение полностью офлайн
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // onPageFinished может прийти и при переходе по якорю: повторный рендер сбросил бы прокрутку
                if (isRendered) return
                isRendered = true
                render(currentFile ?: START.also { currentFile = it })
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?) = handleUrl(url)

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) =
                handleUrl(request?.url?.toString())
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (historyStack.isEmpty()) {
                    // Не отключаем callback, иначе после сворачивания история перестанет работать
                    finish()
                } else {
                    val previous = historyStack.pop()
                    currentFile = previous
                    render(previous)
                }
            }
        })

        // Тему передаём в страницу через #dark/#light: prefers-color-scheme не поддерживается старыми WebView
        webView.loadUrl(TEMPLATE_URL + if (isNight) "#dark" else "#light")
    }

    /**
     * Начиная с Android 15 (targetSdk 35+) приложение всегда рисуется от края до края,
     * поэтому отступы под системные панели и вырез экрана задаём сами.
     * На Android 5.x иконки статус-бара нельзя перекрасить, поэтому там оставляем стандартное поведение.
     */
    @Suppress("DEPRECATION")
    private fun setupSystemBars(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        // Светлые значки навигационной панели появились только в Android 8.0: на 6.0–7.x
        // прозрачная панель с белыми значками на светлом фоне была бы нечитаемой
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
        // ArrayDeque итерируется от вершины стека (последний push) к дну
        outState.putStringArrayList(KEY_HISTORY, ArrayList(historyStack))
    }

    override fun onDestroy() {
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    private fun handleUrl(url: String?): Boolean {
        if (url == null) return true
        val uri = Uri.parse(url)
        return when (uri.scheme) {
            "mailto" -> {
                openExternal(
                    Intent.createChooser(Intent(Intent.ACTION_SENDTO, uri), getString(R.string.send_email)),
                    R.string.no_mail_client
                )
                true
            }
            "http", "https", "tel", "sms", "geo" -> {
                openExternal(Intent(Intent.ACTION_VIEW, uri), R.string.cannot_open_link)
                true
            }
            "file" -> {
                // Ссылки на .md (в том числе с #якорем или ?параметрами)
                val name = uri.lastPathSegment
                if (name != null && name.endsWith(".md")) {
                    openArticle(name)
                    true
                } else {
                    // Якорь внутри уже загруженной страницы — пусть обрабатывает WebView
                    !url.startsWith(TEMPLATE_URL)
                }
            }
            else -> true // неизвестные схемы (intent:, javascript: и т.п.) не открываем
        }
    }

    private fun openExternal(intent: Intent, errorRes: Int) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, errorRes, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openArticle(filename: String) {
        if (filename == currentFile) return
        // Несуществующий файл не открываем и в историю не добавляем
        val markdown = readAsset("articles/$filename")
        if (markdown == null) {
            Toast.makeText(this, R.string.page_not_found, Toast.LENGTH_SHORT).show()
            return
        }
        currentFile?.let { historyStack.push(it) }
        currentFile = filename
        show(markdown)
    }

    private fun render(filename: String) =
        show(readAsset("articles/$filename") ?: getString(R.string.page_not_found))

    private fun show(markdown: String) {
        // JSONObject.quote экранирует кавычки и переводы строк, но не U+2028/2029,
        // которые старые WebView (до Chromium 66) считают концом строки в JS-литерале
        val literal = JSONObject.quote(markdown).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        webView.evaluateJavascript("renderMarkdown($literal)", null)
    }

    private fun readAsset(path: String): String? =
        try {
            assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: IOException) {
            null
        }

    private companion object {
        const val TEMPLATE_URL = "file:///android_asset/template.html"
        const val START = "welcome.md"
        const val KEY_CURRENT = "current_file"
        const val KEY_HISTORY = "history_stack"
    }
}
