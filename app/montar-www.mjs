// Monta a pasta www do app a partir da página do site.
// O WebView de centrais multimídia baratas é de 2017-2018 e não entende JavaScript nem CSS atuais:
// uma única palavra desconhecida impede o código inteiro de rodar e a tela vira um desenho parado.
// Aqui o JavaScript é convertido para o Chrome 61 e o CSS ganha regras de reserva, que só valem
// quando o começo do index.html marca o <html> com old-gap, old-mix, old-min ou old-dvh.
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import esbuild from 'esbuild';
import postcss from 'postcss';

const here = dirname(fileURLToPath(import.meta.url)), root = join(here, '..'), www = join(here, 'www');
const TARGET = 'chrome61';

const js = code => esbuild.transformSync(code, { target: TARGET, charset: 'utf8', supported: { 'dynamic-import': true, 'import-meta': true } }).code;

/* ---------- CSS ---------- */
// separa por vírgula ou espaço só fora dos parênteses
function split(s, sep) {
  const out = []; let d = 0, cur = '';
  for (const ch of s) {
    if (ch === '(') d++; if (ch === ')') d--;
    if (d === 0 && (sep === ' ' ? /\s/.test(ch) : ch === sep)) { if (cur.trim()) out.push(cur.trim()); cur = ''; } else cur += ch;
  }
  if (cur.trim()) out.push(cur.trim());
  return out;
}
// troca cada chamada fn(...) pelo resultado de f(argumentos), de dentro para fora
function calls(value, re, f) {
  for (;;) {
    let m, last = null; const g = new RegExp(re.source, 'g');
    while ((m = g.exec(value))) last = m;
    if (!last) return value;
    const start = last.index, open = start + last[0].length - 1; let d = 0, i = open;
    for (; i < value.length; i++) { if (value[i] === '(') d++; if (value[i] === ')' && --d === 0) break; }
    value = value.slice(0, start) + f(split(value.slice(open + 1, i), ',')) + value.slice(i + 1);
  }
}
const NAMED = { 'var(--glow)': [31, 199, 174, 1], currentColor: [142, 153, 168, 1], transparent: null };
function rgba(c) {
  if (c in NAMED) return NAMED[c];
  let m = c.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
  if (m) { const h = m[1].length === 3 ? [...m[1]].map(x => x + x).join('') : m[1]; return [0, 2, 4].map(i => parseInt(h.slice(i, i + 2), 16)).concat(1); }
  m = c.match(/^rgba?\(([^)]+)\)$/);
  if (m) { const p = m[1].split(',').map(Number); return p.length === 3 ? [...p, 1] : p; }
  throw new Error('Cor sem reserva no color-mix: ' + c);
}
function mix([space, a, b]) {
  if (space !== 'in srgb') throw new Error('color-mix não previsto: ' + space);
  const ma = a.match(/^(.*?)\s+([\d.]+)%$/), p = ma ? +ma[2] / 100 : 0.5;
  const A = rgba(ma ? ma[1] : a) || [0, 0, 0, 0], B = rgba(b.replace(/\s+[\d.]+%$/, '')) || [0, 0, 0, 0];
  const al = A[3] * p + B[3] * (1 - p), ch = i => al ? Math.round((A[i] * A[3] * p + B[i] * B[3] * (1 - p)) / al) : 0;
  return `rgba(${ch(0)},${ch(1)},${ch(2)},${+al.toFixed(3)})`;
}
const oldMin = v => calls(v, /(?<![\w-])(?:min|max)\(/, a => a[0]);
const oldDvh = v => v.replace(/([\d.])dvh/g, '$1vh');
const oldMix = v => calls(v, /color-mix\(/, mix);

function css(code) {
  const ast = postcss.parse(code), flexGap = new Set();
  ast.walkRules(rule => {
    if (rule._new) return;
    if (rule.parent.type === 'atrule' && /keyframes/.test(rule.parent.name)) return;
    const sels = rule.selectors, extra = [];
    // regra de reserva: mesma regra, com a marca do <html> na frente
    const add = (mark, decls, tail = '') => extra.push(postcss.rule({ selectors: sels.map(s => /^html\b/.test(s) ? s.replace(/^html/, 'html.' + mark) + tail : s === ':root' ? `html.${mark}${tail}` : `html.${mark} ${s}${tail}`), nodes: decls.map(([prop, value]) => postcss.decl({ prop, value })) }));
    const get = p => { let v; rule.each(n => { if (n.type === 'decl' && n.prop === p) v = n.value; }); return v; };
    rule.each(n => {
      if (n.type !== 'decl' || n._new) return;
      if (n.prop === 'inset') {
        const v = split(n.value, ' '), [t, r = t, b = t, l = r] = v;
        for (const [prop, value] of [['top', t], ['right', r], ['bottom', b], ['left', l]]) { const d = postcss.decl({ prop, value }); d._new = 1; n.before(d); }
        n.remove(); return;
      }
      const tests = [['old-mix', oldMix], ['old-min', oldMin], ['old-dvh', oldDvh]].filter(([, f]) => f(n.value) !== n.value);
      if (tests.length) { const v = tests.reduce((x, [, f]) => f(x), n.value); for (const [mark] of tests) add(mark, [[n.prop, v]]); }
      if (n.prop === 'gap' || n.prop === 'row-gap' || n.prop === 'column-gap') { const d = postcss.decl({ prop: 'grid-' + n.prop, value: n.value }); d._new = 1; n.before(d); }
    });
    // espaço entre itens de flex vira margem
    const gap = get('gap'), disp = get('display') || '', dir = get('flex-direction') || '';
    if (/flex/.test(disp) || (gap && !/grid/.test(disp) && (dir || sels.some(s => flexGap.has(s))))) {
      const [rg, cg = rg] = gap ? split(gap, ' ') : [];
      if (gap) {
        sels.forEach(s => flexGap.add(s));
        if (/column/.test(dir)) add('old-gap', [['margin-left', '0'], ['margin-top', rg]], '>*+*');
        else if (/wrap/.test(get('flex-wrap') || '')) add('old-gap', [['margin', `0 ${cg} ${rg} 0`]], '>*');
        else {
          add('old-gap', [['margin-left', cg]], '>*+*');
          add('old-gap', [['margin-right', cg]], '>svg:first-child:last-child'); add('old-gap', [['margin-right', cg]], '>i:first-child:last-child'); // ícone seguido de texto solto
        }
      }
    } else if (/grid/.test(disp) && sels.some(s => flexGap.has(s))) add('old-gap', [['margin', '0']], '>*+*');
    let at = rule; for (const x of extra) { at.after(x); at = x; x._new = 1; }
  });
  return ast.toString();
}

/* ---------- montagem ---------- */
let html = readFileSync(join(root, 'index.html'), 'utf8');
html = html.replace(/<style>([\s\S]*?)<\/style>/g, (_, c) => `<style>${css(c)}</style>`)
  .replace(/<script>([\s\S]*?)<\/script>/g, (_, c) => `<script>\n${js(c).replace(/<\/script/g, '<\\/script')}</script>`);
rmSync(www, { recursive: true, force: true });
mkdirSync(www, { recursive: true });
writeFileSync(join(www, 'index.html'), html);
for (const f of ['catalogo.json', 'obdb.json', 'dtc', 'showroom']) cpSync(join(root, f), join(www, f), { recursive: true });
const lib = join(www, 'showroom/3d/carro3d.js');
writeFileSync(lib, js(readFileSync(lib, 'utf8')));
console.log('www montada para ' + TARGET + ' (' + Math.round(html.length / 1024) + ' KB)');
