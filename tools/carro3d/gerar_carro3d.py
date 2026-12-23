"""Modela carros 3D genéricos (sem marca) por funções de distância e recortes, e grava GLB para o app.
uso: python tools/carro3d/gerar_carro3d.py PASTA [tipos...]   (precisa de numpy scipy scikit-image trimesh manifold3d shapely mapbox_earcut fast_simplification)"""
import sys, numpy as np, trimesh, shapely, shapely.geometry as sg, shapely.affinity as sa
from scipy.ndimage import map_coordinates, gaussian_filter
from scipy.interpolate import CubicSpline, PchipInterpolator
from skimage.measure import marching_cubes
from types import SimpleNamespace as NS

def smooth(pts, n=24, closed=True):
    """curva suave (Catmull-Rom centrípeta) por pontos; ponto com 3º valor 1 fica como quina"""
    P = np.array([p[:2] for p in pts], float); K = [len(p) > 2 and p[2] for p in pts]; N = len(P); out = []
    for i in range(N if closed else N - 1):
        p1, p2 = P[i], P[(i + 1) % N]; p0 = P[i - 1] if (closed or i) and not K[i] else 2 * p1 - p2; p3 = P[(i + 2) % N] if (closed or i + 2 < N) and not K[(i + 1) % N] else 2 * p2 - p1
        t = [0]
        for a, b in ((p0, p1), (p1, p2), (p2, p3)): t.append(t[-1] + max(1e-4, np.linalg.norm(b - a) ** .5))
        for u in np.linspace(t[1], t[2], n, endpoint=False):
            L = lambda a, b, ta, tb: (tb - u) / (tb - ta) * a + (u - ta) / (tb - ta) * b
            A1, A2, A3 = L(p0, p1, t[0], t[1]), L(p1, p2, t[1], t[2]), L(p2, p3, t[2], t[3])
            out.append(L(L(A1, A2, t[0], t[2]), L(A2, A3, t[1], t[3]), t[1], t[2]))
    if not closed: out.append(P[-1])
    return np.array(out)
def poly(pts, n=24): return sg.Polygon(smooth(pts, n)).buffer(0)

class F2:
    """distância com sinal a um polígono, em grade fina com interpolação cúbica"""
    def __init__(s, pg, h=.01, m=.5, blur=1.0):
        x0, y0, x1, y1 = pg.bounds; s.o = np.array([x0 - m, y0 - m]); s.h = h
        xs, ys = np.arange(s.o[0], x1 + m, h), np.arange(s.o[1], y1 + m, h); X, Y = np.meshgrid(xs, ys, indexing='ij'); P = shapely.points(X.ravel(), Y.ravel())
        shapely.prepare(pg); d = shapely.distance(pg.boundary, P); d[shapely.contains(pg, P)] *= -1; s.g = gaussian_filter(d.reshape(X.shape), blur)
    def __call__(s, a, b): return map_coordinates(s.g, [(a - s.o[0]) / s.h, (b - s.o[1]) / s.h], order=3, mode='nearest', prefilter=True)
def smax(a, b, k): h = np.maximum(k - np.abs(a - b), 0) / k; return np.maximum(a, b) + h ** 3 * k / 6
def smin(a, b, k): return -smax(-a, -b, k)
sstep = lambda x, a, b: (lambda t: t * t * (3 - 2 * t))(np.clip((x - a) / (b - a), 0, 1))

def tab(pts):
    """largura em função da altura, bem suave (sem ondas no reflexo)"""
    p = sorted(pts); z = np.arange(-.3, 2.6, .005); a, b = np.array(p).T; v = PchipInterpolator(a, b)(np.clip(z, a[0], a[-1])); s0, s1 = (b[1] - b[0]) / (a[1] - a[0]), (b[-1] - b[-2]) / (a[-1] - a[-2])
    v += np.minimum(0, z - a[0]) * s0 + np.maximum(0, z - a[-1]) * s1; return CubicSpline(z, gaussian_filter(v, 7, mode='nearest'))
def field(c):
    side, plan, front = F2(poly(c.side)), F2(poly([(x, y) for x, y in c.plan] + [(x, -y) for x, y in c.plan[::-1]][0:])), None
    cab = F2(poly(c.cab)); W = tab(c.front)
    CW = tab(c.cabw)
    def f(P, full=True):
        x, y, z = P[:, 0], np.abs(P[:, 1]), P[:, 2]
        ax = [np.hypot(x - a, z - c.rw) for a in c.axles]
        # largura por altura, com abaulado nas caixas de roda e vinco na lateral
        w = W(z) + sum(c.flare * sstep(-r, -c.rw - .17, -c.rw - .02) for r in ax) + c.vinco * np.tanh((c.zv + .02 * (x - 1) - z) / .012) * sstep(x, .9, 1.4) * (1 - sstep(x, c.L - 1.0, c.L - .5))
        dfront = (y - w) * .97
        zz = z + c.crown * (y / .8) ** 2.2
        ds = side(x + c.bow * (y / .8) ** 2.4 * (1 - sstep(x, .2, 1.4)) * -1, zz)
        b = smax(smax(ds, plan(x, y), .16), dfront, .12)
        if full:
            t = np.clip(z, .5, 2.2); yc = (y - CW(t)) * .95
            shift = c.cabbow * (y / .7) ** 2.2
            cc = cab(np.where(x < c.xm, x - shift, x + shift * .8), z + c.roofc * (y / .6) ** 2.2)
            g = smax(cc, yc, .14); b = smin(b, g, .035)
        return b
    return f

def prism(pg, ax, lo, hi, ang=0, at=(0, 0)):
    """extruda um polígono 2D: 'y' usa (x,z); 'x' usa (y,z); 'z' usa (x,y); 'a' é (s,z) girado ang em volta do eixo z"""
    if pg.is_empty: return None
    ms = []
    for p in (pg.geoms if hasattr(pg, 'geoms') else [pg]):
        m = trimesh.creation.extrude_polygon(p, hi - lo); m.apply_translation([0, 0, lo]); V = m.vertices.copy()
        if ax == 'y': V = V[:, [0, 2, 1]]
        elif ax == 'x': V = V[:, [2, 0, 1]]
        elif ax == 'a': V = V[:, [2, 0, 1]]; ca, sa_ = np.cos(ang), np.sin(ang); V = np.c_[V[:, 0] * ca - V[:, 1] * sa_ + at[0], V[:, 0] * sa_ + V[:, 1] * ca + at[1], V[:, 2]]
        m = trimesh.Trimesh(V, m.faces, process=False); m.volume < 0 and m.invert(); ms.append(m)
    return ms
mir = lambda m: (lambda k: (k.invert(), k)[1])(trimesh.Trimesh(m.vertices * [1, -1, 1], m.faces, process=False))
def both(ms): return ms + [mir(m) for m in ms]
U = lambda ms: trimesh.boolean.union(ms, engine='manifold', check_volume=False); D = lambda a, ms: trimesh.boolean.difference([a] + ms, engine='manifold', check_volume=False); I = lambda a, ms: trimesh.boolean.intersection([a, U(ms) if len(ms) > 1 else ms[0]], engine='manifold', check_volume=False)

def surf(f, lv, c, h):
    xs, ys, zs = np.arange(-.12, c.L + .12, h), np.arange(-1.06, 1.06 + h, h), np.arange(.05, c.H + .15, h); G = np.meshgrid(xs, ys, zs, indexing='ij'); P = np.c_[G[0].ravel(), G[1].ravel(), G[2].ravel()]
    v = np.concatenate([f(q) for q in np.array_split(P, 40)]).reshape(G[0].shape)
    V, F, _, _ = marching_cubes(v, lv, spacing=(h, h, h)); V += [xs[0], ys[0], zs[0]]
    for _ in range(3): V -= (f(V) - lv)[:, None] * grad(f, V)
    m = trimesh.Trimesh(V, F[:, ::-1], process=True); m.fix_normals(); return m
def grad(f, V, e=.004):
    g = np.stack([f(V + d) - f(V - d) for d in np.eye(3) * e], 1); return g / np.maximum(1e-9, np.linalg.norm(g, axis=1, keepdims=True))
def finish(m, f, lv, tol=.0035):
    """normais suaves da função onde a face é superfície do carro; nas paredes dos cortes, a normal da face"""
    m.update_faces(m.nondegenerate_faces()); fn = m.face_normals; T = m.triangles; on = (np.abs(f(m.triangles_center) - lv) < tol)
    V = T.reshape(-1, 3); N = np.repeat(fn, 3, 0); g = grad(f, V); idx = np.repeat(on, 3) & ((g * N).sum(1) > .55); N[idx] = g[idx]
    k = np.round(np.c_[V * 2e4, N * 60]).astype(np.int64); _, u, inv = np.unique(k, axis=0, return_index=True, return_inverse=True)
    return trimesh.Trimesh(V[u], inv.reshape(-1, 3), vertex_normals=N[u], process=False)

def rib(pts, w=.0045, curved=False, n=12):
    return sg.LineString(smooth(pts, n, False) if curved else [p[:2] for p in pts]).buffer(w / 2, cap_style='flat')
def rows(z0, z1, n, t, a=-1, b=1): return shapely.unary_union([sg.box(a, z - t / 2, b, z + t / 2) for z in np.linspace(z0, z1, n)])

BASE = dict(rw=.302, flare=.022, vinco=.011, zv=.80, crown=.055, bow=.13, cabbow=.20, roofc=.035, wx=(-.62, .62))
CARS = {
 'sedan': dict(L=4.27, H=1.51, axles=(.80, 3.35), xm=2.45,
  side=[(.045, .27), (.0, .42), (.0, .56), (.035, .70), (.16, .80), (.55, .905), (1.0, .975), (1.35, 1.01), (2.4, 1.02), (3.3, 1.045), (3.8, 1.075), (4.13, 1.07), (4.235, 1.01), (4.215, .84), (4.265, .66), (4.265, .45), (4.21, .27), (4.08, .185), (3.4, .17), (.7, .17), (.16, .19)],
  plan=[(0, .0), (.0, .30), (.035, .52), (.12, .68), (.30, .785), (.65, .83), (2.1, .845), (3.5, .84), (3.95, .80), (4.17, .70), (4.25, .52), (4.27, .28), (4.27, 0)],
  front=[(.10, .74), (.18, .775), (.30, .815), (.50, .838), (.70, .84), (.84, .822), (.95, .775), (1.05, .70), (1.15, .60)],
  cab=[(.95, .86, 1), (1.22, 1.00), (1.52, 1.21), (1.82, 1.415), (2.10, 1.485), (2.60, 1.505), (3.02, 1.465), (3.34, 1.33), (3.68, 1.09), (3.84, .95, 1)],
  cabw=[(.90, .80), (1.02, .775), (1.15, .735), (1.30, .68), (1.42, .632), (1.52, .59)],
  dlo=[(1.55, 1.058, 1), (1.74, 1.195), (1.98, 1.35), (2.22, 1.408), (2.62, 1.415), (2.94, 1.375), (3.14, 1.27), (3.30, 1.10, 1), (2.5, 1.07)],
  ws=[(.68, 1.035), (.56, 1.42)], rw_=[(.62, 1.11), (.53, 1.41)],
  door=[[(1.36, .93), (1.36, .55), (1.45, .30), (2.93, .30), (3.03, .56), (3.22, .80), (3.30, 1.08)], [(2.42, 1.07), (2.41, .30)], [(1.55, 1.058), (1.36, .93)]],
  handle=[(2.23, .925), (3.05, .945)], mirror=(1.60, 1.085), trunk=(3.86, 4.22), lamp_z=0, tail=[(-.26, .985, 1), (-.05, 1.0), (.20, .985, 1), (.17, .86, 1), (.0, .80), (-.13, .79, 1)]),
}
S_ = CARS['sedan']; HZ = -.26
CARS['hatch'] = dict(S_, L=3.88, H=1.52, axles=(.79, 3.23), trunk=None,
  side=S_['side'][:9] + [(3.2, 1.03), (3.58, 1.035), (3.79, .985), (3.835, .84), (3.875, .64), (3.875, .45), (3.82, .27), (3.70, .185), (3.2, .17), (.7, .17), (.16, .19)],
  plan=S_['plan'][:7] + [(3.2, .84), (3.58, .80), (3.78, .70), (3.86, .52), (3.88, .28), (3.88, 0)],
  cab=S_['cab'][:4] + [(2.10, 1.488), (2.58, 1.512), (3.05, 1.495), (3.36, 1.45), (3.55, 1.37), (3.70, 1.15), (3.80, .95, 1)],
  dlo=S_['dlo'][:3] + [(2.22, 1.408), (2.66, 1.418), (3.02, 1.395), (3.27, 1.33), (3.37, 1.20, 1), (3.26, 1.105), (2.5, 1.07)], rw_=[(.60, 1.12), (.50, 1.42)],
  door=[S_['door'][0][:3] + [(2.82, .30), (2.92, .56), (3.11, .80), (3.20, 1.08)]] + S_['door'][1:], handle=[(2.23, .925), (2.98, .94)],
  rear=[rib([(-.52, 1.49), (-.63, 1.07), (-.575, .74), (-.52, .70), (.52, .70), (.575, .74), (.63, 1.07), (.52, 1.49)])],
  tail=[(-.17, 1.06, 1), (.0, 1.085), (.12, 1.05, 1), (.13, .82, 1), (.0, .79), (-.15, .84, 1)])
CARS['perua'] = dict(CARS['hatch'], L=4.32, axles=(.80, 3.36), **{k: [(p[0] + max(0, p[0] - 2.5) * .335, *p[1:]) for p in CARS['hatch'][k]] for k in ('side', 'plan', 'cab', 'dlo')})
CARS['perua']['door'] = S_['door']; CARS['perua']['handle'] = S_['handle']
def alto(b, dz, L, **k):
    """versão alta (SUV e picape): sobe a carroceria, para-choques e teto"""
    m = lambda z: z + dz * min(1, max(0, (z - .16) / .5)) + .05 * min(1, max(0, (.4 - z) / .2)); up = lambda P: [(p[0], m(p[1]), *p[2:]) for p in P]; r = dict(b, L=L, lamp_z=dz, **{q: up(b[q]) for q in ('side', 'cab', 'dlo', 'ws', 'rw_', 'handle', 'tail')})
    r['front'] = [(m(z), w + .03) for z, w in b['front']]; r['cabw'] = [(m(z), w + .015) for z, w in b['cabw']]; r['door'] = [up(d) for d in b['door']]; r['mirror'] = (b['mirror'][0], m(b['mirror'][1])); r['zv'] = m(.80); r['clad'] = 1; return dict(r, H=m(b['H']), **k)
h_ = CARS['hatch']; ext = lambda P, a, d: [(p[0] + d * min(1, max(0, (p[0] - a) / .5)), *p[1:]) for p in P]
b_ = dict(h_, **{k: ext(h_[k], 2.4, .32) for k in ('side', 'plan', 'cab', 'dlo')}, door=[ext(d, 2.4, .32) for d in h_['door']], handle=ext(h_['handle'], 2.4, .32))
CARS['suv'] = alto(b_, .11, 4.20, rw=.345, axles=(.82, 3.45), rear=[sa.translate(g, 0, .11) for g in h_['rear']])
CARS['suv']['side'] = [(.05, .33), (.0, .48), (.0, .68), (.03, .84), (.13, .945), (.5, 1.03)] + CARS['suv']['side'][6:-1] + [(.18, .245)]
CARS['picape'] = alto(dict(S_, trunk=None), .10, 4.62, rw=.34, axles=(.84, 3.62), bed=(3.20, 4.54), rear=[rib([(-.60, 1.3), (-.60, .74), (.60, .74), (.60, 1.3)])],
  side=[(.05, .33), (.0, .48), (.0, .68), (.03, .83), (.13, .935), (.5, 1.02), (1.0, 1.075), (1.35, 1.11), (2.4, 1.12), (3.3, 1.125), (4.0, 1.125), (4.50, 1.125), (4.585, 1.09), (4.60, .90), (4.62, .66), (4.61, .48), (4.55, .33), (4.4, .25), (3.4, .22), (.7, .22), (.18, .245)],
  plan=S_['plan'][:7] + [(3.6, .845), (4.3, .835), (4.52, .79), (4.60, .66), (4.62, .4), (4.62, 0)], cab=[(p[0], p[1] + .10, *p[2:]) for p in S_['cab'][:5]] + [(2.55, 1.60), (2.90, 1.57), (3.05, 1.50), (3.14, 1.2), (3.17, 1.0, 1)],
  dlo=[(p[0], p[1] + .10, *p[2:]) for p in S_['dlo'][:3]] + [(2.22, 1.508), (2.62, 1.510), (2.86, 1.49), (2.97, 1.40), (2.99, 1.19, 1), (2.5, 1.17)], tail=[(-.10, 1.09, 1), (.10, 1.09, 1), (.10, .80, 1), (-.10, .80, 1)])
CARS['picape']['door'] = [[(x, z + .1 if z > .5 else z) for x, z in S_['door'][0][:3]] + [(2.86, .36), (3.0, .60), (3.04, .9), (3.05, 1.18)]] + CARS['picape']['door'][1:]; CARS['picape']['handle'] = [(2.23, 1.025), (2.90, 1.03)]
def build(kind, h=.03):
    c = NS(**{**BASE, **CARS[kind]}); f = field(c); L = c.L; parts = {}
    B0 = surf(f, 0, c, h); core = surf(f, -.010, c, h * 1.3)
    ang = np.radians(142); at = (.27, .64); lz = c.lamp_z
    # farol: forma puxada para trás; grade e entradas de ar na projeção de frente
    lamp = poly([(-.42, .845 + lz, 1), (-.20, .825 + lz), (.02, .765 + lz), (.20, .70 + lz, 1), (.19, .645 + lz), (.02, .645 + lz), (-.18, .70 + lz)]); lampP = lambda pg, lo=-.3, hi=.6: both(prism(pg, 'a', lo, hi, ang, at))
    grille = poly([(-.47, .725 + lz), (-.45, .675 + lz), (-.25, .632 + lz), (0, .62 + lz), (.25, .632 + lz), (.45, .675 + lz), (.47, .725 + lz), (.25, .715 + lz), (0, .71 + lz), (-.25, .715 + lz)])
    intake = poly([(-.50, .455), (0, .445), (.50, .455), (.44, .31), (0, .295), (-.44, .31)]); fog = poly([(-.13, .455), (.08, .44), (.11, .36), (-.06, .35), (-.15, .395)])
    if lz: intake, fog = (sa.translate(g, 0, lz * .8) for g in (intake, fog))
    X = lambda pg, lo=-.3, hi=.6: prism(pg, 'x', lo, hi); fogP = lambda pg, lo=-.3, hi=.6: both(prism(pg, 'a', lo, hi, np.radians(155), (.12, .64)))
    tang, tat = np.radians(38), (L - .27, .64); tailP = lambda pg, lo=-.3, hi=.6: both(prism(pg, 'a', lo, hi, tang, tat)); tail = poly([(-s if 0 else -a[0], *a[1:]) for a in c.tail] if 0 else [(-a[0], *a[1:]) for a in c.tail])
    quad = lambda q: sg.Polygon([(q[0][0], q[0][1]), (q[1][0], q[1][1]), (-q[1][0], q[1][1]), (-q[0][0], q[0][1])]).buffer(-.05).buffer(.05)
    dlo = poly(c.dlo); wells = []
    for a in c.axles:
        for s in (1, -1): m = trimesh.creation.cylinder(c.rw + .045, .60, sections=72); m.apply_transform(trimesh.transformations.rotation_matrix(np.pi / 2, [1, 0, 0])); m.apply_translation([a, s * .82, c.rw + .012]); wells.append(m)
    inner = [trimesh.Trimesh((m.vertices - m.centroid) * [.965, .97, .965] + m.centroid, m.faces, process=False) for m in wells]
    if getattr(c, 'bed', None): bx = lambda e: trimesh.creation.box(bounds=[[c.bed[0] + e, -.70 + e, .62 + e], [c.bed[1] - e, .70 - e, 3]]); wells.append(bx(0)); inner.append(bx(.012))
    glassy = both(prism(dlo, 'y', .35, 1.1)) + prism(quad(c.ws), 'x', .7, c.xm) + prism(quad(c.rw_), 'x', c.xm, L)
    lines = [rib(d, curved=len(d) > 3) for d in c.door] + [rib([(.36, .70 + lz), (.44, .60 + lz), (.455, .45 + lz)], curved=True), rib([(L - .52, .80), (L - .47, .62), (L - .46, .42)], curved=True)]
    gaps = both(prism(shapely.unary_union(lines), 'y', .45, 1.1))
    hood = [(.44, .69), (.36, .62), (.25, .42), (.19, .2), (.175, 0)]; hl = [(1.22, .705), (.8, .69)] + hood
    top = [rib(hl + [(x, -y) for x, y in hl[-2::-1]], .005, True)]
    if c.trunk: t0, t1 = c.trunk; top.append(rib([(L, .60), (t1 - .06, .60), (t0 + .06, .62), (t0, .56), (t0 - .02, 0), (t0, -.56), (t0 + .06, -.62), (t1 - .06, -.60), (L, -.60)], .005))
    gaps += prism(shapely.unary_union(top), 'z', .74, 1.2)
    rear = [rib([(-.60, 1.06), (-.545, .72), (-.50, .70), (.50, .70), (.545, .72), (.60, 1.06)])] if c.trunk else c.rear
    gaps += prism(shapely.unary_union(rear), 'x', L - .4, L + .2)
    plastic = [trimesh.creation.box(bounds=[[-1, -2, -.5], [L + 1, 2, .235]])] + prism(sg.box(-.52, .2, .52, .36).buffer(.03), 'x', L - .5, L + .2)
    if getattr(c, 'clad', 0): plastic += prism(shapely.unary_union([sg.Point(a, c.rw + .012).buffer(c.rw + .105, 48) for a in c.axles] + [sg.box(.5, 0, L - .5, .37)]), 'y', -1.1, 1.1) + prism(sg.box(-.7, 0, .7, .40), 'x', L - .5, L + .2) + prism(sg.box(-.9, 0, .9, .345), 'x', -.2, .5)
    cut = glassy + wells + lampP(lamp) + X(grille) + X(intake) + fogP(fog) + tailP(tail)
    paint = D(D(B0, [U(cut + plastic)]), [U(gaps)]); parts['paint'] = (paint, 0)
    parts['plastic'] = (D(I(B0, plastic), [U(wells + lampP(lamp) + X(intake) + fogP(fog))]), 0)
    deep = D(core, [U(inner + lampP(lamp.buffer(.004), -.28) + X(grille.buffer(.003)) + X(intake.buffer(.003)) + fogP(fog.buffer(.003)) + tailP(tail.buffer(.003), -.28))]); parts['glass'] = (deep, -.010)
    back = surf(f, -.055, c, h * 1.5); parts['cavity'] = (I(back, X(grille.buffer(.01)) + X(intake.buffer(.01)) + fogP(fog.buffer(.01))), -.055)
    parts['chrome'] = (I(surf(f, -.045, c, h * 1.5), lampP(lamp.buffer(.006), -.28) + tailP(tail.buffer(.006), -.28)), -.045)
    lv = lambda l: surf(f, l, c, h)
    slat = lv(-.018); parts['slats'] = (I(slat, X(rows(.64 + lz, .715 + lz, 3, .009).intersection(grille)) + X(rows(.325 + lz * .8, .435 + lz * .8, 4, .010).intersection(intake))), -.018)
    low = lamp.buffer(-.010).difference(sa.translate(lamp.buffer(-.010), 0, .016)).intersection(sg.box(-.36, 0, .19, 2))
    parts['drl'] = (I(slat, lampP(low, -.28)), -.018)
    tl = tail.buffer(-.014); parts['taillight'] = (I(slat, tailP(tl.difference(tl.buffer(-.016)), -.28)), -.018)
    skin = lv(-.002)
    for n, pg, P in (('lens', lamp, lampP), ('redlens', tail, tailP)):
        m = I(skin, P(pg.buffer(-.0015), -.28)); keep = np.abs(f(m.triangles_center) + .002) < .003; m.update_faces(keep); parts[n] = (m, -.002)
    if getattr(c, 'bed', None):
        for n in ('chrome', 'taillight', 'redlens'): m, l = parts[n]; m.update_faces(~((np.abs(m.triangles_center[:, 1]) < .705) & (m.triangles_center[:, 0] > c.bed[0]) & (m.triangles_center[:, 0] < c.bed[1]))); parts[n] = (m, l)
    out = {k: finish(m, f, l) for k, (m, l) in parts.items()}
    # projetores, retrovisores, maçanetas, placa
    def ball(p, r, s=3): m = trimesh.creation.icosphere(subdivisions=s); m.apply_scale(r); m.apply_translation(p); return m
    ca, sn = np.cos(ang), np.sin(ang); pj = []
    for s, z, r in ((-.10, .757, .024), (.05, .712, .022)):
        base = np.array([at[0] - s * sn, at[1] + s * ca, z + lz]); t = np.linspace(.5, -.4, 400); q = base + t[:, None] * np.array([ca, sn, 0]); i = np.argmax(f(q) < -.045); pj.append(ball(q[i], r))
    pj += [mir(m) for m in pj]; out['projector'] = trimesh.util.concatenate(pj)
    mx, mz = c.mirror; mi = trimesh.creation.icosphere(subdivisions=4); V = mi.vertices; V = np.sign(V) * np.abs(V) ** .8; mi = trimesh.Trimesh(V * [.062, .105, .062] + np.c_[np.abs(V[:, 1]) * .02, V[:, 2] * 0, V[:, 2] * 0], mi.faces); mi.apply_translation([mx, .915, mz]); arm = trimesh.creation.box((.06, .16, .022)); arm.apply_translation([mx + .02, .80, mz - .055])
    out['mirror'] = trimesh.util.concatenate([mi, mir(mi)]); out['dark'] = trimesh.util.concatenate([arm, mir(arm)])
    hs = []
    for hx, hz in c.handle:
        y = np.linspace(1, .5, 500); yy = y[np.argmax(f(np.c_[y * 0 + hx, y, y * 0 + hz]) < 0)]; m = trimesh.creation.icosphere(subdivisions=3); V = m.vertices; m = trimesh.Trimesh(np.sign(V) * np.abs(V) ** .7 * [.095, .016, .0125], m.faces); m.apply_translation([hx, yy + .010, hz]); hs += [m, mir(m)]
    out['handle'] = trimesh.util.concatenate(hs)
    px = np.linspace(-.1, .3, 400); fx = px[np.argmax(f(np.c_[px, px * 0, px * 0 + .535 + lz]) < 0)]; pl = trimesh.creation.box((.012, .40, .13)); pl.apply_translation([fx - .004, 0, .535 + lz]); out['plate'] = pl
    px = np.linspace(L + .1, L - .3, 400); fx = px[np.argmax(f(np.c_[px, px * 0, px * 0 + .60 + lz]) < 0)]; pr = trimesh.creation.box((.012, .40, .13)); pr.apply_translation([fx + .004, 0, .60 + lz]); out['plate'] = trimesh.util.concatenate([pl, pr])
    out.update(wheel(c.rw)); return c, out

def lathe(p, n=72, closed=True):
    p = np.array(p); a = np.linspace(0, 2 * np.pi, n, endpoint=False); V = np.stack([np.outer(np.cos(a), p[:, 0]), np.repeat(p[None, :, 1], n, 0), np.outer(np.sin(a), p[:, 0])], -1).reshape(-1, 3); m = len(p); F = []
    for i in range(n):
        for j in range(m if closed else m - 1): A, B, C, D_ = i * m + j, i * m + (j + 1) % m, ((i + 1) % n) * m + j, ((i + 1) % n) * m + (j + 1) % m; F += [[A, B, C], [B, D_, C]]
    t = trimesh.Trimesh(V, F, process=False); t.fix_normals(); return t
def wheel(R):
    """roda centrada na origem, eixo y, face externa em +y"""
    r = R * .73; tire = lathe(smooth([(r + .004, .085), (r + .035, .100), (R - .03, .094), (R - .006, .080), (R, .04), (R, -.04), (R - .006, -.080), (R - .03, -.094), (r + .035, -.100), (r + .004, -.085)], 6), 80)
    rim = lathe([(r + .006, .088), (r - .010, .086), (r - .020, .060), (r - .028, -.06), (r - .016, -.085), (r + .006, -.085)], 80)
    # cinco raios duplos, levemente côncavos
    sp = []
    for k in range(5):
        for s in (1, -1):
            pg = sg.Polygon([(.030, s * .004), (.050, s * .050), (r - .004, s * .068), (r - .004, s * .030)]); m = prism(pg.buffer(.004, join_style='round'), 'z', -.022, .022)[0]; m = m.subdivide_to_size(.03); V = m.vertices; rr = np.hypot(V[:, 0], V[:, 1]); y = V[:, 2] * (1.1 - .5 * rr / r) + .040 + .034 * (rr / r) ** 2; a = k * 2 * np.pi / 5 + np.pi / 2; sp.append(trimesh.Trimesh(np.c_[V[:, 0] * np.cos(a) - V[:, 1] * np.sin(a), y, V[:, 0] * np.sin(a) + V[:, 1] * np.cos(a)], m.faces, process=False)); sp[-1].fix_normals()
    hub = lathe([(0, .064), (.030, .062), (.040, .052), (.044, .0), (0, .0)], 40); disc = lathe([(.05, .0), (r * .82, .0), (r * .82, -.02), (.05, -.02)], 60)
    U2 = lambda ms: trimesh.util.concatenate(ms)
    def crease(m, ang=.6): m = trimesh.Trimesh(m.vertices, m.faces, process=True); return trimesh.graph.smooth_shade(m, angle=ang)
    return {'w_tire': crease(tire, .7), 'w_rim': U2([crease(rim)] + [crease(s) for s in sp] + [crease(hub)]), 'w_disc': crease(disc)}

if __name__ == '__main__':
    import os, time
    out = sys.argv[1]; os.makedirs(out, exist_ok=True)
    for k in sys.argv[2:] or CARS:
        t = time.time(); c, P = build(k); S = trimesh.Scene()
        for n, m in P.items():
            # eixos do three.js: x para a direita, y para cima, z para a frente do carro
            V, N = np.array(m.vertices), np.array(m.vertex_normals); w = n.startswith('w_'); q = (lambda A, o: np.c_[A[:, 1], A[:, 2], -(A[:, 0] - o)]); mm = trimesh.Trimesh(q(V, 0 if w else c.L / 2), m.faces[:, ::-1], vertex_normals=q(N, 0), process=False); S.add_geometry(mm, node_name=n, geom_name=n)
        S.export(f'{out}/{k}.glb', include_normals=True); print(k, {n: len(m.faces) for n, m in P.items()}, os.path.getsize(f'{out}/{k}.glb') // 1024, 'KB', round(time.time() - t), 's', dict(axles=c.axles, L=c.L, rw=c.rw))
