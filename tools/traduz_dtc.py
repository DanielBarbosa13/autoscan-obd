"""Tradutor por regras dos títulos de códigos de falha (SAE J2012) para português.

Os títulos seguem um padrão fixo: <componente> <condição> <local>.
O componente é um substantivo composto em inglês (modificadores antes do núcleo);
em português a ordem se inverte ("Intake Air Temperature Sensor" ->
"sensor de temperatura do ar de admissão"). O glossário fica em glossario_dtc.txt.
"""
import os
import re

AQUI = os.path.dirname(os.path.abspath(__file__))

GL = {}      # chave minúscula -> (pt, tipo)
FRASES = []  # frases com mais de uma palavra, maiores primeiro
for linha in open(os.path.join(AQUI, 'glossario_dtc.txt'), encoding='utf-8'):
    linha = linha.rstrip('\n')
    if not linha or linha.startswith('#'):
        continue
    en, pt, tp = linha.split('|')
    GL.setdefault(en, (pt, tp))
    GL.setdefault(en.lower(), (pt, tp))
    if ' ' in en or '/' in en.strip('/'):
        FRASES.append(en)
FRASES.sort(key=lambda s: -len(s))

# condições no fim do título (mais longas primeiro)
COND = [
    ('Circuit Range/Performance', 'circuito fora da faixa/desempenho'),
    ('Circuit Intermittent/Erratic', 'circuito intermitente/irregular'),
    ('Circuit Low Voltage', 'circuito com tensão baixa'),
    ('Circuit High Voltage', 'circuito com tensão alta'),
    ('Circuit Low', 'circuito com sinal baixo'),
    ('Circuit High', 'circuito com sinal alto'),
    ('Circuit Intermittent', 'circuito intermitente'),
    ('Circuit Erratic', 'circuito irregular'),
    ('Circuit/Open', 'circuito aberto'),
    ('Circuit Open', 'circuito aberto'),
    ('Circuit Shorted', 'circuito em curto'),
    ('Circuit Short to Ground', 'circuito em curto com o terra'),
    ('Circuit Short to Battery', 'circuito em curto com a bateria'),
    ('Circuit Malfunction', 'circuito com defeito'),
    ('Circuit', 'circuito'),
    ('Range/Performance', 'fora da faixa/desempenho'),
    ('Lower Than Expected', 'abaixo do esperado'),
    ('Higher Than Expected', 'acima do esperado'),
    ('Over Retarded', 'atrasado demais|atrasada demais'),
    ('Over Advanced', 'adiantado demais|adiantada demais'),
    ('Data Incompatible', 'dados incompatíveis'),
    ('Signal Biased/Stuck Lean', 'sinal indicando mistura pobre (desviado/travado)'),
    ('Signal Biased/Stuck Rich', 'sinal indicando mistura rica (desviado/travado)'),
    ('Signal Stuck Lean', 'sinal travado em mistura pobre'),
    ('Signal Stuck Rich', 'sinal travado em mistura rica'),
    ('Performance/Stuck Off', 'desempenho/travado desligado'),
    ('Performance/Stuck On', 'desempenho/travado ligado'),
    ('Performance Problem', 'problema de desempenho'),
    ('Performance', 'desempenho'),
    ('Stuck Open', 'travado aberto|travada aberta'),
    ('Stuck Closed', 'travado fechado|travada fechada'),
    ('Stuck On', 'travado ligado|travada ligada'),
    ('Stuck Off', 'travado desligado|travada desligada'),
    ('Stuck High', 'travado alto|travada alta'),
    ('Stuck Low', 'travado baixo|travada baixa'),
    ('Stuck', 'travado|travada'),
    ('Intermittent/Erratic', 'intermitente/irregular'),
    ('Intermittent', 'intermitente'),
    ('Erratic', 'irregular'),
    ('Malfunction', 'mau funcionamento'),
    ('Slow Response', 'resposta lenta'),
    ('No Activity Detected', 'sem atividade'),
    ('No Signal', 'sem sinal'),
    ('Not Learned', 'não aprendido|não aprendida'),
    ('Not Programmed', 'não programado|não programada'),
    ('Too Low', 'baixo demais|baixa demais'),
    ('Too High', 'alto demais|alta demais'),
    ('Too Lean', 'pobre demais'),
    ('Too Rich', 'rico demais|rica demais'),
    ('Low Voltage', 'tensão baixa'),
    ('High Voltage', 'tensão alta'),
    ('Low Input', 'entrada baixa'),
    ('High Input', 'entrada alta'),
    ('Low', 'baixo|baixa'),
    ('High', 'alto|alta'),
    ('Open', 'aberto|aberta'),
    ('Shorted', 'em curto'),
    ('Exceeded', 'excedido|excedida'),
    ('Insufficient', 'insuficiente'),
    ('Incorrect', 'incorreto|incorreta'),
    ('Detected', 'detectado|detectada'),
    ('Missing Calibration', 'sem calibração'),
    ('Unexpected', 'inesperado|inesperada'),
]

ESPECIAIS = [
    (r'^Cylinder (\d+) Misfire Detected$', lambda m: f'Falha de combustão detectada no cilindro {m[1]}'),
    (r'^Random/Multiple Cylinder Misfire Detected$', lambda m: 'Falha de combustão em vários cilindros (aleatória)'),
    (r'^System Too Lean(?: Bank ?(\d))?$', lambda m: 'Mistura pobre demais' + (f', banco {m[1]}' if m[1] else '')),
    (r'^System Too Rich(?: Bank ?(\d))?$', lambda m: 'Mistura rica demais' + (f', banco {m[1]}' if m[1] else '')),
    (r'^Catalyst System Efficiency Below Threshold(?: Bank ?(\d))?$', lambda m: 'Eficiência do catalisador abaixo do limite' + (f', banco {m[1]}' if m[1] else '')),
    (r'^Lost Communication [Ww]ith (.+)$', lambda m: 'Perda de comunicação com ' + comp(m[1])),
    (r'^Invalid Data Received [Ff]rom (.+)$', lambda m: 'Dados inválidos recebidos de ' + comp(m[1])),
    (r'^Software Incompatibility [Ww]ith (.+)$', lambda m: 'Software incompatível com ' + comp(m[1])),
    (r'^(.+) Received Invalid Data [Ff]rom (.+)$', lambda m: comp(m[1]) + ' recebeu dados inválidos de ' + comp(m[2])),
    (r'^"?([A-Z])"? Camshaft Position - Timing Over-(Advanced|Retarded)(?: or System Performance)?(?: \(?Bank ?(\d)\)?)?$',
     lambda m: f'Comando de válvulas {m[1]}: ponto {"adiantado" if m[2] == "Advanced" else "atrasado"} demais ou desempenho do sistema' + (f' (banco {m[3]})' if m[3] else '')),
    (r'^Crankshaft Position - Camshaft Position Correlation \(Bank ?(\d) Sensor ([A-Z])\)$',
     lambda m: f'Correlação entre posição do virabrequim e do comando de válvulas (banco {m[1]}, sensor {m[2]})'),
    (r'^(.+?) Leak Detected(?:[ -]*\(?(small|large|very small|Small|Large|Very Small) [Ll]eak\)?)?$',
     lambda m: 'Vazamento ' + ({'small': 'pequeno ', 'large': 'grande ', 'very small': 'muito pequeno '}.get((m[2] or '').lower(), '')) + 'detectado: ' + comp(m[1])),
    (r'^(.+?) ?[/-] ?(.+) Correlation$', lambda m: 'Correlação entre ' + comp(m[1]) + ' e ' + comp(m[2])),
    (r'^ISO/SAE Reserved$', lambda m: 'Reservado (ISO/SAE)'),
]

LETRA = re.compile(r'^([A-Z]|\d+|[A-Z]\d|\d[A-Z]|B\dS\d)$')


def _gl(w):
    return GL.get(w) or GL.get(w.lower())


def _itens(seg):
    """Quebra um trecho em itens (pt, tipo, original)."""
    out = []
    i = 0
    s = seg.strip()
    while s:
        achou = None
        for f in FRASES:
            if s.lower().startswith(f.lower()) and (len(s) == len(f) or not s[len(f)].isalnum()):
                achou = f
                break
        if achou:
            pt, tp = _gl(achou)
            out.append((pt, tp, achou))
            s = s[len(achou):].strip()
            continue
        m = re.match(r"^([A-Za-z0-9][A-Za-z0-9\-'/]*[A-Za-z0-9]|[A-Za-z0-9]|/|\(|\)|,)\s*", s)
        if not m:
            s = s[1:]
            continue
        w = m[1]
        s = s[m.end():]
        if w in '(),':
            continue
        if LETRA.match(w) and not _gl(w) or (len(w) == 1 and w.isupper()):
            out.append((w, 'L', w))
            continue
        g = _gl(w)
        if g:
            out.append((g[0], g[1], w))
        elif '/' in w:
            ps = [x for x in w.split('/') if x]
            gs = [_gl(x) or (x, 'k') for x in ps]
            out.append(('/'.join(_adj(x[0], 'm') if x[1] == 'a' else x[0] for x in gs), gs[-1][1], w))
        else:
            out.append((w, 'k', w))
    return out


def _adj(pt, gen):
    if '/' in pt and not pt.startswith('/'):
        a, b = pt.split('/', 1)
        if ' ' not in a or ' ' not in b:
            return b if gen == 'f' else a
    return pt


def _composto(itens):
    """Substantivo composto em inglês -> português (núcleo primeiro)."""
    blocos = []  # cada bloco: [núcleo, gênero, [adjetivos], [rótulos]]
    pend = []
    for pt, tp, en in itens:
        if tp == 'a':
            pend.append(pt)
        elif tp == 'L':
            if blocos:
                blocos[-1][3].append(pt)
            else:
                pend.append(pt)
        elif tp == '/':
            continue
        else:
            gen = 'f' if tp == 'f' else 'm'
            blocos.append([pt, gen, pend, []])
            pend = []
    if pend:
        if blocos:
            blocos[-1][2].extend(pend)
        else:
            return ' '.join(_adj(p, 'm') for p in pend)
    partes = []
    for nuc, gen, adjs, rot in blocos:
        txt = nuc
        if adjs:
            txt += ' ' + ' '.join(_adj(a, gen) for a in reversed(adjs))
        if rot:
            txt += ' ' + ' '.join(rot)
        partes.append(txt)
    partes.reverse()
    return ' de '.join(partes)


def comp(seg):
    """Traduz um componente que pode ter preposições (with, from, to...)."""
    itens = _itens(seg)
    pedacos, atual, liga = [], [], []
    for it in itens:
        if it[1] == 'p':
            pedacos.append(atual)
            liga.append(it[0])
            atual = []
        else:
            atual.append(it)
    pedacos.append(atual)
    txt = _composto(pedacos[0]) if pedacos[0] else ''
    for l, p in zip(liga, pedacos[1:]):
        txt = (txt + ' ' + l + ' ' + _composto(p)).strip()
    return txt


def _cap(s):
    return s[:1].upper() + s[1:] if s else s


def _g(c, gen):
    if '|' in c:
        a, b = c.split('|', 1)
        return b if gen == 'f' else a
    return c


CONDMAP = dict(COND)


def _genero(seg):
    for pt, tp, en in reversed(_itens(seg.split(' with ')[0])):
        if tp in ('m', 'f'):
            return tp
        if tp in ('k',):
            return 'm'
    return 'm'


def traduz(titulo):
    t = re.sub(r'\s+', ' ', titulo.strip().replace('"', ''))
    if ' - ' in t and not any(re.match(rx, t) for rx, _ in ESPECIAIS):
        a, b = t.split(' - ', 1)
        if b in CONDMAP:
            return traduz(a) + ': ' + _g(CONDMAP[b], _genero(a))
        return ' – '.join(traduz(x) if i == 0 else traduz(x)[:1].lower() + traduz(x)[1:] for i, x in enumerate(t.split(' - ')))
    m = re.match(r'^(.+?) \(([^)]*)\)$', t)
    if m and not re.match(r'^Bank', m[2]):
        return traduz(m[1]) + ' (' + traduz(m[2])[:1].lower() + traduz(m[2])[1:] + ')'
    for rx, fn in ESPECIAIS:
        m = re.match(rx, t)
        if m:
            return _cap(fn(m))
    local = []
    # local: (Bank 1 Sensor 2), Bank 1 Sensor 2, Bank 1
    t = re.sub(r'\((Bank \d[^)]*)\)', r'\1', t).replace(' or Single Sensor', '').replace(',', '')
    for m in re.finditer(r'\bUnit (\d)', t):
        local.append(f'unidade {m[1]}')
    t = re.sub(r'\s*\bUnit \d', '', t)
    for m in re.finditer(r'\bBank ?(\d)(?: Sensor (\d))?', t):
        local.append(f'banco {m[1]}' + (f' sensor {m[2]}' if m[2] else ''))
    t = re.sub(r'\s*\bBank ?\d(?: Sensor \d)?', '', t).strip()
    conds = []
    mudou = True
    while mudou and t:
        mudou = False
        for en, pt in COND:
            if t == en:
                break
            if t.endswith(' ' + en) or t.endswith('/' + en):
                conds.insert(0, pt)
                t = t[:-len(en)].rstrip(' /')
                mudou = True
                break
    out = _cap(comp(t)) if t else ''
    gen = _genero(t) if t else 'm'
    conds = [_g(c, gen) for c in conds]
    if conds:
        out = (out + ': ' if out else '') + ', '.join(conds)
    if local:
        out += ' (' + ', '.join(dict.fromkeys(local)) + ')'
    return _cap(out)


if __name__ == '__main__':
    import sys
    for linha in sys.stdin:
        print(linha.strip(), '=>', traduz(linha))
