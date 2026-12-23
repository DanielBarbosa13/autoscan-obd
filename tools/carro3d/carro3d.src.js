// Carro 3D do Painel (sem foto). Gera showroom/3d/carro3d.js:
//   npm i three esbuild && npx esbuild tools/carro3d/carro3d.src.js --bundle --minify --format=esm --outfile=showroom/3d/carro3d.js
import * as T from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { MeshoptDecoder } from 'three/addons/libs/meshopt_decoder.module.js';

// medidas de cada modelo base (metros): comprimento, altura, raio da roda e eixos
export const KINDS = { sedan: [4.27, 1.51, .302, .80, 3.35], hatch: [3.88, 1.52, .302, .79, 3.23], perua: [4.32, 1.52, .302, .80, 3.36], suv: [4.20, 1.62, .345, .82, 3.45], picape: [4.62, 1.61, .34, .84, 3.62] };
const std = (c, r, m = 0, e = 0, i = 1) => new T.MeshStandardMaterial({ color: c, roughness: r, metalness: m, emissive: e, emissiveIntensity: i });
const paint = new T.MeshPhysicalMaterial({ color: 0x3a4048, metalness: .5, roughness: .36, clearcoat: 1, clearcoatRoughness: .03 });
const MAT = { paint, mirror: paint, handle: paint, plastic: std(0x15171a, .62), glass: std(0x05070a, .05, .3), cavity: std(0x020203, .9), chrome: std(0x5d6570, .28, .95), slats: std(0x1c1f23, .35, .5), drl: std(0xffffff, .4, 0, 0xeaf4ff, 2.4), taillight: std(0x330000, .4, 0, 0xff1a10, 1.8), projector: std(0xffffff, .3, 0, 0xeef5ff, 1.7), dark: std(0x0a0b0d, .5), plate: std(0x0b0c0e, .45), w_tire: std(0x0c0c0d, .85), w_rim: std(0xc3c8ce, .24, .9), w_disc: std(0x555a60, .4, .9),
  lens: new T.MeshPhysicalMaterial({ color: 0xffffff, transparent: true, opacity: .14, roughness: .02, clearcoat: 1 }), redlens: new T.MeshPhysicalMaterial({ color: 0x8a0008, transparent: true, opacity: .5, roughness: .05, clearcoat: 1 }) };

let R, scene, cam, holder, pm, env, envKey, cur = '', plateMesh, plateCv;
const cache = {};
function init() {
  R = new T.WebGLRenderer({ alpha: true, antialias: true, powerPreference: 'low-power' }); R.setClearColor(0, 0); R.toneMapping = T.ACESFilmicToneMapping; R.toneMappingExposure = 1.15;
  scene = new T.Scene(); holder = new T.Group(); scene.add(holder); pm = new T.PMREMGenerator(R);
  // mesma câmera das imagens de fundo (tools/gerar_showroom.py, "frente")
  cam = new T.PerspectiveCamera(2 * Math.atan(18 / 25 / 1.6) * 180 / Math.PI, 1.6, .1, 60); cam.position.set(0, 1.45, 8.8); cam.lookAt(0, 1.55, -3);
  const d = new T.DirectionalLight(0xe8f0ff, 1.5); d.position.set(1.5, 6, 6); scene.add(d);
  plateCv = document.createElement('canvas'); plateCv.width = 512; plateCv.height = 160;
  plateMesh = new T.Mesh(new T.PlaneGeometry(.39, .122), new T.MeshStandardMaterial({ roughness: .45, map: new T.CanvasTexture(plateCv) })); plateMesh.material.map.colorSpace = T.SRGBColorSpace;
}
// o próprio salão refletido na lataria: teto claro com colmeia, faixas na cor escolhida, piso escuro
function setEnv(accent) {
  if (envKey === accent) return; envKey = accent;
  const e = new T.Scene(), box = (w, h, d, x, y, z, c, i, ry = 0, rz = 0) => { const m = new T.Mesh(new T.BoxGeometry(w, h, d), new T.MeshBasicMaterial({ color: new T.Color(c).multiplyScalar(i) })); m.position.set(x, y, z); m.rotation.set(0, ry, rz); e.add(m); };
  e.background = new T.Color(0x0c0f14); box(16, .1, 20, 0, -.7, 0, 0x050608, 1);
  box(5.2, .1, 9, 0, 4.6, 0, 0xdde8ff, 4.6);
  for (const s of [-1, 1]) { box(.1, .13, 14, s * 5.6, .8, 0, accent, 11); box(.1, .13, 14, s * 5.6, 3.1, 0, accent, 11); for (const z of [-4, 0, 4]) box(.1, .13, 3.2, s * 5.6, 1.95, z, accent, 9); box(.1, 1.6, 9, s * 7, 2, 0, 0x9fb4d0, .35); }
  box(11, .13, .1, 0, 3.2, -8, accent, 10); box(11, .13, .1, 0, 3.4, 9, accent, 6); box(7, 1.8, .1, 0, 2.6, 10, 0xcfe0ff, 1.1);
  env?.dispose(); env = pm.fromScene(e, .02); scene.environment = env.texture; e.traverse(o => { o.geometry?.dispose(); o.material?.dispose(); });
}
async function load(kind) {
  if (!cache[kind]) { const l = new GLTFLoader(); l.setMeshoptDecoder(MeshoptDecoder); cache[kind] = l.loadAsync(new URL(kind + '.glb', import.meta.url).href).catch(e => { delete cache[kind]; throw e; }); }
  return (await cache[kind]).scene;
}
/** monta o carro: kind, medidas reais em mm {L,H} e texto da placa */
export async function setCar(kind, dims, label) {
  if (!R) init(); const key = [kind, dims.L, dims.H, label].join('|'); if (key === cur) return;
  const src = await load(kind), [L, H, rw, a1, a2] = KINDS[kind], cl = (v, a, b) => Math.min(b, Math.max(a, v)), sx = cl(dims.L / 1000 / L, .82, 1.28), sy = cl(dims.H / 1000 / H, .88, 1.16), sw = (sx + sy + 1) / 3;
  const car = new T.Group(), body = new T.Group(), wheel = new T.Group(); src.updateMatrixWorld(true); let front = 0, py = .5;
  src.traverse(o => { if (!o.isMesh) return; let n = o.name; for (let p = o; p && !MAT[n]; p = p.parent) n = p.name; const m = new T.Mesh(o.geometry, MAT[n] || MAT.dark); m.matrixAutoUpdate = false; m.matrix.copy(o.matrixWorld); (n.startsWith('w_') ? wheel : body).add(m); if (n === 'plate') { m.updateMatrixWorld(true); const b = new T.Box3().setFromObject(m); front = b.max.z; py = kind === 'suv' ? .645 : kind === 'picape' ? .635 : .535; } });
  const g = plateCv.getContext('2d'); g.fillStyle = '#0b0c0e'; g.fillRect(0, 0, 512, 160); g.fillStyle = '#e9edf2'; g.textAlign = 'center'; g.textBaseline = 'middle'; let z = 104; do g.font = `600 ${z -= 4}px Inter, Arial, sans-serif`; while (g.measureText(label).width > 470 && z > 30); g.fillText(label, 256, 86); plateMesh.material.map.needsUpdate = true;
  plateMesh.position.set(0, py, front + .002); body.add(plateMesh); body.scale.set(sw, sy, sx); car.add(body);
  for (const a of [a1, a2]) for (const s of [1, -1]) { const w = wheel.clone(); w.scale.setScalar(sy); w.rotation.y = s > 0 ? 0 : Math.PI; w.position.set(s * .715 * sw, rw * sy, (L / 2 - a) * sx); car.add(w); }
  car.userData = { hw: .80 * sw, hl: L * sx / 2 - .12 }; holder.clear(); holder.add(car); cur = key;
}
/** desenha: view = {fw,fh,x,y,W,H} (recorte do fundo), yaw em graus. put(canvas, camada) recebe 'reflexo' e depois 'carro' */
export function render(view, yaw, color, accent, z, put) {
  if (R.domElement.width !== view.W || R.domElement.height !== view.H) R.setSize(view.W, view.H, false);
  setEnv(accent); paint.color.set(color); const l = {}; paint.color.getHSL(l); paint.metalness = l.l > .6 ? .15 : .5; paint.roughness = l.l > .6 ? .3 : .36;
  cam.setViewOffset(view.fw, view.fh, view.x, view.y, view.W, view.H); cam.updateProjectionMatrix();
  holder.position.set(.42 * Math.sin(yaw * Math.PI / 90), 0, z); holder.rotation.y = -yaw * Math.PI / 180;
  holder.scale.set(1, -1, 1); R.render(scene, cam); put(R.domElement, 'reflexo');
  holder.scale.set(1, 1, 1); holder.updateMatrixWorld(true); const u = holder.children[0].userData, foot = (e) => { const p = []; for (let i = 0; i < 40; i++) { const a = i / 40 * 2 * Math.PI, q = v => Math.sign(v) * Math.abs(v) ** .45, v = new T.Vector3(q(Math.cos(a)) * (u.hw + e), 0, q(Math.sin(a)) * (u.hl + e)).applyMatrix4(holder.matrixWorld).project(cam); p.push([(v.x + 1) / 2 * view.W, (1 - v.y) / 2 * view.H]); } return p; };
  put(null, 'sombra', foot); R.render(scene, cam); put(R.domElement, 'carro');
}
