#!/usr/bin/env node
/*
 * 把 ECDICT 的 ecdict.csv 打包成单个 dict.bin（可直接 mmap，APK 内原地读取）。
 *
 *   用法: node build_pack.js [csv] [out.bin]
 *
 * 布局（全部小端）：
 *   0  magic "WBSD"
 *   4  version u32 = 1
 *   8  count   u32  词条数
 *  12  idxOff  u32 = 32
 *  16  blobOff u32  字符串区起点
 *  20  lemmaCount u32 词形表条数
 *  24  lemmaOff   u32 词形表起点
 *
 *   index[count]  每条 16B：swOff u32 | swLen u16 | pad u16 | recOff u32 | recLen u32
 *   lemma[count]  每条 12B：formOff u32 | formLen u16 | pad u16 | entryIdx u32（按 form 排序）
 *   blob          所有字符串（记录 + 词形），偏移均相对于 blobOff
 *
 * 记录格式：word(16) phonetic(16) definition(32) translation(32) pos(16) tag(16)
 *           exchange(16) collins(u8) oxford(u8) bnc(u32) frq(u32)
 *           —— 16/32 表示长度前缀的字节数；字符串用 UTF-8。
 */
const fs = require('fs');
const path = require('path');

const csvPath = process.argv[2] || path.join(__dirname, 'ECDICT-master/ecdict.csv');
const outPath = process.argv[3] || path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dict.bin');

// ---------------- CSV 解析（与 build_db.js 相同规则） ----------------
function parseCsv(text) {
  const rows = [];
  let row = [], field = '', inQ = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (inQ) {
      if (c === '"') {
        if (text[i + 1] === '"') { field += '"'; i++; } else inQ = false;
      } else field += c;
    } else if (c === '"') inQ = true;
    else if (c === ',') { row.push(field); field = ''; }
    else if (c === '\n') { row.push(field); field = ''; rows.push(row); row = []; }
    else if (c === '\r') { /* skip */ }
    else field += c;
  }
  if (field !== '' || row.length) { row.push(field); rows.push(row); }
  return rows;
}

const NEED = ['word', 'phonetic', 'definition', 'translation', 'pos', 'collins', 'oxford', 'tag', 'bnc', 'frq', 'exchange'];

console.log('[1/5] 读取', csvPath);
const rows = parseCsv(fs.readFileSync(csvPath, 'utf8'));
const head = rows[0].map(s => s.trim().replace(/^\ufeff/, ''));
const col = {};
head.forEach((h, i) => { col[h] = i; });
for (const k of NEED) if (!(k in col)) { console.error('缺少列:', k); process.exit(1); }

console.log('[2/5] 过滤词条 (共 ' + (rows.length - 1) + ' 行)');
const g = (r, k) => (r[col[k]] || '').trim();
const items = [];
let skipped = 0;
for (let r = 1; r < rows.length; r++) {
  const row = rows[r];
  if (!row || !row.length) continue;
  const word = g(row, 'word');
  const tr = g(row, 'translation');
  const def = g(row, 'definition');
  if (!word || (!tr && !def)) { skipped++; continue; }
  items.push({
    word,
    sw: word.toLowerCase(),
    phonetic: g(row, 'phonetic'),
    def, tr,
    pos: g(row, 'pos'),
    collins: parseInt(g(row, 'collins'), 10) || 0,
    oxford: parseInt(g(row, 'oxford'), 10) || 0,
    tag: g(row, 'tag'),
    bnc: parseInt(g(row, 'bnc'), 10) || 0,
    frq: parseInt(g(row, 'frq'), 10) || 0,
    exchange: g(row, 'exchange'),
  });
}
console.log('     kept=' + items.length + ' skipped=' + skipped);

console.log('[3/5] 按 sw 排序');
for (const it of items) it.swBuf = Buffer.from(it.sw, 'utf8');
items.sort((a, b) => Buffer.compare(a.swBuf, b.swBuf));

const headwords = new Set(items.map(it => it.sw));

console.log('[4/5] 写记录与词形表');
const tmpBlob = outPath + '.blob.tmp';
const fd = fs.openSync(tmpBlob, 'w');
let blobLen = 0;
const idx = Buffer.alloc(items.length * 16);

const u16 = n => { const b = Buffer.allocUnsafe(2); b.writeUInt16LE(n); return b; };
const u32 = n => { const b = Buffer.allocUnsafe(4); b.writeUInt32LE(n >>> 0); return b; };

const lemmaMap = new Map(); // form -> Set(entryIdx)
for (let k = 0; k < items.length; k++) {
  const it = items[k];
  const word = Buffer.from(it.word, 'utf8');
  const phon = Buffer.from(it.phonetic, 'utf8');
  const def = Buffer.from(it.def, 'utf8');
  const tr = Buffer.from(it.tr, 'utf8');
  const pos = Buffer.from(it.pos, 'utf8');
  const tag = Buffer.from(it.tag, 'utf8');
  const ex = Buffer.from(it.exchange, 'utf8');

  const rec = Buffer.concat([
    u16(word.length), word,
    u16(phon.length), phon,
    u32(def.length), def,
    u32(tr.length), tr,
    u16(pos.length), pos,
    u16(tag.length), tag,
    u16(ex.length), ex,
    Buffer.from([it.collins & 0xFF, it.oxford & 0xFF]),
    u32(it.bnc), u32(it.frq),
  ]);

  // sw 与 word 完全相同（全小写词条占绝大多数）时，直接复用记录里的 word 偏移，省一份字符串
  const sameAsWord = it.sw === it.word;
  const swOff = sameAsWord ? blobLen + 2 : blobLen + rec.length;
  const base = k * 16;
  idx.writeUInt32LE(swOff + (sameAsWord ? 0 : 0), base);
  idx.writeUInt16LE(it.swBuf.length, base + 4);
  idx.writeUInt16LE(0, base + 6);
  idx.writeUInt32LE(blobLen, base + 8);
  idx.writeUInt32LE(rec.length, base + 12);

  fs.writeSync(fd, rec);
  blobLen += rec.length;
  if (!sameAsWord) {
    fs.writeSync(fd, it.swBuf);
    blobLen += it.swBuf.length;
  }

  // 词形：exchange 里 "k:form" 的 form；本身是词条的不收（直接查得到），避免表膨胀
  // 注意 ECDICT 有脏数据（如 "1:3s"），只收形如英文单词的项，否则会把 "3s" 当词形。
  if (it.exchange) {
    for (const seg of it.exchange.split('/')) {
      const p = seg.indexOf(':');
      if (p < 0) continue;
      const form = seg.slice(p + 1).trim().toLowerCase();
      if (!form || form.length < 2 || form.length > 64) continue;
      if (!/^[a-z][a-z'\-]*$/.test(form)) continue;
      if (form === it.sw) continue;
      if (headwords.has(form)) continue;
      let set = lemmaMap.get(form);
      if (!set) { set = new Set(); lemmaMap.set(form, set); }
      set.add(k);
    }
  }
  if ((k + 1) % 100000 === 0) console.log('     ' + (k + 1) + ' / ' + items.length);
}

// 词形字符串追加到 blob，并生成按 form 排序的表
const forms = [...lemmaMap.keys()];
forms.sort((a, b) => Buffer.compare(Buffer.from(a, 'utf8'), Buffer.from(b, 'utf8')));
const lemmaRows = [];
for (const f of forms) {
  const fb = Buffer.from(f, 'utf8');
  const off = blobLen;
  fs.writeSync(fd, fb);
  blobLen += fb.length;
  for (const k of lemmaMap.get(f)) lemmaRows.push({ f, off, len: fb.length, k });
}
lemmaRows.sort((a, b) => Buffer.compare(Buffer.from(a.f, 'utf8'), Buffer.from(b.f, 'utf8')) || (a.k - b.k));

const lemma = Buffer.alloc(lemmaRows.length * 12);
lemmaRows.forEach((e, i) => {
  const base = i * 12;
  lemma.writeUInt32LE(e.off, base);
  lemma.writeUInt16LE(e.len, base + 4);
  lemma.writeUInt16LE(0, base + 6);
  lemma.writeUInt32LE(e.k, base + 8);
});
fs.closeSync(fd);

console.log('[5/5] 写出', outPath);
const idxOff = 32;
const lemmaOff = idxOff + idx.length;
const blobOff = lemmaOff + lemma.length;
const hdr = Buffer.alloc(32);
hdr.write('WBSD', 0, 'ascii');
hdr.writeUInt32LE(1, 4);
hdr.writeUInt32LE(items.length, 8);
hdr.writeUInt32LE(idxOff, 12);
hdr.writeUInt32LE(blobOff, 16);
hdr.writeUInt32LE(lemmaRows.length, 20);
hdr.writeUInt32LE(lemmaOff, 24);
hdr.writeUInt32LE(0, 28);

const outFd = fs.openSync(outPath, 'w');
fs.writeSync(outFd, hdr);
fs.writeSync(outFd, idx);
fs.writeSync(outFd, lemma);
const CHUNK = 4 << 20;
const rfd = fs.openSync(tmpBlob, 'r');
let pos = 0;
for (;;) {
  const buf = Buffer.allocUnsafe(CHUNK);
  const n = fs.readSync(rfd, buf, 0, CHUNK, pos);
  if (n <= 0) break;
  fs.writeSync(outFd, buf, 0, n);
  pos += n;
}
fs.closeSync(rfd);
fs.closeSync(outFd);
fs.unlinkSync(tmpBlob);

const mb = (fs.statSync(outPath).size / 1048576).toFixed(1);
console.log(`完成: entries=${items.length} lemma=${lemmaRows.length} idx=${(idx.length / 1048576).toFixed(1)}MB lemma=${(lemma.length / 1048576).toFixed(1)}MB blob=${(blobLen / 1048576).toFixed(1)}MB total=${mb}MB`);
