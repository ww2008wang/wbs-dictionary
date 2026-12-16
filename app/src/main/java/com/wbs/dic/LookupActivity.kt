package com.wbs.dic

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.net.URLDecoder

/**
 * 系统「处理文本 / 分享」入口（重写版）。
 *
 * 旧实现发出 `ACTION_VIEW + dict://word`，但 manifest 里没有任何对应的 VIEW 过滤器，
 * 选词查询和分享查询都会静默失败。现在改为直接把文本作为 extra 交给 MainActivity，
 * 由 MainActivity.handleIntent 统一提取第一个单词并查询。
 */
class LookupActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val it0 = intent
        val raw: String? = when (it0?.action) {
            Intent.ACTION_PROCESS_TEXT -> it0.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> it0.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> it0.data?.let { d ->
                try {
                    URLDecoder.decode(d.schemeSpecificPart ?: "", "UTF-8")
                } catch (_: Throwable) {
                    null
                }
            }
            else -> null
        }
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) {
            finish()
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
