# Gera catalogo.json: versões FIPE (cache do projeto AlyssonCaputti/frota-brasil-pipeline, MIT)
# + medidas e potência de gor3a/vehicle-makes-models (dados autoevolution.com, ODbL).
# Uso: python3 tools/gerar_catalogo.py catalogo.json  (ajuste os caminhos dos clones abaixo)
import json, csv, re, unicodedata, sys
from collections import defaultdict
fipe = json.load(open('/tmp/vmm/frota-brasil-pipeline/data/samples/fipe_catalogo.json', encoding='utf-8'))
def norm(s): return unicodedata.normalize('NFKD', s).encode('ascii','ignore').decode().lower().strip()
MAKEMAP = {'gm - chevrolet':'chevrolet','vw - volkswagen':'volkswagen','kia motors':'kia','caoa chery':'chery','caoa chery/chery':'chery','caoa changan':'changan','great wall':'great wall','gwm':'great wall','ssangyong':'ssangyong','mclaren':'mclaren'}
TWO = {'grand','new','nova','novo','space','range','santa','grand-siena','land','town','pt','cr','hr','c4','up!','e-tron','model'}
marcas = []
for m in fipe['marcas']:
    vs = fipe['modelos'].get(str(m['codigo']), [])
    groups = defaultdict(list)
    for v in vs:
        n = re.sub(r'\s+', ' ', v['nome']).strip()
        t = n.split(' ')
        base = t[0]
        if len(t) > 1 and (norm(t[0]) in TWO or (len(t[0]) <= 2 and not re.search(r'\d\.\d', t[1]))) and not re.search(r'\d\.\d', t[1]): base = t[0] + ' ' + t[1]
        groups[norm(base).rstrip('/-.')].append((base.rstrip('/-.'), n))
    if not groups: continue
    marcas.append([m['nome'], MAKEMAP.get(norm(m['nome']), norm(m['nome'])), sorted([[max((x[0] for x in v), key=lambda b: (b != b.upper(), b)), sorted(set(x[1] for x in v))] for k, v in groups.items()], key=lambda x: norm(x[0]))])
# gor3a: medidas e potência
specs = defaultdict(lambda: defaultdict(list))
num = lambda x: (round(float(x)) if x else 0)
for r in csv.DictReader(open('/tmp/vmm/src/data/csv/engines.csv', encoding='utf-8')):
    if not r['length_mm'] or not r['displacement_cc']: continue
    row = [num(r['gen_year_start']), num(r['gen_year_end']), num(r['displacement_cc']), num(r['power_hp']), num(r['torque_nm']), num(r['length_mm']), num(r['width_mm']), num(r['height_mm']), num(r['wheelbase_mm']), num(r['curb_weight_kg'])]
    L = specs[norm(r['make'])][norm(r['model'])]
    if row not in L: L.append(row)
out = {'v': 1, 'fonte': 'FIPE (marcas e versões) e vehicle-makes-models / autoevolution.com (medidas, ODbL)', 'marcas': marcas, 'specs': {k: dict(v) for k, v in specs.items()}}
s = json.dumps(out, ensure_ascii=False, separators=(',', ':'))
open(sys.argv[1], 'w', encoding='utf-8').write(s)
print(len(s)//1024, 'KB', len(marcas), 'marcas', sum(len(v) for v in specs.values()), 'modelos com medidas')
