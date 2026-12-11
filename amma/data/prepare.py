"""Amma pora (78–114-suralar) ma'lumotlarini tayyorlaydi (GitHub Actions'da ishlaydi).

Natija (amma/src/main/assets):
  quran.json       — suralar, oyatlar, so'zlar (uthmoniy + tajvid belgisi + oddiy imlo), tarjima, Minshoviy vaqtlari
  audio/{ch}.mp3   — Minshoviy (murattal) qiroati, har sura bitta fayl
  fonts/quran.ttf  — Amiri Quran shrifti (OFL)
"""
import json, os, re, subprocess, sys, time, html
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, 'src', 'main', 'assets')
TMP = '/tmp/amma'
os.makedirs(os.path.join(ASSETS, 'audio'), exist_ok=True)
os.makedirs(os.path.join(ASSETS, 'fonts'), exist_ok=True)
os.makedirs(TMP, exist_ok=True)
API = 'https://api.quran.com/api/v4'
QDC = 'https://api.qurancdn.com/api/qdc'
UA = {'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36'}
REPORT = []


def log(*a):
    s = ' '.join(str(x) for x in a)
    print(s, flush=True)
    REPORT.append(s)


def get(url, tries=4):
    for i in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
                return json.loads(r.read().decode('utf-8'))
        except Exception as e:
            if i == tries - 1:
                raise
            print('retry', url, e)
            time.sleep(2 + i * 3)


def download(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 10000:
        return path
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=180) as r, open(path, 'wb') as f:
        f.write(r.read())
    return path


# ---------- Tajvid matnini so'zlarga bo'lish ----------
TAG = re.compile(r'(<[^>]+>)')


def tajweed_words(markup):
    """'<tajweed class=x>..</tajweed> ...' ni so'zlarga bo'ladi; har so'z — [[class|None, text], ...]"""
    markup = re.sub(r'<span class=end>.*?</span>', '', markup)
    words, cur, stack = [], [], []
    for tok in TAG.split(markup):
        if not tok:
            continue
        if tok.startswith('<'):
            m = re.match(r'<(tajweed|span)\s+class=["\']?([\w-]+)', tok)
            if m:
                stack.append(m.group(2))
            elif tok.startswith('</'):
                if stack:
                    stack.pop()
            continue
        text = html.unescape(tok)
        cls = stack[-1] if stack else None
        parts = re.split(r'(\s+)', text)
        for p in parts:
            if not p:
                continue
            if p.isspace():
                if cur:
                    words.append(cur)
                    cur = []
                continue
            cur.append([cls, p])
    if cur:
        words.append(cur)
    # sajda belgisi (۩) kabi harfsiz bo'laklar alohida so'z emas
    return [w for w in words if re.search('[\u0621-\u064A\u0671]', plain(w))]


def plain(segs):
    return ''.join(t for _, t in segs)


# ---------- Minshoviy ----------
def find_minshawi():
    """[(api, id), ...] — avval QDC, keyin v4 ro'yxatidan murattal Minshoviy"""
    found = []
    for api, url in (('qdc', f'{QDC}/audio/reciters?locale=en'), ('v4', f'{API}/resources/chapter_reciters?language=en')):
        try:
            rs = get(url).get('reciters', [])
        except Exception as e:
            log(api, 'reciters xato:', e)
            continue
        for r in rs:
            st = r.get('style')
            st = st.get('name', '') if isinstance(st, dict) else str(st or '')
            n = ' '.join(str(x) for x in (r.get('name'), (r.get('translated_name') or {}).get('name') if isinstance(r.get('translated_name'), dict) else '', st))
            if 'minsh' in n.lower():
                log(f'  {api} reciter {r.get("id")}: {n}')
                if 'mujaw' not in n.lower():
                    found.append((api, r['id']))
    return found


def chapter_audio(cands, ch):
    """(audio_url, [{verse_key, from, to, segments:[[w, s, e]]}]) — ms, fayl boshidan"""
    tries = []
    for api, rid in cands:
        tries.append(f'{QDC}/audio/reciters/{rid}/audio_files?chapter={ch}&segments=true' if api == 'qdc'
                     else f'{API}/chapter_recitations/{rid}/{ch}?segments=true')
    for u in tries:
        try:
            d = get(u)
        except Exception as e:
            log('  audio api xato', u, e)
            continue
        af = d.get('audio_files') or d.get('audio_file')
        if isinstance(af, list):
            af = af[0] if af else None
        if not af:
            continue
        url = af.get('audio_url')
        ts = af.get('verse_timings') or af.get('timestamps') or []
        out = []
        for t in ts:
            frm = t.get('timestamp_from')
            to = t.get('timestamp_to')
            segs = t.get('segments') or []
            segs = [s for s in segs if isinstance(s, list) and len(s) >= 3]
            out.append({'key': t.get('verse_key'), 'from': frm, 'to': to, 'segs': [[int(s[0]), s[1], s[2]] for s in segs]})
        if url and out:
            if not any(o['segs'] for o in out):
                log('  so\'z vaqtlari yo\'q:', u)
            return url, out
    return None, []


def main():
    # Shrift
    try:
        download('https://github.com/google/fonts/raw/main/ofl/amiriquran/AmiriQuran-Regular.ttf',
                 os.path.join(ASSETS, 'fonts', 'quran.ttf'))
        log('Shrift: Amiri Quran')
    except Exception as e:
        log('Shrift yuklanmadi:', e)

    # Tarjima (o'zbekcha, lotin)
    tr_id = None
    try:
        trs = get(f'{API}/resources/translations')['translations']
        uz = [t for t in trs if (t.get('language_name') or '').lower() == 'uzbek']
        for t in uz:
            log('  uz tarjima:', t['id'], t.get('name'), t.get('author_name'))
        # Lotin yozuvidagi Muhammad Sodiq tarjimasini afzal ko'ramiz
        pick = [t for t in uz if 'sodiq' in (t.get('name', '') + t.get('author_name', '')).lower()] or uz
        if pick:
            tr_id = pick[0]['id']
            log('Tarjima:', tr_id, pick[0].get('name'))
    except Exception as e:
        log('Tarjimalar ro\'yxati xato:', e)

    rid = find_minshawi()
    log('Minshoviy manbalari:', rid)
    chapters = {c['id']: c for c in get(f'{API}/chapters?language=uz')['chapters']}
    out = {'reciter': 'Muhammad Siddiq al-Minshawi (murattal)', 'suras': []}
    total_dur = 0
    for ch in range(78, 115):
        c = chapters[ch]
        q = f'?words=true&word_fields=text_uthmani,text_imlaei&fields=text_uthmani_tajweed,text_imlaei&per_page=300'
        if tr_id:
            q += f'&translations={tr_id}'
        vs = get(f'{API}/verses/by_chapter/{ch}{q}')['verses']
        ayahs = []
        for v in vs:
            ws = [w for w in v['words'] if w.get('char_type_name') == 'word']
            tj = tajweed_words(v.get('text_uthmani_tajweed') or '')
            if len(tj) != len(ws):
                log(f'  {v["verse_key"]}: tajvid so\'zlari {len(tj)} != {len(ws)} — oddiy matn ishlatiladi')
                tj = [[[None, w['text_uthmani']]] for w in ws]
            words = []
            for w, t in zip(ws, tj):
                words.append({'t': t, 'i': w.get('text_imlaei') or w['text_uthmani']})
            tr = ''
            if v.get('translations'):
                tr = re.sub(r'<sup[^>]*>.*?</sup>', '', v['translations'][0].get('text', ''))
                tr = html.unescape(re.sub(r'<[^>]+>', '', tr)).strip()
            ayahs.append({'n': v['verse_number'], 'w': words, 'tr': tr})
        sura = {'n': ch, 'ar': c['name_arabic'], 'name': c.get('translated_name', {}).get('name') or c['name_simple'],
                'simple': c['name_simple'], 'place': c.get('revelation_place'), 'ayahs': ayahs, 'audio': None}

        # Ovoz
        if rid:
            url, ts = chapter_audio(rid, ch)
            if url:
                if url.startswith('//'):
                    url = 'https:' + url
                src = download(url, os.path.join(TMP, f'{ch}.src.mp3'))
                dst = os.path.join(ASSETS, 'audio', f'{ch}.mp3')
                subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', src, '-ac', '1', '-ar', '32000', '-b:a', '48k', dst], check=True)
                dur = float(subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', dst],
                                           capture_output=True, text=True).stdout.strip() or 0)
                total_dur += dur
                times = {}
                for t in ts:
                    n = int(str(t['key']).split(':')[1])
                    frm, to = t['from'] or 0, t['to'] or 0
                    segs = t['segs']
                    # Ba'zi manbalarda so'z vaqtlari oyat boshidan hisoblanadi
                    if segs and frm > 1000 and max(s[2] for s in segs) <= (to - frm) + 1500:
                        segs = [[s[0], s[1] + frm, s[2] + frm] for s in segs]
                    times[n] = {'a': [round(frm / 1000, 3), round(to / 1000, 3)],
                                'w': {s[0]: [round(s[1] / 1000, 3), round(s[2] / 1000, 3)] for s in segs}}
                for a in ayahs:
                    t = times.get(a['n'])
                    if not t:
                        continue
                    a['a'] = t['a']
                    nw = len(a['w'])
                    a['wt'] = [t['w'].get(i + 1) for i in range(nw)]
                    if sum(1 for x in a['wt'] if x) < nw * 0.5:
                        a.pop('wt')
                sura['audio'] = f'audio/{ch}.mp3'
                miss = sum(1 for a in ayahs if 'a' not in a)
                log(f'{ch} {c["name_simple"]}: {len(ayahs)} oyat, ovoz {dur:.0f}s, vaqtsiz oyat {miss}, so\'z vaqti {sum(1 for a in ayahs if "wt" in a)}')
            else:
                log(f'{ch}: ovoz topilmadi')
        out['suras'].append(sura)

    json.dump(out, open(os.path.join(ASSETS, 'quran.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    log(f'TAYYOR: {len(out["suras"])} sura, ovoz jami {total_dur / 60:.1f} daqiqa')
    open(os.path.join(ROOT, 'data', 'report.txt'), 'w', encoding='utf-8').write('\n'.join(REPORT) + '\n')


if __name__ == '__main__':
    main()
