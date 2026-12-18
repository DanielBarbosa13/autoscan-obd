"""Gera a base de códigos de falha do app (pasta dtc/).

Fontes:
  - OBDex (github.com/foerbsnavi/obdex), dados CC0: 9.533 códigos genéricos SAE J2012
    com causas, sintomas, dificuldade e tempo de reparo.
  - autodiag2/database (github.com/autodiag2/database), ODbL 1.0 / DbCL 1.0:
    códigos de fabricante (P1, B1, C1, U1...) por marca.

Uso: python3 tools/gerar_dtc.py <pasta obdex/data/generic> <ad_database.sqlite>
Os títulos são traduzidos por regras (tools/traduz_dtc.py). Causas e sintomas em
português escritos à mão para os códigos mais comuns ficam em tools/dtc_pt.txt;
nos demais, ficam em inglês (o app oferece o botão Traduzir).
"""
import glob
import json
import os
import re
import sqlite3
import sys

import yaml

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from traduz_dtc import traduz, comp  # noqa: E402

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAIDA = os.path.join(RAIZ, 'dtc')
LIK = {'high': 'h', 'medium': 'm', 'low': 'l'}
DIF = {'easy': 0, 'medium': 1, 'hard': 2, 'expert': 3}

# marcas do autodiag2 -> nome do arquivo (o app liga a marca FIPE a esse nome)
MARCAS = {'toyota': 'toyota', 'lexus': 'toyota', 'chevrolet': 'gm', 'gmc': 'gm', 'cadillac': 'gm', 'saab': 'saab',
          'fiat': 'fiat', 'chrysler': 'stellantis', 'dodge': 'stellantis', 'jeep': 'stellantis', 'ram': 'stellantis',
          'volkswagen': 'vw', 'audi': 'vw', 'hyundai': 'hyundai', 'kia': 'kia', 'honda': 'honda', 'acura': 'honda',
          'ford': 'ford', 'nissan': 'nissan', 'infiniti': 'nissan', 'mitsubishi': 'mitsubishi', 'mazda': 'mazda',
          'subaru': 'subaru', 'bmw': 'bmw', 'jaguar': 'jaguar'}


def comp_id(cid):
    m = re.search(r'_?(?:bank|b)(\d)_?(?:sensor|s)(\d)$', cid)
    if m:
        return comp_id(cid[:m.start()]) + f' (banco {m[1]} sensor {m[2]})'
    return comp(' '.join(w.capitalize() if not re.match(r'^[a-z]\d|^\d', w) else w.upper() for w in cid.split('_')))


def main(dir_obdex, sqlite_path):
    os.makedirs(SAIDA, exist_ok=True)
    pt = {}
    for linha in open(os.path.join(os.path.dirname(__file__), 'dtc_pt.txt'), encoding='utf-8'):
        if not linha.strip() or linha.startswith('#'):
            continue
        cod, resto = linha.rstrip('\n').split('|', 1)
        ca, si = resto.split(' ## ')
        pt[cod] = ([[x.strip()[0], x.strip()[2:]] for x in ca.split(';;')], [x.strip() for x in si.split(';;')])

    todos = []
    for f in sorted(glob.glob(os.path.join(dir_obdex, '*.yaml'))):
        todos += yaml.safe_load(open(f, encoding='utf-8'))
    G, D = {}, {}
    for c in todos:
        code = c['code']
        fl = c.get('flags', {})
        rp = c.get('repair', {})
        bits = (1 if fl.get('mil') else 0) | (2 if fl.get('emissions_relevant') else 0) | \
               (4 if fl.get('limp_mode_possible') else 0) | (8 if fl.get('drive_cycle_required') else 0) | \
               (16 if rp.get('diy_possible') else 0)
        G[code] = [traduz(c['title']['en']), bits, DIF.get(rp.get('difficulty'), -1)]
        det = {
            't': c['title']['en'],
            'a': list(dict.fromkeys(comp_id(x) for x in c.get('affected_components', [])))[:6],
            'c': [[LIK.get(x.get('likelihood'), 'm'), x['label']['en']] for x in c.get('common_causes', [])],
            's': [x['en'] for x in c.get('symptoms', [])],
            'h': rp.get('estimated_hours'),
            'r': c.get('related_codes', [])[:6],
        }
        if code in pt:
            det['cp'], det['sp'] = pt[code]
        D.setdefault(code[:3], {})[code] = det

    db = sqlite3.connect(sqlite_path)
    rows = db.execute("""select e.model, d.code, d.definition from ad_dtc d join ad_ecu e on e.id = d.ecu_id
                         join ad_manufacturer m on m.id = e.manufacturer_id where m.name = 'generic'""").fetchall()
    M = {}
    extra = 0
    for model, code, defin in rows:
        defin = (defin or '').strip()
        if not defin or 'Reserved' in defin or not re.match(r'^[PCBU][0-9A-F]{4}$', code or ''):
            continue
        if model.startswith('saej2012'):
            if code not in G:
                G[code] = [traduz(defin), 0, -1]
                extra += 1
            continue
        arq = MARCAS.get(model.lower())
        if not arq:
            continue
        if code in G and code[1] == '0':
            continue
        m = M.setdefault(arq, {})
        t = traduz(defin)
        if code in m and t not in m[code].split(' / '):
            if m[code].count(' / ') < 1:
                m[code] += ' / ' + t
        else:
            m.setdefault(code, t)

    json.dump({'v': 1, 'g': G, 'mk': sorted(M)}, open(os.path.join(SAIDA, 'g.json'), 'w', encoding='utf-8'),
              ensure_ascii=False, separators=(',', ':'))
    for k, v in D.items():
        json.dump(v, open(os.path.join(SAIDA, f'd-{k}.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    for k, v in M.items():
        json.dump(v, open(os.path.join(SAIDA, f'm-{k}.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    print(len(G), 'genéricos (', extra, 'só do autodiag2 )', len(D), 'arquivos de detalhe',
          {k: len(v) for k, v in M.items()})


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
