import com.wbs.dic.DictPack
import java.io.File

/**
 * 主机 JVM 回归测试：直接 mmap app/src/main/assets/dict.bin，
 * 覆盖查词、词形还原、前缀补全、包含搜索和字段完整性。
 */
fun main() {
    val t0 = System.currentTimeMillis()
    val file = File("app/src/main/assets/dict.bin")
    check(file.isFile) { "缺少 ${file.absolutePath}，先跑 node tools/build_pack.js" }
    check(DictPack.openFromFile(file)) { "打开 dict.bin 失败: ${DictPack.lastError()}" }
    println("init ${System.currentTimeMillis() - t0}ms source=${DictPack.sourceInfo()}")

    fun <T> time(label: String, block: () -> T): T {
        val s = System.nanoTime()
        val r = block()
        println("%-34s %6.2f ms".format(label, (System.nanoTime() - s) / 1e6))
        return r
    }

    // ---- 精确查词 ----
    val apple = time("lookup(apple)") { DictPack.lookup("apple") }
    check(apple.isNotEmpty()) { "apple not found" }
    check(apple.first().word.equals("apple", true)) { "apple word mismatch: ${apple.first().word}" }
    val tr = apple.first().translation
    check(!tr.isNullOrBlank()) { "apple translation empty" }
    println("  translation: " + tr!!.lineSequence().first())
    println("  phonetic: " + apple.first().phonetic)

    val run = time("lookup(run)") { DictPack.lookup("run") }
    check(run.isNotEmpty() && run.first().word.equals("run", true)) { "run wrong: ${run.map { it.word }}" }
    println("  n=${run.size} first=${run.first().word}")

    val sods = time("lookup(sods) [pipes]") { DictPack.lookup("sods") }
    check(sods.isNotEmpty()) { "sods not found" }
    check(sods.first().translation?.contains("~with sth" + '|' + "~ at sth") == true) { "pipe data lost!" }
    println("  pipe-in-text preserved OK")

    val upper = time("lookup(APPLE) 大小写") { DictPack.lookup("APPLE") }
    check(upper.isNotEmpty()) { "APPLE lookup failed" }

    // ---- 词形还原 ----
    val running = time("lookupWithLemma(running)") { DictPack.lookupWithLemma("running") }
    check(running.isNotEmpty()) { "running not found" }
    println("  -> " + running.map { it.word })

    val was = time("lookupWithLemma(was)") { DictPack.lookupWithLemma("was") }
    check(was.isNotEmpty()) { "was not found" }
    println("  -> " + was.map { it.word })

    val went = time("lookupWithLemma(went)") { DictPack.lookupWithLemma("went") }
    check(went.isNotEmpty()) { "went not found" }
    println("  -> " + went.map { it.word })

    // 真正走词形表：该词不是词条，只能通过 exchange 反查到原形
    val onlyLemma = "bottom-dwellers"
    check(DictPack.lookup(onlyLemma).isEmpty()) { "$onlyLemma 不应是直接词条" }
    val base = time("lookupWithLemma($onlyLemma)") { DictPack.lookupWithLemma(onlyLemma) }
    check(base.isNotEmpty()) { "词形表没命中 $onlyLemma" }
    check(base.first().word.contains("bottom-dweller")) { "词形反查结果错误: ${base.map { it.word }}" }
    println("  -> " + base.map { it.word })

    // ---- 前缀补全 ----
    val pref = time("prefix(appl)") { DictPack.prefix("appl", 10) }
    check(pref.isNotEmpty() && pref.all { it.startsWith("appl") }) { "prefix broken: $pref" }
    println("  $pref")

    val strawb = time("prefix(strawb)") { DictPack.prefix("strawb", 5) }
    check(strawb.contains("strawberry")) { "strawberry missing: $strawb" }
    println("  $strawb")

    val miss = time("prefix(zzyzz)") { DictPack.prefix("zzyzz", 5) }
    check(miss.isEmpty()) { "zzyzz should be empty: $miss" }

    // ---- 包含搜索 ----
    val con = time("contains(inform)") { DictPack.contains("inform", 8) }
    check(con.isNotEmpty()) { "contains inform empty" }
    println("  " + con.map { it.word })

    // ---- 字段完整性 ----
    val succor = time("lookup(succor)") { DictPack.lookup("succor") }
    check(succor.isNotEmpty()) { "succor not found" }
    val ex = succor.first().exchange
    check(!ex.isNullOrBlank() && ex.contains("succored")) { "exchange broken: $ex" }
    println("  ex=$ex")
    check(succor.first().phonetic != null) { "phonetic missing" }

    // ---- 空输入 ----
    check(DictPack.lookup("").isEmpty()) { "empty lookup should be empty" }
    check(DictPack.prefix("  ").isEmpty()) { "blank prefix should be empty" }

    println("ALL PASS")
}
