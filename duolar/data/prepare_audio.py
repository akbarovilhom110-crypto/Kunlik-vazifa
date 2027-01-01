# -*- coding: utf-8 -*-
"""GitHub Actions'da ishlaydi: base.json bo'yicha ovozlarni yuklaydi, so'z vaqtlarini aniqlaydi,
faqat duo qismini kesadi va ilova uchun assets/duas.json + assets/audio/*.mp3 yozadi.

Manbalar:
  Qur'on — api.quran.com (oyat audiosi + so'z segmentlari), verses.quran.com
  Hisnul Muslim — hisnmuslim.com audio, matni azaan-hisn (hisnmuslim API formatida)
  Boshqa — to'g'ridan-to'g'ri mp3
So'z vaqtlari: quran.com segmentlari; bo'lmasa stable-ts majburiy moslash (Whisper).
"""
import subprocess, difflib, glob, json, os, re, subprocess, sys, time, traceback
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # duolar/
ASSETS = os.path.join(ROOT, 'src', 'main', 'assets')
AUD = os.path.join(ASSETS, 'audio')
TMP = '/tmp/duolar_audio'
HISN_DIR = os.environ.get('HISN_DIR', '/tmp/azaan-hisn')
os.makedirs(AUD, exist_ok=True); os.makedirs(TMP, exist_ok=True)

RECITERS = [  # quran.com recitation id, kalit, nom
    (7, 'alafasy', 'Mishari Alafasiy'),
    (6, 'husary', 'Mahmud Xalil Husariy'),
    (9, 'minshawi', 'Muhammad Siddiq Minshoviy'),
    (2, 'abdulbasit', 'Abdulbosit Abdussamad'),
]
REPORT = []

def log(*a):
    s = ' '.join(str(x) for x in a); print(s, flush=True); REPORT.append(s)

def get(url, binary=False, tries=4):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36', 'Accept': '*/*', 'Referer': url.split('/wp-content')[0] + '/'})
            with urllib.request.urlopen(req, timeout=60) as r:
                data = r.read()
            return data if binary else json.loads(data.decode('utf-8'))
        except Exception as e:
            if i == tries - 1: raise
            time.sleep(2 + 3 * i)

def download(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 2000: return path
    try:
        data = get(url, binary=True)
    except Exception:
        if url.startswith('https://'): data = get('http://' + url[8:], binary=True)
        else: raise
    if len(data) < 2000: raise RuntimeError('fayl juda kichik: ' + url)
    open(path, 'wb').write(data)
    return path

# ---------- Matnni solishtirish ----------
def norm(x):
    x = re.sub(r'[ً-ٰٟـۖ-ࣰۭ-ࣿ]', '', x)
    for a, b in (('أ','ا'),('إ','ا'),('آ','ا'),('ٱ','ا'),('ى','ي'),('ة','ه'),('ؤ','و'),('ئ','ي'),('ء',''),('ٰ','')):
        x = x.replace(a, b)
    return re.sub(r'[^ء-ي]', '', x)

def toks(ar):
    return re.findall(r'\S+', ar)

def map_times(ours, src_words, src_times, with_idx=False):
    """ours: bizning so'zlar; src_words/src_times: manba so'zlari va (start,end).
    Natija: har bir so'zimizga vaqt yoki None. Faqat eng katta yaxlit moslik olinadi
    (uzun duoning bir qismi bo'lsa, boshqa joydagi tasodifiy o'xshashliklar tashlanadi)."""
    key = lambda w: (lambda n: n[1:] if len(n) >= 4 and n[0] in 'وف' else n)(norm(w))  # «va/fa» qo'shimchasi farq qilmasin
    a = [key(w) for w in ours]
    b = [key(w) for w in src_words]
    sm = difflib.SequenceMatcher(None, a, b, autojunk=False)
    pairs = []
    for blk in sm.get_matching_blocks():
        for k in range(blk.size): pairs.append((blk.a + k, blk.b + k))
    for tag, i1, i2, j1, j2 in sm.get_opcodes():
        if tag == 'replace' and (i2 - i1) == (j2 - j1):
            for k in range(i2 - i1):
                # faqat o'xshash so'zlar (masalan «اللهم» ↔ «قالا» juft bo'lmasin)
                if difflib.SequenceMatcher(None, a[i1 + k], b[j1 + k]).ratio() >= 0.5:
                    pairs.append((i1 + k, j1 + k))
    pairs.sort()
    # yaxlit klasterlar: manbada ketma-ket (oralig'i <= 4 so'z) kelgan juftlar
    clusters, cur = [], []
    for pr in pairs:
        if cur and (pr[1] - cur[-1][1] > 4 or pr[1] <= cur[-1][1]):
            clusters.append(cur); cur = []
        cur.append(pr)
    if cur: clusters.append(cur)
    best = max(clusters, key=len) if clusters else []
    res = [None] * len(ours); idx = [None] * len(ours)
    for i, j in best:
        res[i] = src_times[j]; idx[i] = j
    return (res, idx) if with_idx else res

def interpolate(times):
    """None bo'lgan so'zlarga qo'shnilari orasidan taxminiy vaqt beradi."""
    n = len(times); out = list(times)
    idx = [i for i, t in enumerate(times) if t]
    if not idx: return out
    for i in range(n):
        if out[i]: continue
        prev = max([j for j in idx if j < i], default=None)
        nxt = min([j for j in idx if j > i], default=None)
        if prev is not None and nxt is not None:
            s, e = times[prev][1], times[nxt][0]
            cnt = nxt - prev - 1; k = i - prev
            step = max(0.0, (e - s)) / (cnt + 1)
            out[i] = (s + step * (k - 1) + step * 0.1, s + step * k)
    return out

# ---------- stable-ts (Whisper) bilan majburiy moslash ----------
_model = None
def align(path, text):
    global _model
    import stable_whisper
    if _model is None:
        _model = stable_whisper.load_model(os.environ.get('WHISPER_MODEL', 'small'), device='cpu')
    try:
        res = _model.align(path, text, language='ar', original_split=False)
    except TypeError:
        res = _model.align(path, text, language='ar')
    words, times = [], []
    for seg in res.segments:
        for w in seg.words:
            ww = w.word.strip()
            if not ww: continue
            words.append(ww); times.append((float(w.start), float(w.end)))
    return words, times

def cut(src, dst, start, end):
    start = max(0.0, start); dur = max(0.2, end - start)
    subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-ss', f'{start:.3f}', '-t', f'{dur:.3f}', '-i', src,
                    '-ac', '1', '-b:a', '64k', '-af', 'afade=t=in:d=0.03,areverse,afade=t=in:d=0.12,areverse', dst], check=True)

def clip_from(ours, mapped, pad_a=0.08, pad_b=0.25):
    """Moslangan vaqtlardan kesish oralig'i va so'zlarning nisbiy vaqtlari."""
    full = interpolate(mapped)
    have = [t for t in full if t]
    if not have or sum(1 for t in mapped if t) < max(1, int(0.5 * len(ours))):
        raise RuntimeError(f'moslik kam: {sum(1 for t in mapped if t)}/{len(ours)}')
    s = min(t[0] for t in have) - pad_a
    e = max(t[1] for t in have) + pad_b
    s = max(0.0, s)
    rel = [[round(t[0] - s, 2), round(t[1] - s, 2)] if t else None for t in full]
    return s, e, rel

# ---------- Qur'on ----------
_verse_cache = {}
_tajweed_cache = {}
_TAG = re.compile(r'(<[^>]+>)')
def tajweed_words(key):
    """Oyatning tajvid belgili matni → har bir o'qiladigan so'z uchun [[qoida|None, matn], ...] (soni mos kelmasa None)."""
    import html as _h
    spoken = [w for w in verse_words(key) if w.get('char_type_name') == 'word']
    markup = re.sub(r'<span class=end>.*?</span>', '', _tajweed_cache.get(key, ''))
    words, cur, stack = [], [], []
    for tok in _TAG.split(markup):
        if not tok: continue
        if tok.startswith('<'):
            m = re.match(r'<(tajweed|span)\s+class=["\']?([\w-]+)', tok)
            if m: stack.append(m.group(2))
            elif tok.startswith('</') and stack: stack.pop()
            continue
        cls = stack[-1] if stack else None
        for part in re.split(r'(\s+)', _h.unescape(tok)):
            if not part: continue
            if part.isspace():
                if cur: words.append(cur); cur = []
                continue
            cur.append([cls, part])
    if cur: words.append(cur)
    words = [w for w in words if re.search('[\u0621-\u064A\u0671]', ''.join(t for _, t in w))]
    if len(words) != len(spoken):
        log(f'   tajvid {key}: {len(words)} != {len(spoken)}')
        return None
    return words
def verse_words(key):
    if key in _verse_cache: return _verse_cache[key]
    d = get(f'https://api.quran.com/api/v4/verses/by_key/{key}?words=true&word_fields=text_uthmani,text_imlaei&fields=text_uthmani,text_uthmani_tajweed')
    ws = [w for w in d['verse']['words']]
    _tajweed_cache[key] = d['verse'].get('text_uthmani_tajweed') or ''
    for w in ws:  # to'xtash belgilari (ۛ ۚ ...) so'z ichida bo'shliq bilan kelishi mumkin — so'zga qo'shamiz
        for k in ('text_uthmani', 'text_imlaei'):
            if w.get(k): w[k] = w[k].replace(' ', '')
    _verse_cache[key] = ws
    return ws

def verse_audio(rid, key):
    d = get(f'https://api.quran.com/api/v4/recitations/{rid}/by_ayah/{key}?fields=segments')
    af = d['audio_files'][0]
    url = af['url']
    if url.startswith('//'): url = 'https:' + url
    elif not url.startswith('http'): url = 'https://verses.quran.com/' + url.lstrip('/')
    segs = af.get('segments') or []
    path = download(url, os.path.join(TMP, f'q{rid}_{key.replace(":", "_")}.mp3'))
    return path, segs

def seg_times(segs, words):
    """quran.com segmentlari: [pos, start_ms, end_ms] yoki [idx, pos, start, end] → so'z pozitsiyasi bo'yicha vaqt."""
    by = {}
    for s in segs:
        if len(s) >= 4: pos, a, b = s[1], s[2], s[3]
        elif len(s) == 3: pos, a, b = s
        else: continue
        by[int(pos)] = (a / 1000.0, b / 1000.0)
    return [by.get(int(w['position'])) for w in words]

def quran_part(ours, key, out_base):
    """Bizning so'zlarimizga mos keladigan oyat bo'lagini har bir qori uchun kesadi."""
    ws = [w for w in verse_words(key) if w.get('char_type_name') == 'word']
    texts = [w.get('text_imlaei') or w['text_uthmani'] for w in ws]
    files = {}
    for rid, rk, name in RECITERS:
        try:
            path, segs = verse_audio(rid, key)
            times = seg_times(segs, ws) if segs else []
            if not times or sum(1 for t in times if t) < len(ws) * 0.6:
                aw, at = align(path, ' '.join(w['text_uthmani'] for w in ws))
                times = map_times(texts, aw, at)
            mapped, idx = map_times(ours, texts, times, with_idx=True)
            s, e, rel = clip_from(ours, mapped, pad_a=0.06, pad_b=0.45)
            js = [j for j in idx if j is not None]
            # Oyat o'rtasidan boshlansa (masalan «qola», «va qul» dan keyin) — oldingi so'z tugagan joydan kesamiz,
            # oxiri o'rtada tugasa — keyingi so'z boshlanmasdan oldin
            if js and min(js) > 0 and times[min(js) - 1]:
                ns = max(s, times[min(js) - 1][1] + 0.04)
                if ns > s:
                    rel = [[round(t[0] - (ns - s), 2), round(t[1] - (ns - s), 2)] if t else None for t in rel]
                    s = ns
            if js and max(js) < len(ws) - 1 and times[max(js) + 1]:
                e = min(e, times[max(js) + 1][0] - 0.02)
            dst = f'{out_base}_{rk}.mp3'
            cut(path, os.path.join(AUD, dst), s, e)
            files[rk] = {"src": 'audio/' + dst, "t": rel, "who": name}
        except Exception as ex:
            log(f'   ! {key} {name}: {ex}')
    return files

# ---------- Hisnul Muslim ----------
HISN = {}
for f in glob.glob(os.path.join(HISN_DIR, 'bn', '[0-9]*.json')):
    for k, v in json.load(open(f, encoding='utf-8')).items():
        for d in v: HISN[int(d['ID'])] = d

def clean_hisn(t):
    t = re.sub(r'[()\[\]«»{}"“”]', ' ', t)
    t = re.sub(r'\s*\.\s*', ' ', t)
    return ' '.join(t.split())

def duration(path):
    r = subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', path],
                       capture_output=True, text=True)
    try: return float(r.stdout.strip())
    except Exception: return None

def single_part(ours, url, text_for_align, out_base, who, seg=None):
    if url.startswith('file:'):  # repoda saqlangan yozuv (foydalanuvchi yuborgan)
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), url[5:])
    else:
        path = download(url, os.path.join(TMP, re.sub(r'\W+', '_', url)[-80:] + '.mp3'))
    if seg:  # uzun to'plamdan faqat kerakli bo'lak
        sub = os.path.join(TMP, f'{out_base}_seg.mp3')
        subprocess.run(['ffmpeg', '-v', 'error', '-y', '-ss', str(seg[0]), '-to', str(seg[1]), '-i', path, '-ac', '1', sub], check=True)
        path = sub
    aw, at = align(path, text_for_align)
    mapped, idx = map_times(ours, aw, at, with_idx=True)
    s, e, rel = clip_from(ours, mapped, pad_a=0.12, pad_b=0.7)
    js = [j for j in idx if j is not None]
    # boshidagi kirish so'zlari kesiladi; duo yozuv oxirigacha bo'lsa — oxirini kesmaymiz (so'nggi bo'g'in yo'qolmasin)
    if js and max(js) >= len(aw) - 1:
        e = (duration(path) or e) + 0.01
    dst = f'{out_base}.mp3'
    cut(path, os.path.join(AUD, dst), s, e)
    return {"x": {"src": 'audio/' + dst, "t": rel, "who": who}}

# ---------- Asosiy ----------
def main():
    base = json.load(open(os.path.join(ROOT, 'data', 'base.json'), encoding='utf-8'))
    for f in glob.glob(os.path.join(AUD, '*.mp3')): os.remove(f)
    out = []
    for e in base:
        log(f"#{e['id']} {e['title']}")
        if e.get('quran'):
            # Butun oyatlar: matn quran.com'dan, har oyat — alohida qism
            words_all, parts, tj = [], [], {}
            for a, b in e['quran']:
                ch, v1 = map(int, a.split(':')); _, v2 = map(int, b.split(':'))
                for v in range(v1, v2 + 1):
                    key = f'{ch}:{v}'
                    ws = verse_words(key)
                    w0 = len(words_all)
                    spoken = [w for w in ws if w.get('char_type_name') == 'word']
                    tjw = tajweed_words(key)
                    if tjw:
                        for k, t in enumerate(tjw): tj[str(w0 + k)] = t
                    words_all += [w['text_uthmani'] for w in spoken]
                    w1 = len(words_all) - 1
                    words_all.append('﴿' + str(v) + '﴾')  # oyat raqami (o'qilmaydi)
                    files = quran_part([w.get('text_imlaei') or w['text_uthmani'] for w in spoken], key, f"d{e['id']}_{v}")
                    parts.append({"w": [w0, w1], "files": files} if files else {"w": [w0, w1]})
            e['ar'] = ' '.join(words_all)
            e['parts'] = parts
            if tj: e['tj'] = tj
            e.pop('quran', None)
            out.append(e); continue
        ours_all = toks(e['ar'])
        new_parts, tj = [], {}
        for pi, p in enumerate(e['parts']):
            src = p.get('src'); w0, w1 = p['w']
            ours = ours_all[w0:w1 + 1]
            np = {"w": [w0, w1]}
            try:
                if src and 'q' in src:
                    # Qur'on so'zlariga tajvid ranglari (bizning so'z ↔ oyat so'zi)
                    tjw = tajweed_words(src['q'])
                    if tjw:
                        qws = [w for w in verse_words(src['q']) if w.get('char_type_name') == 'word']
                        _, qi = map_times(ours, [w.get('text_imlaei') or w['text_uthmani'] for w in qws], list(range(len(qws))), with_idx=True)
                        for i, j in enumerate(qi):
                            if j is not None: tj[str(w0 + i)] = tjw[j]
                    files = quran_part(ours, src['q'], f"d{e['id']}_{pi}")
                    if files: np['files'] = files
                elif src and 'h' in src:
                    h = HISN[int(src['h'])]
                    np['files'] = single_part(ours, h['AUDIO'], clean_hisn(h['ARABIC_TEXT']), f"d{e['id']}_{pi}", '«Hisnul Muslim» yozuvi')
                elif src and 'url' in src:
                    np['files'] = single_part(ours, src['url'], ' '.join(ours), f"d{e['id']}_{pi}", src.get('who', ''), src.get('seg'))
            except Exception as ex:
                log(f'   ! qism {pi}: {ex}')
                traceback.print_exc()
            if src and 'files' not in np: log(f'   → qism {pi} TTS bilan o‘qiladi')
            new_parts.append(np)
        e['parts'] = new_parts
        if tj: e['tj'] = tj
        out.append(e)
    json.dump(out, open(os.path.join(ASSETS, 'duas.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    have = sum(1 for e in out if any(p.get('files') for p in e['parts']))
    log(f'TAYYOR: {len(out)} ta duo, {have} tasida qori ovozi.')
    open(os.path.join(ROOT, 'data', 'audio_report.txt'), 'w', encoding='utf-8').write('\n'.join(REPORT))

if __name__ == '__main__':
    main()
