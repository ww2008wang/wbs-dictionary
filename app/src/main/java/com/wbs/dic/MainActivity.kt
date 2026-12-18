package com.wbs.dic

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 主界面：搜索框 + 查词/生词本/历史/日志 四个标签页 + 建议列表 + 词条详情。
 *
 * 要点：
 *  - 所有数据库访问都在后台线程，结果按序号回投 UI，避免打字卡顿；
 *  - 加载失败自动切到「日志」页，用户能直接看到失败原因；
 *  - 前台日志由 [Diag] 保存，任何状态下都可查看。
 */
class MainActivity : Activity() {

    private lateinit var input: EditText
    private lateinit var list: ListView
    private lateinit var listDivider: View
    private lateinit var detail: WordDetailView
    private lateinit var adapter: SuggestAdapter
    private lateinit var title: TextView
    private lateinit var contentMain: LinearLayout
    private lateinit var logPanel: ScrollView
    private lateinit var logText: TextView

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dict-worker").apply { isDaemon = true }
    }
    private val seq = AtomicInteger(0)
    private val lookupSeq = AtomicInteger(0)

    private var searchTask: Runnable? = null
    private var tts: TextToSpeech? = null
    private var tab = TAB_SEARCH
    private var dictReady = false
    private var pendingWord: String? = null
    private var destroyed = false

    /** 左侧列表当前是否展开。查词页选中词条后收起，让释义占满整屏。 */
    private var listShown = true

    private val logListener: () -> Unit = {
        ui.post { if (!destroyed && tab == TAB_LOG) refreshLog() }
    }

    private val titles = arrayOf("查词", "生词本", "历史", "日志")
    private val tabIds = intArrayOf(R.id.tab_search, R.id.tab_saved, R.id.tab_history, R.id.tab_log)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        input = findViewById(R.id.search_input)
        list = findViewById(R.id.suggest_list)
        listDivider = findViewById(R.id.list_divider)
        detail = findViewById(R.id.word_detail)
        title = findViewById(R.id.tab_title)
        contentMain = findViewById(R.id.content_main)
        logPanel = findViewById(R.id.log_panel)
        logText = findViewById(R.id.log_text)

        adapter = SuggestAdapter(this)
        list.adapter = adapter
        list.setOnItemClickListener(AdapterView.OnItemClickListener { _, _, pos, _ ->
            adapter.getItem(pos)?.let { onWordChosen(it.word) }
        })

        Diag.addListener(logListener)
        logStartup()
        setupInput()
        setupTabs()
        setupDetail()
        initTts()

        tab = TAB_SEARCH
        paintTabs()
        applyTabVisibility()
        showHotWords()

        startLoad()
        handleIntent(intent)
    }

    // ---------------------------------------------------------------- 启动日志

    private fun logStartup() {
        val pkg = packageName
        var ver = "?"
        var code = 0L
        runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(pkg, 0)
            ver = info.versionName ?: "?"
            code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        }
        Diag.log("启动 wbs dic v$ver ($code)")
        Diag.log("包名 $pkg")
        runCatching { Diag.log("APK ${applicationInfo.sourceDir}") }
        Diag.log("词库文件 assets/dict.bin")
    }

    // ---------------------------------------------------------------- 初始化

    private fun setupInput() {
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (tab != TAB_SEARCH) return
                setListShown(true)
                scheduleSearch(s?.toString().orEmpty())
            }
        })
        // 点搜索框 / 输入框获得焦点 = 又要找词，左侧列表自动展开
        input.setOnClickListener {
            if (tab == TAB_SEARCH) {
                setListShown(true)
                showKeyboard()
            }
        }
        input.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && tab == TAB_SEARCH) setListShown(true)
        }
        input.setOnEditorActionListener { _, actionId, key ->
            val submit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (key != null && key.keyCode == KeyEvent.KEYCODE_ENTER && key.action == KeyEvent.ACTION_DOWN)
            if (!submit) return@setOnEditorActionListener false
            val q = input.text?.toString()?.trim().orEmpty()
            if (q.isNotEmpty()) onWordChosen(firstWord(q))
            true
        }
    }

    private fun setupTabs() {
        for (i in tabIds.indices) findViewById<View>(tabIds[i]).setOnClickListener { selectTab(i) }
    }

    private fun setupDetail() {
        detail.onSpeak = { w -> speak(w) }
        detail.onSaveToggle = { w, save ->
            pool.execute {
                val db = UserDb.get(applicationContext)
                if (save) db.addWord(w) else db.removeWord(w)
                Diag.log(if (save) "已收藏 $w" else "已取消收藏 $w")
                ui.post { if (!destroyed && tab != TAB_SEARCH) refreshPlain() }
            }
        }
    }

    private fun initTts() {
        tts = try {
            TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    runCatching { tts?.language = Locale.US }
                    Diag.log("TTS 就绪")
                } else {
                    Diag.log("TTS 初始化失败 status=$status")
                }
            }
        } catch (t: Throwable) {
            Diag.log("TTS 创建异常 ${t.javaClass.simpleName}")
            null
        }
    }

    // -------------------------------------------------------------- 词库加载

    private fun startLoad() {
        if (DictPack.isReady()) {
            dictReady = true
            onDictReady()
            return
        }
        detail.showLoading("正在加载词库…")

        Thread({
            val t0 = System.nanoTime()
            val ok = DictPack.open(applicationContext)
            val ms = (System.nanoTime() - t0) / 1_000_000
            Diag.log("词库加载${if (ok) "成功" else "失败"} ${ms}ms 来源=${DictPack.sourceInfo()}")
            if (!ok) Diag.log("失败原因: " + (DictPack.lastError() ?: "未知"))
            ui.post {
                if (destroyed) return@post
                dictReady = ok
                onDictReady()
            }
        }, "dict-loader").start()
    }

    private fun onDictReady() {
        if (!dictReady) {
            detail.showError(DictPack.lastError() ?: "词库加载失败，请查看日志")
            selectTab(TAB_LOG)
            return
        }
        val pending = pendingWord
        pendingWord = null
        if (pending != null) {
            onWordChosen(pending)
        } else {
            val q = input.text?.toString()?.trim().orEmpty()
            if (q.isNotEmpty()) onWordChosen(firstWord(q)) else detail.showInitialHint()
        }
        if (tab == TAB_SEARCH) scheduleSearch(input.text?.toString().orEmpty()) else refreshPlain()
    }

    // ------------------------------------------------------------ 外部 Intent

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val raw: String? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { d ->
                runCatching { Uri.decode(d.schemeSpecificPart ?: "") }.getOrNull()
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        }
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return
        val word = firstWord(text)
        if (word.isEmpty()) return
        Diag.log("外部查词: $word（来自 ${intent.action}）")
        input.setText(word)
        input.setSelection(input.text?.length ?: 0)
        selectTab(TAB_SEARCH)
        if (dictReady) onWordChosen(word) else pendingWord = word
    }

    // ---------------------------------------------------------------- 标签页

    private fun selectTab(i: Int) {
        tab = i.coerceIn(0, TAB_LOG)
        paintTabs()
        applyTabVisibility()
        // 生词本 / 历史 / 日志里列表就是内容本身，一定要展开；回到查词页也展开
        setListShown(true)
        when (tab) {
            TAB_SEARCH -> scheduleSearch(input.text?.toString().orEmpty())
            TAB_LOG -> refreshLog()
            else -> refreshPlain()
        }
    }

    private fun applyTabVisibility() {
        val log = tab == TAB_LOG
        contentMain.visibility = if (log) View.GONE else View.VISIBLE
        logPanel.visibility = if (log) View.VISIBLE else View.GONE
        input.visibility = if (log) View.GONE else View.VISIBLE
    }

    private fun paintTabs() {
        title.text = titles[tab]
        val active = getColorCompat(R.color.tab_active)
        val inactive = getColorCompat(R.color.tab_inactive)
        for (k in tabIds.indices) {
            findViewById<TextView>(tabIds[k]).setTextColor(if (k == tab) active else inactive)
        }
    }

    private fun refreshLog() {
        val text = Diag.snapshot().joinToString("\n")
        logText.text = if (text.isEmpty()) "（暂无日志）" else text
        logPanel.post { logPanel.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------------------------------------------------------------- 列表

    private fun showHotWords() {
        adapter.submit(HotWords.list().map { SuggestItem(it, null) }, null)
    }

    private fun refreshPlain() {
        pool.execute {
            val db = UserDb.get(applicationContext)
            val words = when (tab) {
                TAB_SAVED -> db.savedWords()
                else -> db.history()
            }
            ui.post {
                if (destroyed) return@post
                adapter.submit(words.map { SuggestItem(it, null) }, null)
            }
        }
    }

    private fun scheduleSearch(raw: String) {
        searchTask?.let { ui.removeCallbacks(it) }
        if (!dictReady) {
            if (raw.trim().isEmpty()) showHotWords()
            return
        }
        val t = Runnable { launchSearch(raw) }
        searchTask = t
        ui.postDelayed(t, 150)
    }

    private fun launchSearch(raw: String) {
        if (!dictReady || tab != TAB_SEARCH || destroyed) return
        val query = raw.trim()
        if (query.isEmpty()) {
            showHotWords()
            return
        }
        val my = seq.incrementAndGet()
        pool.execute {
            val items = buildSuggestions(query)
            if (my == seq.get()) {
                ui.post {
                    if (!destroyed && my == seq.get() && tab == TAB_SEARCH) {
                        adapter.submit(items, query)
                    }
                }
            }
        }
    }

    private fun buildSuggestions(query: String): List<SuggestItem> {
        val prefixWords = DictPack.prefix(query, 80)
        val items = ArrayList<SuggestItem>(prefixWords.size + 40)
        val seen = HashSet<String>(prefixWords.size * 2)
        for (w in prefixWords) {
            if (seen.add(w.lowercase(Locale.US))) items.add(SuggestItem(w, null))
        }
        if (items.size < 40) {
            for (e in DictPack.contains(query, 40 - items.size)) {
                if (seen.add(e.word.lowercase(Locale.US))) items.add(SuggestItem(e.word, e.translation))
            }
        }
        return items
    }

    // ---------------------------------------------------------------- 查词

    private fun onWordChosen(word: String) {
        if (word.isBlank()) return
        if (tab == TAB_SEARCH) {
            // 查词后左列自动收起，让释义占满整屏；点搜索框 / 切标签会重新展开
            setListShown(false)
            hideKeyboard()
        }
        if (!dictReady) {
            pendingWord = word
            detail.showLoading("正在加载词库…")
            return
        }
        val my = lookupSeq.incrementAndGet()
        pool.execute {
            val t0 = System.nanoTime()
            val entries = DictPack.lookupWithLemma(word)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val saved = if (entries.isEmpty()) false else UserDb.get(applicationContext).isSaved(entries.first().word)
            if (entries.isEmpty()) {
                Diag.log("查词 $word: 未找到（${ms}ms）")
            } else {
                Diag.log("查词 $word: ${entries.size} 条，首条 ${entries.first().word}（${ms}ms）")
                UserDb.get(applicationContext).recordHistory(word)
            }
            ui.post {
                if (destroyed || my != lookupSeq.get()) return@post
                if (entries.isEmpty()) {
                    detail.showNotFound(word)
                } else {
                    detail.bind(entries, saved)
                }
                list.smoothScrollToPosition(0)
            }
        }
    }

    private fun speak(word: String) {
        runCatching { tts?.speak(word, TextToSpeech.QUEUE_FLUSH, null, "w_$word") }
            .onFailure { Diag.log("朗读失败: ${it.javaClass.simpleName}") }
    }

    // ------------------------------------------------------------ 左列展开 / 收起

    /**
     * 展开或收起左侧单词列表。收起时列表和分隔线一起隐藏，右侧释义自动铺满整屏。
     * 用 [TransitionManager] 给宽度变化一个很短的过渡，不然整块会硬跳。
     */
    private fun setListShown(show: Boolean) {
        if (listShown == show) return
        listShown = show
        val target = if (show) View.VISIBLE else View.GONE
        if (contentMain.visibility != View.VISIBLE) {
            // 日志页里内容区是隐藏的，直接改状态，不跑动画
            list.visibility = target
            listDivider.visibility = target
            return
        }
        val transition = AutoTransition()
        transition.duration = 160
        TransitionManager.beginDelayedTransition(contentMain, transition)
        list.visibility = target
        listDivider.visibility = target
    }

    private fun hideKeyboard() {
        runCatching {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(input.windowToken, 0)
        }
    }

    private fun showKeyboard() {
        runCatching {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun firstWord(s: String): String =
        s.split(Regex("[^A-Za-z'\\-]+")).firstOrNull { it.isNotEmpty() } ?: ""

    @Suppress("DEPRECATION")
    private fun getColorCompat(id: Int): Int = resources.getColor(id)

    override fun onDestroy() {
        destroyed = true
        Diag.removeListener(logListener)
        searchTask?.let { ui.removeCallbacks(it) }
        searchTask = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        super.onDestroy()
    }

    companion object {
        const val TAB_SEARCH = 0
        const val TAB_SAVED = 1
        const val TAB_HISTORY = 2
        const val TAB_LOG = 3
    }
}
