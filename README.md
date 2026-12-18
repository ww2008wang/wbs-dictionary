# wbs-dictionary

一个英文字典。本 app 由 AI 生成，旨在为学生提供一个轻量、完全离线的本地词典软件。

纯 framework 实现（不依赖 AndroidX / Compose），词库直接 mmap 打包在 APK 内的
`assets/dict.bin`，**不复制、不解包、不产生第二份词库文件**，首次打开即可查词。

## 功能

- **查词**：精确匹配（大小写不敏感）+ 词形还原（按 exchange 反查原形）
- **输入即搜**：前缀补全走二分索引，包含搜索补齐长尾；查询在后台线程，不卡输入
- **查词后自动收起左列**：选中词条或按回车后，左侧单词列表自动隐藏、释义占满整屏；
  点搜索框（或切回标签页）列表自动恢复
- **生词本 / 历史**：本地 SQLite 保存
- **朗读**：调用系统 TTS（是否可用取决于机型）
- **应用内「日志」页**：实时显示词库来源、加载耗时、每次查词结果与错误原因，
  不依赖 logcat 也能定位问题

## 目录结构

```
app/src/main/java/com/wbs/dic/
  DictPack.kt       词库读取层（mmap + 二分查找 + 词形表）
  MainActivity.kt   主界面（查词 / 生词本 / 历史 / 日志）
  Diag.kt           前台诊断日志
  WordDetailView.kt 词条详情
  SuggestAdapter.kt 建议列表
  UserDb.kt         生词本 / 历史
  HotWords.kt       空输入时的引导词
  LookupActivity.kt 系统「处理文本 / 分享」入口
app/src/main/res/   布局与资源
scripts/
  build_apk.sh      aapt2 -> kotlinc -> d8 -> zipalign -> apksigner
  test_host.sh      在 JVM 上跑词库回归测试
tools/build_pack.js 把 ecdict.csv 打包成 dict.bin
tests/TestMain.kt   回归测试用例
```

## 构建

词库源使用 [ECDICT](https://github.com/skywind3000/ECDICT) 的 `ecdict.csv`。

1. 把 `ecdict.csv` 放到 `tools/ECDICT-master/ecdict.csv`
2. 打包词库（生成 `app/src/main/assets/dict.bin`）：

   ```bash
   node --max-old-space-size=4096 tools/build_pack.js
   ```

3. 回归测试（需要 JDK、kotlinc、android.jar 和由 aapt2 生成的 R.java）：

   ```bash
   bash scripts/test_host.sh     # 期望输出 ALL PASS
   ```

4. 构建签名 APK：

   ```bash
   bash scripts/build_apk.sh     # 产物 dist/wbs-dic.apk
   ```

## dict.bin 格式（小端）

| 偏移 | 类型 | 含义 |
|---|---|---|
| 0 | char[4] | 魔数 `WBSD` |
| 4 | u32 | 版本 = 1 |
| 8 | u32 | 词条数 |
| 12 | u32 | 索引表偏移（32） |
| 16 | u32 | 字符串区偏移 |
| 20 | u32 | 词形表条数 |
| 24 | u32 | 词形表偏移 |

- 索引 `count × 16B`：`swOff u32 | swLen u16 | pad u16 | recOff u32 | recLen u32`，按 sw 排序
- 词形 `count × 12B`：`formOff u32 | formLen u16 | pad u16 | entryIdx u32`，按 form 排序
- 所有字符串偏移相对于字符串区起点
- 记录：`word(16) phonetic(16) definition(32) translation(32) pos(16) tag(16) exchange(16)
  collins(u8) oxford(u8) bnc(u32) frq(u32)`，数字为长度前缀字节数

## 说明

- APK 内 `assets/dict.bin` 必须以 **STORED（不压缩）** 方式打包，`AssetManager.openFd()`
  才能拿到真实偏移；若被强制压缩，应用会自动回退为复制到私有目录（仅此时才有第二份文件）。
- 仓库不包含词库文件（体积大），按上面的步骤自行生成。

## 许可证

本项目采用 MIT 许可证。详见 [LICENSE](./LICENSE) 文件。
词库数据来自 ECDICT，第三方声明见 [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md)。
