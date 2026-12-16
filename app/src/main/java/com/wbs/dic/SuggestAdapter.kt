package com.wbs.dic

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spannable
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView

data class SuggestItem(val word: String, val hint: String?)

/** 纯 framework 的列表适配器（不依赖 RecyclerView）。 */
class SuggestAdapter(private val context: Context) : BaseAdapter() {

    private var items: List<SuggestItem> = emptyList()
    private var highlight: String? = null

    fun submit(newItems: List<SuggestItem>, hl: String?) {
        items = newItems
        highlight = hl?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        notifyDataSetChanged()
    }

    override fun getCount() = items.size

    override fun getItem(position: Int): SuggestItem? = items.getOrNull(position)

    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val v = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_suggest, parent, false)
        val item = items[position]
        val word = v.findViewById<TextView>(R.id.item_word)
        val hint = v.findViewById<TextView>(R.id.item_hint)

        val hl = highlight
        if (hl != null && item.word.lowercase().startsWith(hl)) {
            val s = SpannableString(item.word)
            s.setSpan(StyleSpan(Typeface.BOLD), 0, hl.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            word.text = s
        } else {
            word.text = item.word
        }

        val h = item.hint?.lineSequence()?.firstOrNull()?.trim()?.take(46)
        if (h.isNullOrEmpty()) {
            hint.visibility = View.GONE
        } else {
            hint.visibility = View.VISIBLE
            hint.text = h
        }
        return v
    }
}
