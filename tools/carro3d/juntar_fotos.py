"""Recorta e comprime as camadas geradas por gerar_fotos.cjs e escreve fotos.json (recortes e tom de cada pintura)."""
import json, os, sys
from multiprocessing import Pool
import numpy as np
from PIL import Image
src, out, step, W, H, Z = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), int(sys.argv[5]), float(sys.argv[6])
rd = lambda n: np.asarray(Image.open(f'{src}/{n}.png').convert('RGBA')).astype(np.float32)
pre = lambda a: a[..., :3] * a[..., 3:] / 255
meta = dict(step=step, w=W, h=H, z=Z, crop={}, tint=[], front=json.loads(sys.argv[7]))

def um(f):
    n = f[:-6]; k, w, l, r = (rd(f'{n}-{c}') for c in 'kwlr')
    ys, xs = np.where((k[..., 3] > 3) | (r[..., 3] > 3))
    x0, y0, x1, y1 = [int(v) for v in (max(0, xs.min() - 2), max(0, ys.min() - 2), min(W, xs.max() + 3), min(H, ys.max() + 3))]
    k, w, l, r = (a[y0:y1, x0:x1] for a in (k, w, l, r))
    d = np.clip(pre(w) - pre(k), 0, 255).mean(-1); e = np.clip(pre(l) - pre(k), 0, 255).mean(-1)
    Image.fromarray(k.astype('uint8'), 'RGBA').save(f'{out}/{n}-a.webp', quality=78, method=4)
    Image.fromarray(d.astype('uint8')).save(f'{out}/{n}-d.jpg', quality=72, optimize=True)
    Image.fromarray(e.astype('uint8')).save(f'{out}/{n}-e.jpg', quality=66, optimize=True)
    im = Image.fromarray(r.astype('uint8'), 'RGBA'); im.resize((im.width // 2, im.height // 2), Image.LANCZOS).save(f'{out}/{n}-r.webp', quality=60, method=4)
    return n, [x0, y0, x1 - x0, y1 - y0]

with Pool() as pool:
    meta['crop'] = dict(pool.map(um, sorted(f for f in os.listdir(src) if f.endswith('-k.png')), chunksize=4))
k, w = pre(rd('hatch-30-k')), pre(rd('hatch-30-w')); d = np.clip(w - k, 0, 255).mean(-1); m = d > 12
for i in range(10):
    p = pre(rd(f'paint-{i}')); meta['tint'].append([round(float(np.clip((d[m] * (p[..., ch] - k[..., ch])[m]).sum() / (d[m] ** 2).sum(), 0, 1)), 3) for ch in range(3)])
json.dump(meta, open(f'{out}/fotos.json', 'w'), separators=(',', ':'))
print(sum(os.path.getsize(f'{out}/{f}') for f in os.listdir(out)) // 1000, 'KB', meta['tint'])
