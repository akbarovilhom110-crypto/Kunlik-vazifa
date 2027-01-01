import sys
# -*- coding: utf-8 -*-
"""Barcha duolarni bitta base.json ga yig'adi va har biri uchun ovoz qismlarini belgilaydi.

Qism (part) — duo matnining bir bo'lagi va uning manbasi:
  {"h": 157}          — «Hisnul Muslim» yozuvi (hisnmuslim.com), CI'da kerakli joyi kesib olinadi
  {"q": "2:286"}      — Qur'on oyati (quran.com, so'z vaqtlari bilan), faqat duo qismi kesiladi
  {"url": ..., "who": ...} — boshqa ochiq mp3
Belgilanmagan bo'laklar telefonning TTS ovozida o'qiladi.
"""
import json, os, re, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from new_duas import NEW

OLD = json.load(open(os.path.join(HERE, 'old_duas.json'), encoding='utf-8'))

# ---------- Eski matnlarga tuzatishlar (foydalanuvchi so'rovi) ----------
j = OLD[0]  # Janoza: «Hisnul Muslim»dagi qo'shimcha qism
if 'تُضِلَّنَا' not in j['ar']:
    j['ar'] = j['ar'].rstrip() + ' اَللَّهُمَّ لَا تَحْرِمْنَا أَجْرَهُ، وَلَا تُضِلَّنَا بَعْدَهُ.'
    j['tr'] = j['tr'].rstrip() + ' Аллоҳумма ла таҳримна ажроҳу, ва ла тузиллана баъдаҳ.'
    j['tarjima'] = j['tarjima'].rstrip().rstrip('».') + '. Allohim, bizni uning ajridan mahrum qilma va undan keyin bizni yo‘ldan ozdirma».'

n = OLD[6]  # Namoz oxiri: «Hisnul Muslim»dagi tartib — avval qabr azobi, keyin jahannam azobi
n['ar'] = 'اَللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنْ عَذَابِ الْقَبْرِ، وَمِنْ عَذَابِ جَهَنَّمَ، وَمِنْ فِتْنَةِ الْمَحْيَا وَالْمَمَاتِ، وَمِنْ شَرِّ فِتْنَةِ الْمَسِيحِ الدَّجَّالِ.'
n['tr'] = 'Аллоҳумма инний аъузу бика мин ъазабил-қобр, ва мин ъазаби жаҳаннам, ва мин фитнатил-маҳя вал-мамат, ва мин шарри фитнатил-масиҳид-дажжал.'
n['tarjima'] = '«Allohim, Sendan qabr azobidan, jahannam azobidan, hayot va mamot fitnasidan hamda Masih Dajjol fitnasining yomonligidan panoh so‘rayman».'

u = OLD[5]  # Uxlash: «Hisnul Muslim» va qori yozuvidagi tartib
u['ar'] = 'اَللَّهُمَّ أَسْلَمْتُ نَفْسِي إِلَيْكَ، وَفَوَّضْتُ أَمْرِي إِلَيْكَ، وَوَجَّهْتُ وَجْهِي إِلَيْكَ، وَأَلْجَأْتُ ظَهْرِي إِلَيْكَ، رَغْبَةً وَرَهْبَةً إِلَيْكَ، لَا مَلْجَأَ وَلَا مَنْجَا مِنْكَ إِلَّا إِلَيْكَ، آمَنْتُ بِكِتَابِكَ الَّذِي أَنْزَلْتَ، وَبِنَبِيِّكَ الَّذِي أَرْسَلْتَ.'
u['tr'] = 'Аллоҳумма асламту нафсий илайка, ва фаввазту амрий илайка, ва важжаҳту важҳий илайка, ва алжаъту зоҳрий илайка, роғбатан ва роҳбатан илайка, ла малжаъа ва ла манжа минка илла илайка, аманту бикитабикаллазий анзалта, ва бинабиййикаллазий арсалта.'
u['tarjima'] = '«Allohim, o‘zimni Senga taslim qildim, ishimni Senga havola qildim, yuzimni Sen tomonga qaratdim, umid qilgan va qo‘rqqan holda Senga suyandim. Sendan qochishga va najot topishga huzuringdan boshqa joy yo‘q. Tushirgan kitobingga va yuborgan Payg‘ambaringga iymon keltirdim».'

# Alloh muhabbati: qori videoda «وَمَالِي» bilan o'qigan — matn yozuvga moslandi
for f in OLD:
    if f['title'] == 'Alloh muhabbatini so‘rash duosi':
        f['ar'] = f['ar'].replace('مِنْ نَفْسِي، وَأَهْلِي،', 'مِنْ نَفْسِي، وَمَالِي، وَأَهْلِي،')
        f['tr'] = f['tr'].replace('мин нафсий ва аҳлий', 'мин нафсий ва малий ва аҳлий')
        f['tarjima'] = f['tarjima'].replace('o‘z nafsimdan, ahlimdan', 'o‘z nafsimdan, molimdan, ahlimdan')

# Salotul-Fotih: domla videoda «صَلَّى اللَّهُ عَلَيْهِ» ni o'qimagan — matn yozuvga moslandi
for f in OLD:
    if 'Fotih' in f['title']:
        f['ar'] = f['ar'].replace('الْمُسْتَقِيمِ، صَلَّى اللَّهُ عَلَيْهِ وَعَلَى', 'الْمُسْتَقِيمِ، وَعَلَى')
        f['tr'] = f['tr'].replace('мустақийм, соллаллоҳу ъалайҳи ва ъала', 'мустақийм, ва ъала')
        f['tarjima'] = f['tarjima'].replace('yog‘dirgin. U zotga, oilasi va sahobalariga buyuk qadr-qimmatiga munosib ravishda Allohning salovoti bo‘lsin».',
            'yog‘dirgin, oilasi va sahobalariga ham — uning buyuk qadr-qimmatiga munosib ravishda».')

for d in OLD:
    d['sec'] = 'Asosiy duolar'

# ---------- Ovoz qismlari ----------
FATIH = {"url": "file:src_audio/salatul_fatih.mp3", "who": "Siz yuborgan video (oxirgi qismi)"}
AUDIO = {
    'Janoza namozida o‘qiladigan duo': [('*', {"h": 157})],
    'Salotul-Fotih (Fotih salovoti)': [('*', FATIH)],
    'Mezbon haqiga duo': [('*', {"h": 182})],
    'Hamma duolarni jamlagan zikr': [('*', {"url": "file:src_audio/ai/ai_47_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'G‘azab kelganda o‘qiladigan duo': [('*', {"url": "file:src_audio/ai/ai_46_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Zam-zam suvini ichganda o‘qiladigan duo': [('*', {"url": "file:src_audio/ai/ai_45_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Duolar oxirida o‘qiladigan salovot': [('*', {"url": "file:src_audio/ai/ai_42_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Foydali ilm va qalblar sobitligi duosi': [('*', {"url": "file:src_audio/ai/ai_37_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Dinda fiqh, ilm va rizq ziyodaligi duosi': [('*', {"url": "file:src_audio/ai/ai_36_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Dinimizni salomat qil va iymon bilan ketish duosi': [('*', {"url": "file:src_audio/ai/ai_35_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Namozimizni va ibodatlarimizni qabul et duosi': [('*', {"url": "file:src_audio/ai/ai_33_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    '«Robbana taqabbal minna» duosi': [('*', {"url": "file:src_audio/ai/ai_32_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Hamd va salovot bilan boshlanadigan duo': [('*', {"url": "file:src_audio/ai/ai_31_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Umrning eng yaxshisi duosi': [('*', {"url": "file:src_audio/ai/ai_30_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Gunohlar mag‘firati va yaxshi xulq duosi': [('*', {"url": "file:src_audio/ai/ai_29_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    '«Allohumma Robbana va Robba kulli shay’» duosi': [('*', {"url": "file:src_audio/ai/ai_27_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Dinim va dunyoim isloh bo‘lishi duosi': [('*', {"url": "file:src_audio/ai/ai_26_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Qur’oni karim xatmini boshlashdan oldin o‘qiladigan duo': [('*', {"url": "file:src_audio/ai/ai_24_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Payg‘ambarimizni (s.a.v.) tushda ko‘rish uchun salovot': [('*', {"url": "file:src_audio/ai/ai_23_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Juma namozidan so‘ng o‘qiladigan duo': [('*', {"url": "file:src_audio/ai/ai_22_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Ona haqiga duo': [('*', {"url": "file:src_audio/ai/ai_48.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Iymon bilan ketish duosi': [('*', {"url": "file:src_audio/ai/ai_16.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Ota haqiga duo': [('*', {"url": "file:src_audio/ai/ai_17.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Dunyo va oxiratni jamlagan duo': [('*', {"url": "file:src_audio/ai/ai_20.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Buyuk Nur duosi': [('*', {"url": "file:src_audio/ai/ai_21.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    'Payg‘ambarimiz (s.a.v.) sevgan salovot': [('*', {"url": "file:src_audio/a30148.mp3", "who": "Siz yuborgan yozuv"})],
    'O‘qish va yodlashdan oldin duo': [('*', {"url": "file:src_audio/v3637.mp3", "seg": [1.24, 14.73], "who": "Siz yuborgan video (musiqasiz)"})],
    'Alloh muhabbatini so‘rash duosi': [('*', {"url": "file:src_audio/v3126.mp3", "who": "Siz yuborgan video yozuvi"})],
    'Juma kuni asrdan keyin o‘qiladigan salovot': [('*', {"url": "file:src_audio/v3232.mp3", "seg": [7.02, 14.72], "who": "Siz yuborgan video (domla o‘qigan)"})],
    'Hidoyat, taqvo, poklik va behojatlik duosi': [('*', {"url": "https://media.dorar.net/1776313661.mp3", "seg": [197.7, 203.6], "who": "Dorar.net (ad-Durar as-Saniyya) yozuvi"})],
    'Yangi manzilga tushganda o‘qiladigan duo': [('*', {"q": "23:29"})],
    'Uxlashdan oldin o‘qiladigan duo (1)': [('*', {"h": 111})],
    'Namoz oxirida o‘qiladigan duo': [('*', {"h": 55})],
    'Yangi kiyim kiyganda o‘qiladigan duo': [('*', {"h": 5})],
    'Ilm va xotira uchun duo': [('*', {"q": "2:32"})],
    'Yaxshilikka muhtojlik duosi': [('*', {"q": "28:24"})],
    'Jannatda Alloh jamolini ko‘rish duosi': [('*', {"url": "file:src_audio/v3233.mp3", "who": "Siz yuborgan video yozuvi"})],
    'Ismi A’zam duosi': [('*', {"h": 65})],
    'Qarzdan qutulish va kambag‘allikdan panoh so‘rab (uxlashdan oldin) o‘qiladigan duo': [('*', {"h": 107})],
    'Bomdoddan keyin o‘qiladigan istig‘for': [('*', {"url": "file:src_audio/v3148.mp3", "seg": [18.0, 30.4], "who": "Miftohiddin domla (siz yuborgan video)"})],
    'Muoz (r.a.)ga vasiyat qilingan duo': [('*', {"h": 59})],
    'G‘am-tashvish ketishi uchun duo': [('*', {"h": 120})],
    'Bir ish og‘irlik qilganida o‘qiladigan duo': [('*', {"h": 139})],
    '«Robbana la tuoxizna» duosi': [
        ('رَبَّنَا لَا تُؤَاخِذْنَا إِنْ نَسِينَا أَوْ أَخْطَأْنَا، رَبَّنَا وَلَا تَحْمِلْ عَلَيْنَا إِصْرًا كَمَا حَمَلْتَهُ عَلَى الَّذِينَ مِنْ قَبْلِنَا، رَبَّنَا وَلَا تُحَمِّلْنَا مَا لَا طَاقَةَ لَنَا بِهِ، وَاعْفُ عَنَّا وَاغْفِرْ لَنَا وَارْحَمْنَا، أَنْتَ مَوْلَانَا فَانْصُرْنَا عَلَى الْقَوْمِ الْكَافِرِينَ.', {"q": "2:286"}),
        ('رَبِّ أَدْخِلْنِي مُدْخَلَ صِدْقٍ وَأَخْرِجْنِي مُخْرَجَ صِدْقٍ وَاجْعَلْ لِي مِنْ لَدُنْكَ سُلْطَانًا نَصِيرًا.', {"q": "17:80"}),
        ('رَبَّنَا أَتْمِمْ لَنَا نُورَنَا وَاغْفِرْ لَنَا إِنَّكَ عَلَى كُلِّ شَيْءٍ قَدِيرٌ.', {"q": "66:8"})],
    'Shahodat, ota-ona va avlod uchun duo': [
        ('اَللَّهُمَّ ارْزُقْنِي شَهَادَةً فِي سَبِيلِكَ، وَاجْعَلْ مَوْتِي فِي بَلَدِ رَسُولِكَ صَلَّى اللهُ عَلَيْهِ وَسَلَّمَ.', {"url": "file:src_audio/ai/ai_39_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"}),
        ('رَبِّ ارْحَمْهُمَا كَمَا رَبَّيَانِي صَغِيرًا.', {"q": "17:24"}),
        ('رَبِّ أَوْزِعْنِي أَنْ أَشْكُرَ نِعْمَتَكَ الَّتِي أَنْعَمْتَ عَلَيَّ وَعَلَى وَالِدَيَّ وَأَنْ أَعْمَلَ صَالِحًا تَرْضَاهُ وَأَصْلِحْ لِي فِي ذُرِّيَّتِي إِنِّي تُبْتُ إِلَيْكَ وَإِنِّي مِنَ الْمُسْلِمِينَ.', {"q": "46:15"}),
        ('رَبَّنَا آمَنَّا فَاغْفِرْ لَنَا وَارْحَمْنَا وَأَنْتَ خَيْرُ الرَّاحِمِينَ.', {"q": "23:109"}),
        ('رَبَّنَا اغْفِرْ لَنَا وَلِإِخْوَانِنَا الَّذِينَ سَبَقُونَا بِالْإِيمَانِ وَلَا تَجْعَلْ فِي قُلُوبِنَا غِلًّا لِلَّذِينَ آمَنُوا رَبَّنَا إِنَّكَ رَءُوفٌ رَحِيمٌ.', {"q": "59:10"})],
    '«Robbana atina» va ota-ona uchun mag‘firat duosi': [
        ('رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً وَقِنَا عَذَابَ النَّارِ.', {"q": "2:201"}),
        ('اَللَّهُمَّ رَبَّنَا اغْفِرْ لِي وَلِوَالِدَيَّ وَلِلْمُؤْمِنِينَ يَوْمَ يَقُومُ الْحِسَابُ،', {"q": "14:41"}),
        ('بِرَحْمَتِكَ يَا أَرْحَمَ الرَّاحِمِينَ.', {"url": "file:src_audio/ai/ai_41_2.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    '«Robbana zolamna anfusana» duosi': [
        ('اَللَّهُمَّ رَبَّنَا ظَلَمْنَا أَنْفُسَنَا وَإِنْ لَمْ تَغْفِرْ لَنَا وَتَرْحَمْنَا لَنَكُونَنَّ مِنَ الْخَاسِرِينَ.', {"q": "7:23"}),
        ('اَللَّهُمَّ أَحْسِنْ عَاقِبَتَنَا فِي الْأُمُورِ كُلِّهَا، وَأَجِرْنَا مِنْ خِزْيِ الدُّنْيَا وَعَذَابِ الْآخِرَةِ. اَللَّهُمَّ أَعِنَّا عَلَى ذِكْرِكَ، وَشُكْرِكَ، وَحُسْنِ عِبَادَتِكَ.', {"url": "file:src_audio/ai/ai_34_1.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"})],
    '«Yo Mufattihal-abvob» duosi': [
        ('اَللَّهُمَّ يَا مُفَتِّحَ الْأَبْوَابِ افْتَحْ لَنَا خَيْرَ الْبَابِ. اَللَّهُمَّ إِنَّا نَسْتَعِينُكَ وَنَسْتَغْفِرُكَ وَنَسْتَهْدِيكَ. اَللَّهُمَّ إِنِّي أَسْأَلُكَ مُوجِبَاتِ رَحْمَتِكَ، وَعَزَائِمَ مَغْفِرَتِكَ، وَالسَّلَامَةَ مِنْ كُلِّ إِثْمٍ، وَالْغَنِيمَةَ مِنْ كُلِّ بِرٍّ، وَالْفَوْزَ بِالْجَنَّةِ، وَالنَّجَاةَ مِنَ النَّارِ.', {"url": "file:src_audio/ai/ai_38_0.mp3", "who": "Sun’iy ovoz (ElevenLabs) — qori yozuvi emas"}),
        ('رَبَّنَا لَا تُزِغْ قُلُوبَنَا بَعْدَ إِذْ هَدَيْتَنَا وَهَبْ لَنَا مِنْ لَدُنْكَ رَحْمَةً إِنَّكَ أَنْتَ الْوَهَّابُ.', {"q": "3:8"})],
}

def tokens(ar):
    """So'zlar va ularning matndagi joyi (belgilari bilan birga)."""
    return [(m.group(0), m.start(), m.end()) for m in re.finditer(r'\S+', ar)]

sys.path.insert(0, HERE)
from fazilat_extra import EXTRA as FAZ_EXTRA

out = []
for d in OLD + NEW:
    e = {k: d.get(k, '') for k in ('sec', 'title', 'ar', 'tr', 'tarjima', 'fazilat', 'manba')}
    if e['title'] in FAZ_EXTRA:
        e['fazilat'] = (e['fazilat'].strip() + '\n\n' if e['fazilat'].strip() else '') + FAZ_EXTRA[e['title']]
    if d.get('rep'): e['rep'] = d['rep']
    if d.get('q'):
        e['quran'] = d['q']   # matn va ovoz CI'da quran.com'dan to'ldiriladi
        e['parts'] = [{"w": [0, -1], "src": {"qr": d['q']}}]
        out.append(e); continue
    toks = tokens(e['ar'])
    parts = []
    pos = 0
    for text, src in AUDIO.get(e['title'], []):
        if text == '*':
            a, b = 0, len(e['ar'])
        else:
            a = e['ar'].find(text, pos)
            assert a >= 0, (e['title'], text[:30])
            b = a + len(text)
        w0 = next(i for i, t in enumerate(toks) if t[2] > a)
        w1 = max(i for i, t in enumerate(toks) if t[1] < b)
        parts.append({"w": [w0, w1], "src": src})
        pos = b
    # bo'sh joylar — TTS
    full, cur = [], 0
    for p in parts:
        if p['w'][0] > cur: full.append({"w": [cur, p['w'][0] - 1], "src": None})
        full.append(p); cur = p['w'][1] + 1
    if cur < len(toks): full.append({"w": [cur, len(toks) - 1], "src": None})
    e['parts'] = full
    out.append(e)

for i, e in enumerate(out): e['id'] = i + 1
json.dump(out, open(os.path.join(HERE, 'base.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
cov = sum(1 for e in out if any(p['src'] for p in e['parts']))
print(f"{len(out)} ta duo, {cov} tasida qori ovozi bor")
