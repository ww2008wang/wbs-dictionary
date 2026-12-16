package com.wbs.dic

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.ZipFile
import kotlin.math.min

/**
 * 词库读取层：直接 mmap 打包进 APK 的 assets/dict.bin，**不再复制到私有目录**。
 *
 * 原理：构建时用 `zip -0` 把 dict.bin 以 STORED 方式放进 APK，因此
 * `AssetManager.openFd()` 能拿到它在 APK 里的真实偏移；再用 FileChannel 把
 * 这段区间映射成 ByteBuffer —— 零拷贝、不占 Java 堆、不产生第二份 110MB 文件。
 *
 * 只有当 APK 里的条目被压缩（openFd 失败）时，才回退为复制一份到 filesDir，
 * 并用 zip 条目的 size+CRC 做指纹，APK 换了才重新复制。
 */
object DictPack {

    private const val TAG = "WbsDict"
    private const val ASSET = "dict.bin"
    private const val MAGIC = 0x44534257 // 'W','B','S','D' 以小端读出
    private const val HEADER = 32
    private const val IDX_ENTRY = 16
    private const val LEMMA_ENTRY = 12
    private const val MAX_STRING = 1 shl 22

    data class Entry(
        val word: String,
        val phonetic: String?,
        val definition: String?,
        val translation: String?,
        val pos: String?,
        val collins: Int,
        val oxford: Int,
        val tag: String?,
        val bnc: Int,
        val frq: Int,
        val exchange: String?
    )

    private val lock = Any()

    @Volatile private var buf: ByteBuffer? = null
    @Volatile private var count = 0
    @Volatile private var idxOff = HEADER
    @Volatile private var blobOff = 0
    @Volatile private var lemmaOff = 0
    @Volatile private var lemmaCount = 0
    @Volatile private var ready = false
    @Volatile private var failure: String? = null
    @Volatile private var source = ""

    @Volatile var progress: Int = 0
        private set

    fun isReady(): Boolean = ready

    fun lastError(): String? = failure

    /** 词库来源描述（直接映射 / 私有副本），用于前台日志。 */
    fun sourceInfo(): String = source

    // ---------------------------------------------------------------- 打开

    fun open(context: Context): Boolean {
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            failure = null
            progress = 5
            val t0 = System.nanoTime()

            // 1) 直接从 APK 映射（首选，零拷贝）
            val direct = tryMapFromApk(context)
            if (direct != null) {
                source = "APK 内直接映射"
                val ok = attach(direct)
                if (ok) {
                    Diag.log("词库: $source ${direct.capacity() / 1048576}MB，${(System.nanoTime() - t0) / 1_000_000}ms")
                    return true
                }
                Diag.log("词库: 直接映射解析失败（${failure}），尝试回退")
            }

            // 2) 回退：复制到私有目录后映射（仅当 APK 内条目被压缩时才会走到）
            return try {
                val file = copyFallback(context)
                source = "私有目录副本"
                val mapped = RandomAccessFile(file, "r").use { raf ->
                    raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                }
                val ok = attach(mapped)
                if (ok) {
                    Diag.log("词库: $source ${mapped.capacity() / 1048576}MB，${(System.nanoTime() - t0) / 1_000_000}ms")
                } else {
                    Diag.log("词库: 副本解析失败 - $failure")
                }
                ok
            } catch (t: Throwable) {
                failure = "词库加载失败：" + (t.message ?: t.javaClass.simpleName)
                Diag.log("词库: $failure")
                false
            }
        }
    }

    /** 直接映射 APK 内的 STORED 资源；不可行时返回 null。 */
    private fun tryMapFromApk(context: Context): ByteBuffer? {
        return try {
            val afd = context.assets.openFd(ASSET)
            try {
                val start = afd.startOffset
                val len = afd.length
                if (start < 0 || len <= 0) return null
                RandomAccessFile(context.applicationInfo.sourceDir, "r").use { raf ->
                    raf.channel.map(FileChannel.MapMode.READ_ONLY, start, len)
                }
            } finally {
                afd.close()
            }
        } catch (t: Throwable) {
            Diag.log("词库: openFd 不可用（${t.javaClass.simpleName}: ${t.message}）")
            null
        }
    }

    /** 回退路径：把 assets/dict.bin 复制到 filesDir，size+CRC 指纹变了才重新复制。 */
    private fun copyFallback(context: Context): File {
        val dir = File(context.filesDir, "dict")
        if (!dir.exists() && !dir.mkdirs()) error("无法创建词库目录")
        val target = File(dir, ASSET)
        val marker = File(dir, "dict.stamp")

        val stamp = try {
            ZipFile(File(context.applicationInfo.sourceDir)).use { zip ->
                val e = zip.getEntry("assets/$ASSET")
                if (e == null) "-" else "${e.size}/${e.crc}"
            }
        } catch (_: Throwable) {
            "-"
        }

        if (target.length() > 0 && marker.exists() &&
            runCatching { marker.readText().trim() }.getOrNull() == stamp && stamp != "-"
        ) {
            progress = 90
            return target
        }

        val tmp = File(dir, "$ASSET.tmp")
        context.assets.open(ASSET).use { input ->
            tmp.outputStream().use { out ->
                val b = ByteArray(1 shl 20)
                var done = 0L
                while (true) {
                    val n = input.read(b)
                    if (n <= 0) break
                    out.write(b, 0, n)
                    done += n
                    progress = (10 + (done / (1 shl 20)).toInt()).coerceIn(10, 90)
                }
                out.flush()
                out.fd.sync()
            }
        }
        if (tmp.length() <= 0) {
            tmp.delete()
            error("词库复制失败（空文件）")
        }
        target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        runCatching { marker.writeText(stamp) }
        progress = 95
        return target
    }

    /** 测试用：直接映射一个普通文件。 */
    fun openFromFile(file: File): Boolean {
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            return try {
                val mapped = RandomAccessFile(file, "r").use { raf ->
                    raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                }
                source = file.name
                attach(mapped)
            } catch (t: Throwable) {
                failure = "词库文件读取失败：" + (t.message ?: t.javaClass.simpleName)
                false
            }
        }
    }

    /** 解析头部并挂上缓冲。 */
    private fun attach(b: ByteBuffer): Boolean {
        if (b.capacity() < HEADER) {
            failure = "词库文件过小"
            return false
        }
        b.order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != MAGIC) {
            failure = "词库格式不匹配（magic 不正确）"
            return false
        }
        val version = b.getInt(4)
        val n = b.getInt(8)
        val idx = b.getInt(12)
        val blob = b.getInt(16)
        val lc = b.getInt(20)
        val lo = b.getInt(24)
        if (version != 1 || n <= 0 || idx < HEADER || lc < 0) {
            failure = "词库头部数据非法"
            return false
        }
        val idxEnd = idx.toLong() + n.toLong() * IDX_ENTRY
        val lemmaEnd = lo.toLong() + lc.toLong() * LEMMA_ENTRY
        if (idxEnd > b.capacity() || blob < idxEnd || lemmaEnd > b.capacity() || (lc > 0 && lo < idxEnd)) {
            failure = "词库索引越界"
            return false
        }
        buf = b
        count = n
        idxOff = idx
        blobOff = blob
        lemmaOff = lo
        lemmaCount = lc
        ready = true
        progress = 100
        return true
    }

    // ---------------------------------------------------------------- 查询

    fun lookup(word: String): List<Entry> {
        val b = buf
        if (!ready || b == null) return emptyList()
        val key = word.trim().lowercase().toByteArray(Charsets.UTF_8)
        if (key.isEmpty()) return emptyList()
        val out = ArrayList<Entry>(2)
        var i = lowerBound(key)
        while (i < count) {
            val c = cmpSw(b, i, key)
            if (c > 0) break
            if (c == 0) entryAt(i)?.let { out.add(it) }
            i++
        }
        out.sortBy { it.frq }
        return out
    }

    /** 精确查不到时按词形表反查原形。 */
    fun lookupWithLemma(word: String): List<Entry> {
        val direct = lookup(word)
        if (direct.isNotEmpty()) return direct
        val b = buf ?: return emptyList()
        if (!ready || lemmaCount <= 0) return emptyList()
        val key = word.trim().lowercase().toByteArray(Charsets.UTF_8)
        if (key.isEmpty()) return emptyList()

        var lo = 0
        var hi = lemmaCount - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cmpLemma(b, mid, key) < 0) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Entry>(2)
        val seen = HashSet<Int>()
        var i = lo
        while (i < lemmaCount && cmpLemma(b, i, key) == 0) {
            val idx = lemmaEntryIdx(b, i)
            if (idx in 0 until count && seen.add(idx)) entryAt(idx)?.let { out.add(it) }
            i++
        }
        return out
    }

    /** 前缀补全（索引二分）。 */
    fun prefix(prefix: String, limit: Int = 80): List<String> {
        val b = buf
        if (!ready || b == null || limit <= 0) return emptyList()
        val key = prefix.trim().lowercase().toByteArray(Charsets.UTF_8)
        if (key.isEmpty()) return emptyList()
        val out = ArrayList<String>(min(limit, 32))
        var i = lowerBound(key)
        while (i < count && out.size < limit && swStartsWith(b, i, key)) {
            out.add(swString(b, i))
            i++
        }
        return out
    }

    /** 包含式搜索（整表扫描，不分配中间字符串）。 */
    fun contains(query: String, limit: Int = 60): List<Entry> {
        val b = buf
        if (!ready || b == null || limit <= 0) return emptyList()
        val needle = query.trim().lowercase().toByteArray(Charsets.UTF_8)
        if (needle.isEmpty()) return emptyList()
        val out = ArrayList<Entry>(min(limit, 16))
        var i = 0
        while (i < count && out.size < limit) {
            if (indexOfAt(b, swOff(b, i), swLen(b, i), needle)) entryAt(i)?.let { out.add(it) }
            i++
        }
        return out
    }

    // ------------------------------------------------------------ 索引访问

    private fun lowerBound(key: ByteArray): Int {
        val b = buf ?: return 0
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cmpSw(b, mid, key) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun entryPos(i: Int) = idxOff + i * IDX_ENTRY

    private fun swOff(b: ByteBuffer, i: Int) = blobOff + b.getInt(entryPos(i))

    private fun swLen(b: ByteBuffer, i: Int) = b.getShort(entryPos(i) + 4).toInt() and 0xFFFF

    private fun cmpSw(b: ByteBuffer, i: Int, key: ByteArray): Int {
        val off = swOff(b, i)
        val len = swLen(b, i)
        if (off < 0 || len < 0 || off + len > b.capacity()) return 1
        val n = min(len, key.size)
        for (j in 0 until n) {
            val d = (b.get(off + j).toInt() and 0xFF) - (key[j].toInt() and 0xFF)
            if (d != 0) return d
        }
        return len - key.size
    }

    private fun swStartsWith(b: ByteBuffer, i: Int, key: ByteArray): Boolean {
        val off = swOff(b, i)
        val len = swLen(b, i)
        if (len < key.size || off < 0 || off + key.size > b.capacity()) return false
        for (j in key.indices) if (b.get(off + j) != key[j]) return false
        return true
    }

    private fun swString(b: ByteBuffer, i: Int): String {
        val off = swOff(b, i)
        val len = swLen(b, i)
        if (off < 0 || len <= 0 || off + len > b.capacity() || len > MAX_STRING) return ""
        val a = ByteArray(len)
        b.duplicate().apply { position(off) }.get(a)
        return String(a, Charsets.UTF_8)
    }

    /** 在 [off, off+len) 里查找 needle，不分配内存。 */
    private fun indexOfAt(b: ByteBuffer, off: Int, len: Int, needle: ByteArray): Boolean {
        if (off < 0 || len < needle.size || off + len > b.capacity()) return false
        val last = off + len - needle.size
        val first = needle[0]
        var i = off
        while (i <= last) {
            if (b.get(i) == first) {
                var j = 1
                while (j < needle.size && b.get(i + j) == needle[j]) j++
                if (j == needle.size) return true
            }
            i++
        }
        return false
    }

    // ------------------------------------------------------------ 词形表访问

    private fun lemmaEntryIdx(b: ByteBuffer, i: Int) = b.getInt(lemmaOff + i * LEMMA_ENTRY + 8)

    private fun cmpLemma(b: ByteBuffer, i: Int, key: ByteArray): Int {
        val base = lemmaOff + i * LEMMA_ENTRY
        val off = blobOff + b.getInt(base)
        val len = b.getShort(base + 4).toInt() and 0xFFFF
        if (off < 0 || len < 0 || off + len > b.capacity()) return 1
        val n = min(len, key.size)
        for (j in 0 until n) {
            val d = (b.get(off + j).toInt() and 0xFF) - (key[j].toInt() and 0xFF)
            if (d != 0) return d
        }
        return len - key.size
    }

    // ------------------------------------------------------------ 记录解析

    private fun entryAt(i: Int): Entry? {
        val b = buf ?: return null
        if (i < 0 || i >= count) return null
        val base = entryPos(i)
        val recOff = blobOff + b.getInt(base + 8)
        val recLen = b.getInt(base + 12)
        val limit = b.capacity()
        if (recOff < 0 || recLen <= 0 || recOff + recLen > limit) return null

        var p = recOff
        fun need(n: Int): Boolean = p + n <= recOff + recLen && p + n <= limit
        fun u8(): Int {
            if (!need(1)) return -1
            val v = b.get(p).toInt() and 0xFF; p += 1; return v
        }
        fun u16(): Int {
            if (!need(2)) return -1
            val v = b.getShort(p).toInt() and 0xFFFF; p += 2; return v
        }
        fun u32(): Int {
            if (!need(4)) return -1
            val v = b.getInt(p); p += 4; return v
        }
        fun bytes(n: Int): ByteArray? {
            if (n < 0 || n > MAX_STRING || !need(n)) return null
            val a = ByteArray(n)
            b.duplicate().apply { position(p) }.get(a)
            p += n
            return a
        }
        fun str16(): String? {
            val n = u16(); if (n < 0) return null
            if (n == 0) return null
            return bytes(n)?.let { String(it, Charsets.UTF_8) }
        }
        fun str32(): String? {
            val n = u32(); if (n < 0) return null
            if (n == 0) return null
            return bytes(n)?.let { String(it, Charsets.UTF_8) }
        }

        val word = str16() ?: return null
        val phonetic = str16()
        val definition = str32()
        val translation = str32()
        val pos = str16()
        val tag = str16()
        val exchange = str16()
        val collins = u8()
        val oxford = u8()
        val bnc = u32()
        val frq = u32()
        if (collins < 0 || oxford < 0 || bnc < 0 || frq < 0) return null

        return Entry(word, phonetic, definition, translation, pos, collins, oxford, tag, bnc, frq, exchange)
    }
}
