package com.wbs.dic

import android.content.Context
import android.util.AttributeSet
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 词条详情视图：单词 / 音标 / 释义（词性着色）/ 英英释义 / 词形变化 / 标签。
 * 纯 framework 控件实现。
 */
class WordDetailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    var onSpeak: ((String) -> Unit)? = null
    var onSaveToggle: ((String, Boolean) -> Unit)? = null

    private val wordView: TextView
    private val phoneticView: TextView
    private val actionBar: View
    private val saveBtn: TextView
    private val body: LinearLayout
    private val emptyView: TextView

    private var currentWord: String? = null
    private var saved = false

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_word_detail, this, true)
        wordView = findViewById(R.id.detail_word)
        phoneticView = findViewById(R.id.detail_phonetic)
        actionBar = findViewById(R.id.detail_actions)
        saveBtn = findViewById(R.id.btn_save)
        body = findViewById(R.id.detail_body)
        emptyView = findViewById(R.id.detail_empty)

        findViewById<View>(R.id.btn_speak).setOnClickListener {
            currentWord?.let { w -> onSpeak?.invoke(w) }
        }
        saveBtn.setOnClickListener {
            val w = currentWord ?: return@setOnClickListener
            saved = !saved
            onSaveToggle?.invoke(w, saved)
            renderSaveButton()
        }
        showHint(context.getString(R.string.hint_initial))
    }

    fun showError(msg: String) {
        emptyView.visibility = VISIBLE
        emptyView.text = msg
        wordView.visibility = GONE
        phoneticView.visibility = GONE
        actionBar.visibility = GONE
        body.removeAllViews()
        currentWord = null
    }

    private fun showHint(msg: String) {
        emptyView.visibility = VISIBLE
        emptyView.text = msg
        wordView.visibility = GONE
        phoneticView.visibility = GONE
        actionBar.visibility = GONE
        body.removeAllViews()
        currentWord = null
    }

    fun showNotFound(word: String) {
        showHint(context.getString(R.string.not_found, word))
    }

    /** 加载中提示（词库解压/打开期间）。 */
    fun showLoading(msg: String) = showHint(msg)

    /** 回到初始引导态（不残留加载提示）。 */
    fun showInitialHint() = showHint(context.getString(R.string.hint_initial))

    fun bind(entries: List<DictPack.Entry>, isSaved: Boolean) {
        val main = entries.first()
        currentWord = main.word
        saved = isSaved

        emptyView.visibility = GONE
        wordView.visibility = VISIBLE
        phoneticView.visibility = VISIBLE
        actionBar.visibility = VISIBLE
        renderSaveButton()

        wordView.text = main.word
        phoneticView.text = main.phonetic?.let { "/$it/" } ?: ""

        body.removeAllViews()

        if (entries.size > 1) {
            body.addView(newSectionTitle(context.getString(R.string.other_matches)))
            for (e in entries.drop(1)) {
                val first = (e.translation ?: e.definition ?: "").lineSequence().firstOrNull() ?: ""
                body.addView(newText(e.word + "  " + first, small = true))
            }
        }

        main.translation?.let {
            body.addView(newSectionTitle(context.getString(R.string.section_cn)))
            body.addView(newDefinition(it))
        }
        main.definition?.let {
            body.addView(newSectionTitle(context.getString(R.string.section_en)))
            body.addView(newDefinition(it))
        }
        main.exchange?.let {
            val ex = formatExchange(it)
            if (ex.isNotEmpty()) {
                body.addView(newSectionTitle(context.getString(R.string.section_exchange)))
                body.addView(newText(ex, small = false))
            }
        }
        val tags = buildTags(main)
        if (tags.isNotEmpty()) {
            body.addView(newSectionTitle(context.getString(R.string.section_tags)))
            body.addView(newText(tags, small = true))
        }
    }

    private fun renderSaveButton() {
        saveBtn.text = context.getString(if (saved) R.string.saved else R.string.save)
        saveBtn.setTextColor(resources.getColor(
            if (saved) R.color.accent else R.color.text_secondary))
    }

    private fun buildTags(e: DictPack.Entry): String {
        val parts = ArrayList<String>()
        if (e.oxford == 1) parts.add("牛津3000")
        e.tag?.takeIf { it.isNotBlank() }?.let { parts.add(it.replace(' ', '/')) }
        if (e.collins in 1..5) parts.add("柯林斯" + "★".repeat(e.collins))
        if (e.frq > 0) parts.add("COCA #${e.frq}")
        if (e.bnc > 0) parts.add("BNC #${e.bnc}")
        return parts.joinToString("   ")
    }

    /** 释义按行展示，行首词性（n./vt./adj.…）着色。 */
    private fun newDefinition(text: String): View {
        val sb = SpannableStringBuilder()
        val posColor = resources.getColor(R.color.pos_color)
        var first = true
        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (!first) sb.append('\n')
            first = false
            val m = Regex("^((?:[a-z]+\\.)+)\\s*(.*)$").find(line)
            if (m != null) {
                val start = sb.length
                sb.append(m.groupValues[1])
                sb.setSpan(ForegroundColorSpan(posColor), start, sb.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(" ")
                sb.append(m.groupValues[2])
            } else {
                sb.append(line)
            }
        }
        return newText(sb, small = false)
    }

    private fun formatExchange(ex: String): String {
        val labels = mapOf(
            "p" to "过去式", "d" to "过去分词", "i" to "现在分词",
            "3" to "三单", "s" to "复数", "0" to "原形",
            "1" to "原级", "2" to "比较级", "r" to "比较级"
        )
        val out = ArrayList<String>()
        for (seg in ex.split('/')) {
            val k = seg.substringBefore(':', "")
            val v = seg.substringAfter(':', "")
            if (v.isEmpty()) continue
            val label = labels[k] ?: continue
            out.add("$label: $v")
        }
        return out.joinToString("   ")
    }

    private fun newSectionTitle(text: String): TextView {
        val tv = TextView(context)
        tv.text = text
        tv.textSize = 12f
        tv.setTextColor(resources.getColor(R.color.text_secondary))
        tv.setPadding(0, dp(14), 0, dp(4))
        return tv
    }

    private fun newText(value: CharSequence, small: Boolean): TextView {
        val tv = TextView(context)
        tv.text = value
        tv.textSize = if (small) 13f else 15f
        tv.setTextColor(resources.getColor(R.color.text_primary))
        tv.setLineSpacing(0f, 1.35f)
        return tv
    }

    private fun dp(v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()
}
