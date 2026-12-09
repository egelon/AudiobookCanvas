"""Random token soup through the normalizer / normalize_text / text_to_ipa (no model).
usage: gen_fuzz.py WHEEL_DIR OUT_JSON N"""
import json
import random
import sys
import unicodedata

sys.path.insert(0, sys.argv[1])
from bgmtts2.frontend import normalize as N  # noqa: E402
from bgmtts2.frontend.text import normalize_text, text_to_ipa  # noqa: E402

rng = random.Random(1234)
WORDS = ('къща дърво вратата Иван Мария стоте години часа лева евро град село улица брат сестра ябълка щъркел '
         'джоб дзифт мъжът жената тя той те ние глава част том век клас през в във от до след преди около на за '
         'с със към много малко радио фото многоетажна старомодна видеоклип ала-бала по-хубаво най-добре '
         'ѝ ѐ Ѝва вѐче да̀ мъ̀жът муз+ика с+ъдба').split()
LATIN = 'Microsoft Word iPhone MacBook PlayStation5 NASA BBC IBM OK WiFi PDF MP3 the cat Hello STOP XL USB HTML5 A4 B2 CamelCase hello\'s'.split()
ACR = 'НАТО ЕС БАН ДДС УНСС СУ ТУ БНТ МВР БГ ОК КЗП ЦСКА БДЖ РЗИ НЗОК АЕЦ'.split()
ROMAN = 'I II III IV V VI IX X XI XIV XIX XX XXI ХХ ХIX'.split()
UNITS = ['%', 'лв.', 'лв', '€', 'евро', '$', 'км', 'кг', 'м', 'см', 'мм', 'г.', 'ч.', 'мин.', '°C', '°', 'млн.',
         'млрд.', 'м²', 'м2', 'кв. м.', 'кв.м', 'км/ч', 'km/h', 'м/с', 'л', 'мл', 'гр.', 'мг', 'ха', 'дка', 'кВт',
         'kWh', 'сек.']
ABBR = 'т.е. т.нар. и т.н. и др. пр.н.е. сл.Хр. пр.Хр. д-р проф. доц. инж. ул. бул. гр. с. обл. хил. вкл. напр. стр. чл. ал. ет. ап. бл. вх. №'.split()
PUN = list('.,!?;:—–-…"„“”«»()[]\'’/+=@#*&') + ['...', ' - ', ' — ']
MONTHS = 'януари февруари март април май юни юли август септември октомври ноември декември'.split()


def number():
    k = rng.random()
    if k < 0.3:
        return str(rng.randint(0, 99))
    if k < 0.5:
        return str(rng.randint(100, 99999))
    if k < 0.6:
        return f'{rng.randint(1, 999)} {rng.randint(0, 999):03d}'
    if k < 0.75:
        return f'{rng.randint(0, 999)}{rng.choice(",.")}{rng.randint(0, 999):0{rng.randint(1, 3)}d}'
    if k < 0.85:
        return f'{rng.randint(1, 31)}.{rng.randint(1, 13)}.{rng.randint(1800, 2099)}'
    if k < 0.9:
        return f'{rng.randint(0, 25)}:{rng.randint(0, 61):02d}'
    if k < 0.95:
        return f'{rng.randint(1, 120)}-{rng.choice(["ти", "ви", "ри", "ия", "ият", "та", "то", "ни", "ния", "те", "а"])}'
    return rng.choice(['0888 123 456', '+359 2 987 6543', '0898765432', '02/123-4567', '1+1', '2=2'])


def token():
    k = rng.random()
    if k < 0.35:
        return rng.choice(WORDS)
    if k < 0.55:
        return number()
    if k < 0.62:
        return number() + rng.choice(['', ' ']) + rng.choice(UNITS)
    if k < 0.67:
        return rng.choice(LATIN)
    if k < 0.72:
        return rng.choice(ACR)
    if k < 0.77:
        return rng.choice(ROMAN)
    if k < 0.82:
        return rng.choice(ABBR)
    if k < 0.86:
        return f'{rng.randint(1, 31)} {rng.choice(MONTHS)}' + rng.choice(['', f' {rng.randint(1900, 2030)}', f' {rng.randint(1900, 2030)} г.'])
    return rng.choice(PUN)


def safe(fn):
    try:
        return {'ok': fn()}
    except BaseException as e:
        return {'error': type(e).__name__}


cases = []
for _ in range(int(sys.argv[3])):
    toks = [token() for _ in range(rng.randint(1, 12))]
    text = ''
    for t in toks:
        text += t + rng.choice([' ', ' ', ' ', '', ' ', '  ', '\n'])
    text = text.strip() if rng.random() < 0.8 else text
    if rng.random() < 0.3:
        text = text[0].upper() + text[1:] if text else text
    c = {'text': text,
         'expand': safe(lambda: N.expand(unicodedata.normalize('NFC', text))),
         'normtext': safe(lambda: normalize_text(text, stress=True, mark='grave', stress_fn=lambda w: None)),
         'ipa': safe(lambda: text_to_ipa(text)),
         'alone': safe(lambda: N.alone_text(text))}
    cases.append(c)
json.dump({'cases': cases}, open(sys.argv[2], 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
errs = {}
for c in cases:
    for k in ('expand', 'normtext', 'ipa'):
        if 'error' in c[k]:
            errs[(k, c[k]['error'])] = errs.get((k, c[k]['error']), 0) + 1
print(len(cases), 'cases; python errors:', errs)
