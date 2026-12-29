// Gera showroom/3d/fotos: o carro 3D já desenhado em vários ângulos, para aparelhos sem WebGL2 (centrais multimídia).
//   node tools/carro3d/gerar_fotos.cjs [pasta de saída]      (precisa de playwright e python3 com Pillow e numpy)
// Cada ângulo tem 4 camadas: a = carro com pintura preta e sem luz do salão; d = o que a pintura branca acrescenta;
// e = o que a luz do salão acrescenta; r = reflexo no piso. O app colore d e e na hora (showroom/3d/carro2d no index.html).
const { chromium } = require('playwright'), http = require('http'), fs = require('fs'), path = require('path'), { execFileSync } = require('child_process');
const root = path.join(__dirname, '../..'), out = path.resolve(process.argv[2] || path.join(root, 'showroom/3d/fotos')), tmp = fs.mkdtempSync('/tmp/fotos-');
const KINDS = { sedan: [4270, 1510], hatch: [3880, 1520], perua: [4320, 1520], suv: [4200, 1620], picape: [4620, 1610] }, W = 1600, H = 1000, Z = 2.4, STEP = 10;
const PAINTS = ['#3A4048', '#B9BFC6', '#EEF0F2', '#0D0F12', '#A3101C', '#173F7A', '#6B5B4B', '#1E4D38', '#E2A712', '#D9560F'];
(async () => {
  const srv = http.createServer((q, r) => { const f = path.join(root, decodeURI(q.url)); if (q.url === '/') { r.setHeader('content-type', 'text/html'); return r.end('<body>'); } fs.readFile(f, (e, d) => { r.setHeader('content-type', f.endsWith('.js') ? 'text/javascript' : 'application/octet-stream'); e ? (r.statusCode = 404, r.end()) : r.end(d); }); }).listen(0);
  const url = 'http://localhost:' + srv.address().port + '/';
  const work = async kinds => {
    const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] }), p = await b.newPage(); await p.goto(url);
    for (const [k, yaws] of kinds) {
      await p.evaluate(async ([k, d]) => { window.L = window.L || await import('/showroom/3d/carro3d.js'); await L.setCar(k, { L: d[0], H: d[1] }, ' '); }, [k, KINDS[k]]);
      const shot = async (name, yaw, color, accent, refl) => { const u = await p.evaluate(([yaw, color, accent, refl, W, H, Z]) => { let u; L.render({ fw: W, fh: H, x: 0, y: 0, W, H }, yaw, color, accent, Z, (im, n) => { if (n === (refl ? 'reflexo' : 'carro')) u = im.toDataURL(); }); return u; }, [yaw, color, accent, !!refl, W, H, Z]); fs.writeFileSync(path.join(tmp, name + '.png'), Buffer.from(u.split(',')[1], 'base64')); };
      for (const y of yaws) { const n = `${k}-${y}`; await shot(n + '-k', y, '#000000', '#000000'); await shot(n + '-w', y, '#ffffff', '#000000'); await shot(n + '-l', y, '#000000', '#ffffff'); await shot(n + '-r', y, '#50565e', '#000000', true); }
      // onde fica a placa: a diferença entre com e sem texto, a 30 graus, dá a profundidade da frente do carro
      front[k] = await p.evaluate(async ([k, d, W, H, Z]) => {
        const px = async t => { await L.setCar(k, { L: d[0], H: d[1] }, t); let r; L.render({ fw: W, fh: H, x: 0, y: 0, W, H }, 30, '#000000', '#000000', Z, (im, n) => { if (n === 'carro') { const c = document.createElement('canvas'); c.width = W; c.height = H; const g = c.getContext('2d'); g.drawImage(im, 0, 0); r = g.getImageData(0, 0, W, H).data; } }); return r; };
        const a = await px(' '), b = await px('HHHHHH'); let sx = 0, n = 0; for (let i = 0; i < a.length; i += 4) { const q = Math.abs(a[i] - b[i]); if (q > 25) { sx += i / 4 % W * q; n += q; } }
        const u = (sx / n + .5) / W, py = k === 'suv' ? .645 : k === 'picape' ? .635 : .535, fy = .1 / Math.hypot(.1, 11.8), fz = -11.8 / Math.hypot(.1, 11.8), A = Math.PI / 6;
        let best = [9, 0]; for (let z = 1.6; z < 2.6; z += .002) { const x = .42 * Math.sin(2 * A) - z * Math.sin(A), zz = Z + z * Math.cos(A), dd = (py - 1.45) * fy + (zz - 8.8) * fz, e = Math.abs((x / dd / .72 + 1) / 2 - u); if (e < best[0]) best = [e, z]; }
        return +best[1].toFixed(3);
      }, [k, KINDS[k], W, H, Z]);
      if (k === 'hatch' && yaws.includes(30)) for (const [i, c] of PAINTS.entries()) await shot('paint-' + i, 30, c, '#000000');
    }
    await b.close();
  };
  const front = {}, jobs = []; for (const k of Object.keys(KINDS)) { const all = []; for (let y = 0; y <= 180; y += STEP) all.push(y); jobs.push([k, all]); }
  if (process.env.SO_PLACA) jobs.forEach(j => { j[1] = []; });
  await Promise.all(jobs.map(j => work([j]))); srv.close(); if (process.env.SO_PLACA) return console.log(JSON.stringify(front));
  fs.mkdirSync(out, { recursive: true });
  console.log(execFileSync('python3', [path.join(__dirname, 'juntar_fotos.py'), tmp, out, String(STEP), String(W), String(H), String(Z), JSON.stringify(front)]).toString());
})();
