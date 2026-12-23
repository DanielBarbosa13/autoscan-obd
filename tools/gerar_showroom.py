"""Gera as imagens do salão (showroom) usadas atrás da foto do carro. Cena própria, feita com o Blender (pip install bpy).
Uso: python tools/gerar_showroom.py PASTA [largura] [amostras]
Saem 4 PNGs: frente/alto (altura da câmera) x base/luz. A "luz" é branca: o app pinta na cor de destaque."""
import sys, math, bpy
from mathutils import Vector
out = sys.argv[1]; W = int(sys.argv[2]) if len(sys.argv) > 2 else 1280; SPP = int(sys.argv[3]) if len(sys.argv) > 3 else 96
bpy.ops.wm.read_factory_settings(use_empty=True)
S = bpy.context.scene

def mat(name, color, rough, metal=0.0, emit=0.0):
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = next(n for n in m.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    b.inputs['Base Color'].default_value = (*color, 1); b.inputs['Roughness'].default_value = rough; b.inputs['Metallic'].default_value = metal
    b.inputs['Emission Color'].default_value = (1, 1, 1, 1); b.inputs['Emission Strength'].default_value = emit
    return m, b
WALL, _ = mat('parede', (.014, .0155, .0185), .4)
BEAM, _ = mat('viga', (.012, .013, .016), .35, .5)
FLOOR, fb = mat('piso', (.02, .021, .024), .11)
TUBE, tb = mat('tubo', (0, 0, 0), .5)
SKY, sb = mat('claraboia', (0, 0, 0), .5)

def mesh(name, verts, faces, m):
    me = bpy.data.meshes.new(name); me.from_pydata([tuple(v) for v in verts], [], faces); me.update()
    o = bpy.data.objects.new(name, me); S.collection.objects.link(o); me.materials.append(m); return o
def bar(a, b, r, m, up=(0, 0, 1)):
    """barra de seção quadrada entre dois pontos"""
    a, b = Vector(a), Vector(b); d = (b - a).normalized(); u = Vector(up)
    if abs(d.dot(u)) > .95: u = Vector((0, 1, 0))
    s = d.cross(u).normalized() * r; t = d.cross(s).normalized() * r
    v = [p + x for p in (a, b) for x in (s + t, s - t, -s - t, -s + t)]
    return mesh('barra', v, [(0, 1, 2, 3), (7, 6, 5, 4), (0, 4, 5, 1), (1, 5, 6, 2), (2, 6, 7, 3), (3, 7, 4, 0)], m)

# salão de planta poligonal; a câmera olha para +Y
H1, H2 = 4.2, 6.4
base = [(-9.5, -9), (-9.5, 1.5), (-5.2, 7.2), (5.2, 7.2), (9.5, 1.5), (9.5, -9)]
top = [(x * .58, y * .58 if y > 0 else y) for x, y in base]
for i in range(len(base) - 1):
    a, b, c, d = base[i], base[i + 1], top[i + 1], top[i]
    mesh('parede', [(*a, 0), (*b, 0), (*b, H1), (*a, H1)], [(0, 1, 2, 3)], WALL)
    mesh('inclinada', [(*a, H1), (*b, H1), (*c, H2), (*d, H2)], [(0, 1, 2, 3)], WALL)
    n = Vector((-(b[1] - a[1]), b[0] - a[0], 0)).normalized()
    if n.dot(Vector((-(a[0] + b[0]), 2 - a[1] - b[1], 0))) < 0: n = -n
    P = lambda t, z: Vector((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, z)) + n * .07
    bar(P(0, H1), P(1, H1), .035, TUBE)          # friso alto
    bar(P(0, .32), P(1, .32), .022, TUBE)        # friso do rodapé
    # diagonais de luz, espelhadas dos dois lados do salão
    ds = {2: [(.10, .32, .27, H1), (.90, .32, .73, H1)], 1: [(.18, .32, .80, H1)], 3: [(.82, .32, .20, H1)], 0: [(.62, .32, .95, H1)], 4: [(.38, .32, .05, H1)]}[i]
    for t0, z0, t1, z1 in ds: bar(P(t0, z0), P(t1, z1), .03, TUBE)
    bar((*a, 0), (*a, H1), .16, BEAM); bar((*a, H1), (*d, H2), .16, BEAM); bar((*d, H2), (*c, H2), .14, BEAM)
    inn = Vector((0, 0, -.14)); bar(Vector((*a, H1)) * .985 + inn, Vector((*d, H2)) * .985 + inn, .025, TUBE)
# teto: claraboia em colmeia
mesh('teto', [(-6, -9.5, H2 + .5), (6, -9.5, H2 + .5), (6, 5, H2 + .5), (-6, 5, H2 + .5)], [(0, 1, 2, 3)], SKY)
R = .98
for r in range(-9, 6):
    for q in range(-5, 6):
        cx, cy = q * R * 1.5, (r + (q % 2) / 2) * R * math.sqrt(3) + 0
        if abs(cx) > 5.6 or cy > 4.6 or cy < -9: continue
        p = [Vector((cx + R * math.cos(k * math.pi / 3), cy + R * math.sin(k * math.pi / 3), H2 + .1)) for k in range(6)]
        for k in range(3): bar(p[k], p[k + 1], .085, BEAM)
# piso de placas polidas com junta fina
mesh('piso', [(-14, -12, 0), (14, -12, 0), (14, 9, 0), (-14, 9, 0)], [(0, 1, 2, 3)], FLOOR)
nt = FLOOR.node_tree; tc = nt.nodes.new('ShaderNodeTexCoord'); br = nt.nodes.new('ShaderNodeTexBrick'); mp = nt.nodes.new('ShaderNodeMapping')
br.offset = 0; br.inputs['Color1'].default_value = br.inputs['Color2'].default_value = (.02, .021, .024, 1); br.inputs['Mortar'].default_value = (.004, .004, .005, 1)
br.inputs['Scale'].default_value = 1; br.inputs['Mortar Size'].default_value = .008; br.inputs['Brick Width'].default_value = 1.6; br.inputs['Row Height'].default_value = 1.6
nt.links.new(tc.outputs['Object'], mp.inputs[0]); nt.links.new(mp.outputs[0], br.inputs[0]); nt.links.new(br.outputs['Color'], fb.inputs['Base Color'])

w = bpy.data.worlds.new('w'); S.world = w; w.use_nodes = True
cam = bpy.data.cameras.new('c'); co = bpy.data.objects.new('c', cam); S.collection.objects.link(co); S.camera = co
def aim(loc, at, lens):
    co.location = loc; co.rotation_euler = (Vector(at) - Vector(loc)).to_track_quat('-Z', 'Y').to_euler(); cam.lens = lens
S.render.engine = 'CYCLES'; S.cycles.samples = SPP; S.cycles.use_denoising = True; S.cycles.max_bounces = 5
S.render.resolution_x = W; S.render.resolution_y = W * 10 // 16
S.view_settings.view_transform = 'Standard'
CAMS = {'frente': ((0, -8.8, 1.45), (0, 3, 1.55), 25), 'alto': ((0, -7.6, 4.0), (0, 1.2, .55), 24)}
for cn, c in CAMS.items():
    aim(*c)
    for ln, (sky, tube, amb) in {'base': (1.7, 0, .009), 'luz': (0, 6.0, 0)}.items():
        sb.inputs['Emission Strength'].default_value = sky; sb.inputs['Emission Color'].default_value = (.74, .88, 1, 1); tb.inputs['Emission Strength'].default_value = tube
        next(n for n in w.node_tree.nodes if n.type == 'BACKGROUND').inputs[0].default_value = (amb, amb, amb * 1.2, 1)
        S.render.filepath = f'{out}/{cn}-{ln}.png'; bpy.ops.render.render(write_still=True)
