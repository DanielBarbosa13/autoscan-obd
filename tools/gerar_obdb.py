"""Gera obdb.json: quais modelos têm leituras de fábrica no OBDb (github.com/OBDb, CC BY-SA 4.0).

O app baixa a lista de comandos do modelo direto do OBDb na hora (raw.githubusercontent.com)
e guarda no aparelho. Aqui só fica o índice: modelo FIPE -> repositório OBDb, quantos
comandos utilizáveis ele tem e os nomes das leituras traduzidos.

Uso: python3 tools/gerar_obdb.py <pasta com os repositórios OBDb clonados>
(os repositórios são achados testando nomes Marca-Modelo do catálogo com git ls-remote)
"""
import glob
import json
import os
import re
import sys
import unicodedata

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from traduz_dtc import comp  # noqa: E402

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ALIAS = {'gm - chevrolet': 'chevrolet', 'vw - volkswagen': 'volkswagen', 'kia motors': 'kia', 'citroen': 'citroen',
         'caoa chery': 'chery', 'caoa chery/chery': 'chery', 'great wall': 'gwm', 'land rover': 'land-rover',
         'alfa romeo': 'alfa-romeo', 'aston martin': 'aston-martin'}
# modelo da mesma marca usado como tentativa quando o carro não tem arquivo próprio
DOADOR = {'toyota': 'toyota-yaris', 'chevrolet': 'chevrolet-onix', 'volkswagen': 'volkswagen-polo',
          'hyundai': 'hyundai-hb20', 'ford': 'ford-ka', 'renault': 'renault-clio', 'nissan': 'nissan-versa'}


def nrm(s):
    return unicodedata.normalize('NFKD', s or '').encode('ascii', 'ignore').decode().lower().strip()


def usavel(c):
    k = list(c['cmd'])[0]
    return k in ('21', '22') and len(c.get('hdr', '')) == 3 and 'eax' not in c and not c.get('fcm1') and 'tst' not in c


def frase(n):
    # "Engine coolant temperature" -> "Engine Coolant Temperature" para o glossário
    return ' '.join(w if w.isupper() or not w[:1].isalpha() else w[:1].upper() + w[1:] for w in n.split(' '))


def main(pasta):
    R, nomes = {}, {}
    for d in sorted(os.listdir(pasta)):
        arqs = sorted(glob.glob(os.path.join(pasta, d, 'signalsets', 'v3', '*.json')))
        n = 0
        for f in arqs:
            for c in json.load(open(f, encoding='utf-8')).get('commands', []):
                if usavel(c):
                    n += 1
                    for s in c['signals']:
                        nomes[s['name']] = 1
        if n:
            R[d.lower()] = [n, [os.path.basename(f)[:-5] for f in arqs if not f.endswith('default.json')]]
    cat = json.load(open(os.path.join(RAIZ, 'catalogo.json'), encoding='utf-8'))
    F = {}
    for nome, slug, modelos in cat['marcas']:
        mk = ALIAS.get(nrm(nome), nrm(nome)).replace(' ', '-')
        for modelo, _ in modelos:
            ws = [w for w in re.split(r'[\s/]+', nrm(modelo)) if w]
            for k in (3, 2, 1):
                if len(ws) >= k:
                    rep = mk + '-' + '-'.join(ws[:k])
                    if rep in R:
                        F[slug + '|' + nrm(modelo)] = rep
                        break
    # demais marcas: o modelo com mais comandos
    for nome, slug, modelos in cat['marcas']:
        mk = ALIAS.get(nrm(nome), nrm(nome)).replace(' ', '-')
        if slug not in DOADOR:
            cand = sorted((v[0], k) for k, v in R.items() if k.startswith(mk + '-'))
            if cand:
                DOADOR[slug] = cand[-1][1]
    N = {}
    for n in nomes:
        p = ', '.join(comp(frase(re.sub(r'[()#]', ' ', x))) for x in n.split(','))
        p = re.sub(r'\s+', ' ', p).strip()
        if p and p.lower() != n.lower():
            N[n] = p[:1].upper() + p[1:]
    out = {'v': 1, 'r': R, 'f': F, 'd': {k: v for k, v in DOADOR.items() if v in R}, 'n': N}
    json.dump(out, open(os.path.join(RAIZ, 'obdb.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    print(len(R), 'modelos com leituras;', len(F), 'modelos FIPE ligados;', len(N), 'nomes traduzidos')


if __name__ == '__main__':
    main(sys.argv[1])
