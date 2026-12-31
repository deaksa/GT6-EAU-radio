'use strict';
/* GT6 EAU Radio: the screen. The tuner itself lives behind window.Native (MainActivity.Bridge).
   Frequencies are the tuner's own units: FM in 10 kHz (9480 = 94.8 MHz), AM in kHz. */
const $ = s => document.querySelector(s);
const ZONES = [ // the vendor's band plans; index = the tuner's region number
  {name: 'Europe', FM: [8750, 10800, 10], AM: [522, 1620, 9]},
  {name: 'North America', FM: [8750, 10790, 20], AM: [530, 1710, 10]},
  {name: 'Latin America', FM: [8750, 10800, 10], AM: [520, 1620, 10]},
  {name: 'OIRT (65–74 MHz)', FM: [6500, 7400, 3], AM: [522, 1620, 9]},
  {name: 'Japan', FM: [7600, 9000, 10], AM: [522, 1629, 9]},
];
let presets = [];
let st = {ready: false, playing: false, freq: 0, band: 'FM', name: '', stereo: false, rds: false, zone: -1, error: ''};
let editing = false, sheet = null, dragFreq = null;

const plan = (band = st.band) => (ZONES[st.zone] || ZONES[0])[band];
const fmt = (f, band) => band === 'AM' ? String(f) : (f / 100).toFixed(f % 10 ? 2 : 1);
const unit = band => band === 'AM' ? 'kHz' : 'MHz';
/* One station can have several frequencies. Same rules as Stations.java. */
const stationKey = s => (s || '').normalize('NFD').replace(/[^\p{L}\p{N}]/gu, '').toUpperCase();
const same = (a, b) => stationKey(a).length >= 2 && stationKey(a) === stationKey(b);
const freqs = p => [p.freq, ...(p.alts || [])];
const find = (freq, band, but) => presets.find(p => p.id !== but && p.band === band && freqs(p).includes(freq));
const byName = (name, band) => band === 'FM' ? presets.find(p => p.band === 'FM' && same(p.rds, name)) : undefined;
function current(freq, band, name) {
  const f = find(freq, band), n = byName(name, band);
  if (!n) return f;
  if (freqs(n).includes(freq)) return n;
  return f && !f.rds ? f : n;
}
/* A stream belongs to a preset, whatever the tuner was last set to. */
const onAir = (freq = st.freq, name = st.name) => st.onId ? presets.find(p => p.id === st.onId) : st.online ? undefined : current(freq, st.band, name);
const GENRES = ['', 'News', 'Current affairs', 'Information', 'Sport', 'Education', 'Drama', 'Culture', 'Science', 'Varied', 'Pop',
  'Rock', 'Easy listening', 'Light classical', 'Classical', 'Other music', 'Weather', 'Finance', 'Children', 'Social affairs',
  'Religion', 'Phone-in', 'Travel', 'Leisure', 'Jazz', 'Country', 'National music', 'Oldies', 'Folk', 'Documentary', 'Alarm test', 'Alarm'];
const el = (tag, props = {}, ...kids) => {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...kids.filter(k => k != null));
  return e;
};
const save = () => {
  if (Native.savePresets(JSON.stringify(presets))) return true;
  toast("Your stations couldn't be saved. Check the unit's free storage.");
  return false;
};

/* ---- logos ---- */
const HUES = ['#a8482f', '#2f7a68', '#8a5a1e', '#3c669c', '#8b3f63', '#5c7030', '#6a549b', '#2d7486'];
function initials(p) {
  const words = (p.name || '').replace(/[^\p{L}\p{N} ]/gu, ' ').trim().split(/\s+/).filter(Boolean);
  if (!words.length) return p.freq ? String(p.band === 'AM' ? p.freq : Math.floor(p.freq / 100)) : '';
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}
function drawLogo(box, p) {
  const key = (p.logo || '') + '|' + initials(p);
  if (box.dataset.key === key) return box;
  box.dataset.key = key;
  box.className = 'logo';
  box.replaceChildren();
  const plain = () => {
    box.className = 'logo';
    const t = initials(p);
    box.style.background = HUES[[...t].reduce((a, c) => a * 31 + c.charCodeAt(0) >>> 0, 7) % HUES.length];
    box.replaceChildren(t);
  };
  if (!p.logo) { plain(); return box; }
  box.style.background = '';
  box.classList.add('pic');
  box.append(el('img', {src: 'logos/' + p.logo, alt: '', onerror: plain}));
  return box;
}
const logoBox = p => drawLogo(el('div'), p);

/* Presets without a logo get the most probable one, one after the other. `auto` marks such a pick;
   `noLogo` means the listener removed it, so leave the station alone. */
let autoOn = Native.autoLogos(), autoBusy = false;
const autoTried = new Set();
const autoKey = p => [p.id, p.name, p.rds].join('|');
function autoLogos() {
  if (!autoOn || autoBusy) return;
  const p = presets.find(x => !x.logo && !x.noLogo && (x.name || x.rds) && !autoTried.has(autoKey(x)));
  if (!p) return;
  autoBusy = true;
  autoTried.add(autoKey(p));
  Native.autoLogo(p.id, p.name || '', p.rds || '');
}
window.onAutoLogo = r => {
  if (r.id.startsWith('edit')) { if (sheet && sheet.onAuto) sheet.onAuto(r); return; }
  autoBusy = false;
  if (r.offline) { setTimeout(() => { autoTried.clear(); autoLogos(); }, 60000); return; }
  if (r.file) {
    const before = presets;
    presets = presets.map(p => p.id === r.id && !p.logo && !p.noLogo ? {...p, logo: r.file, auto: true} : p);
    if (!save()) { presets = before; return; }
    renderGrid();
  }
  autoLogos();
};

/* ---- main screen ---- */
const PLAY = '<svg viewBox="0 0 24 24"><path d="M7 4v16l13-8z"/></svg>';
const STOP = '<svg viewBox="0 0 24 24"><path d="M6 6h12v12H6z"/></svg>';
function render() {
  const freq = dragFreq ?? st.freq;
  const rds = dragFreq == null ? st.name : '';
  const p = onAir(freq, rds);
  drawLogo($('#nowLogo'), p || {name: rds, freq, band: st.band});
  $('#nowName').textContent = st.online && !p ? 'Testing a stream' : p && p.name || rds || (freq ? 'Unnamed station' : 'Radio');
  let sub = '';
  if (st.online) sub = st.stream === 'playing' ? 'Internet stream' : 'Connecting to the stream…';
  else if (st.error === 'stream') sub = 'The internet stream isn’t answering';
  else if (st.error === 'no-gateway') sub = 'No tuner found on this unit';
  else if (st.error === 'focus') sub = 'Another app is holding the sound';
  else if (st.error) sub = 'The tuner is not answering';
  else if (!st.ready) sub = 'Connecting to the tuner…';
  else if (!st.playing) sub = 'Stopped';
  else if (st.traffic) sub = 'Traffic announcement';
  else if (st.hunting) sub = 'Finding the best frequency…';
  else sub = [p && p.name && rds && !same(rds, p.name) ? rds : '', st.band === 'FM' && GENRES[st.genre] || '',
    st.stereo ? 'Stereo' : '', st.tp ? 'Traffic news' : ''].filter(Boolean).join(', ');
  $('#nowSub').classList.toggle('alert', !!st.traffic);
  for (const k of ['af', 'ta']) {
    $('#' + k).hidden = st.band !== 'FM';
    $('#' + k).disabled = !st.ready || st.online;
    $('#' + k).classList.toggle('on', !!st[k]);
    $('#' + k).setAttribute('aria-pressed', !!st[k]);
  }
  $('#nowSub').textContent = sub || '\u00a0';
  $('#freqNum').textContent = st.online ? 'Online' : freq ? fmt(freq, st.band) : '--.-';
  $('#freqUnit').textContent = st.online ? '' : unit(st.band);
  $('#play').innerHTML = st.playing ? STOP : PLAY;
  $('#play').setAttribute('aria-label', st.playing ? 'Stop' : 'Play');
  $('#keep').textContent = p ? 'Edit this station' : 'Save this station';
  $('#keep').className = p ? '' : 'main';
  $('#keep').disabled = !freq || (st.online && !p);
  $('#online').hidden = !(st.online || p && p.stream);
  $('#online').textContent = st.online ? 'Back to FM' : 'Listen online';
  if (st.online && p && p.band === 'AM') $('#online').textContent = 'Back to AM';
  for (const b of $('#controls').children) b.disabled = !st.ready && !(st.online && b.id === 'play');
  $('#band').children[0].classList.toggle('on', st.band === 'FM');
  $('#band').children[1].classList.toggle('on', st.band === 'AM');
  $('#grid').querySelectorAll('.tile[data-id]').forEach(t => {
    t.classList.toggle('on', !!p && t.dataset.id === p.id);
  });
  drawNeedle(freq);
}
function renderGrid() {
  const g = $('#grid');
  g.classList.toggle('editing', editing);
  $('#editBtn').classList.toggle('on', editing);
  $('#editBtn').textContent = editing ? 'Done' : 'Edit';
  $('#editBtn').disabled = !presets.length;
  if (!presets.length) {
    g.replaceChildren(el('div', {className: 'empty'},
      el('h2', {textContent: 'No stations saved yet'}),
      el('p', {textContent: 'Scan finds what you can receive here and lets you pick what to keep. You can also tune by hand and save.'}),
      el('div', {className: 'row'},
        el('button', {className: 'main', textContent: 'Scan for stations', onclick: openScan}),
        el('button', {textContent: 'Copy from the stock radio', onclick: importStock}))));
  } else {
    g.replaceChildren(...presets.map(tile), ...(editing ? [
      el('button', {className: 'tile add', textContent: 'Add a station', onclick: () => openEditor(null)}),
      ...(twins().length ? [el('button', {className: 'tile add', textContent: `Merge ${twins().length} duplicate${twins().length > 1 ? 's' : ''}`, onclick: merge})] : [])] : []));
  }
  drawDial();
  render();
  autoLogos();
}
function tile(p) {
  const t = el('button', {className: 'tile'}, logoBox(p),
    el('div', {}, el('b', {textContent: p.name || 'Unnamed station'}),
      el('span', {textContent: fmt(p.freq, p.band) + (p.band === 'AM' ? ' AM' : '') + ((p.alts || []).length ? `, ${p.alts.length} more` : '') + (p.stream ? ', online' : '')})));
  t.dataset.id = p.id;
  let timer, held = false;
  const cancel = () => clearTimeout(timer);
  t.onpointerdown = () => { held = false; timer = setTimeout(() => { held = true; openEditor(p); }, 650); };
  t.onpointerup = t.onpointerleave = t.onpointercancel = cancel;
  t.oncontextmenu = e => e.preventDefault();
  t.onclick = () => {
    cancel();
    if (held) return;
    if (editing) openEditor(p); else tunePreset(p);
  };
  return t;
}
function tune(freq, band = st.band) {
  if (!st.ready) { toast('The tuner is not connected.'); return; }
  st = {...st, freq, band, name: '', online: false, onId: ''};
  Native.tune(freq, band === 'FM');
  render();
}
function tunePreset(p) {
  if (!st.ready) { toast('The tuner is not connected.'); return; }
  st = {...st, freq: p.freq, band: p.band, name: '', online: false, onId: ''};
  Native.tunePreset(p.id);
  render();
}
/* Presets that are the same station as an earlier one: by RDS name where known, else by saved name. */
function twins() {
  const out = [];
  presets.forEach((p, i) => {
    if (p.band !== 'FM') return;
    const first = presets.slice(0, i).find(q => q.band === 'FM' && (p.rds && q.rds ? same(p.rds, q.rds)
      : same(p.rds || p.name, q.rds || q.name) || same(p.name, q.name)));
    if (first) out.push([first.id, p.id]);
  });
  return out;
}
function merge() {
  const before = presets;
  let n = 0;
  for (let t; (t = twins()[0]); n++) {
    const p = presets.find(x => x.id === t[1]);
    presets = presets.filter(x => x !== p).map(x => x.id !== t[0] ? x : {...x, ...(p.logo && (!x.logo || x.auto && !p.auto) ? {logo: p.logo, auto: !!p.auto, noLogo: false} : {}), stream: x.stream || p.stream || '', rds: x.rds || p.rds || '',
      alts: [...new Set([...(x.alts || []), ...freqs(p)])].filter(f => f !== x.freq)});
  }
  if (!save()) { presets = before; return; }
  renderGrid();
  toast(`${n} duplicate${n > 1 ? 's' : ''} merged`, 'Undo', () => { presets = before; save(); renderGrid(); });
}
function step(dir) {
  const [min, max, inc] = plan();
  let f = min + (Math.round((st.freq - min) / inc) + dir) * inc;
  if (f > max) f = min;
  if (f < min) f = max - (max - min) % inc;
  tune(f);
}

/* ---- dial ---- */
const NS = 'http://www.w3.org/2000/svg';
const svg = (tag, attrs, text) => {
  const e = document.createElementNS(NS, tag);
  for (const k in attrs) e.setAttribute(k, attrs[k]);
  if (text != null) e.textContent = text;
  return e;
};
const PAD = 44;
const dialX = f => { const [a, b] = plan(); return PAD + (f - a) / (b - a) * ($('#dial').clientWidth - 2 * PAD); };
let dialKey = '';
function drawDial() {
  const w = $('#dial').clientWidth, h = $('#dial').clientHeight;
  dialKey = [w, h, st.band, st.zone].join();
  const [a, b] = plan(), am = st.band === 'AM', s = $('#dialSvg');
  const small = am ? 20 : b - a > 1500 ? 20 : 10, big = am ? 100 : b - a > 1500 ? 200 : 100;
  s.replaceChildren();
  for (let f = Math.ceil(a / small) * small; f <= b; f += small) {
    const x = dialX(f), major = f % big === 0;
    s.append(svg('line', {class: major ? 'tick big' : 'tick', x1: x, x2: x, y1: h - 12 - (major ? 24 : 12), y2: h - 12}));
    if (major) s.append(svg('text', {x, y: h - 46}, am ? f : f / 100));
  }
  for (const p of presets) if (p.band === st.band) for (const f of freqs(p)) {
    if (f >= a && f <= b) s.append(svg('circle', {class: 'pre', cx: dialX(f), cy: 13, r: 4.5}));
  }
  s.append(svg('rect', {class: 'needle', id: 'needle', width: 5, height: h, rx: 2.5, y: 0}));
}
function drawNeedle(freq) {
  if (dialKey !== [$('#dial').clientWidth, $('#dial').clientHeight, st.band, st.zone].join()) drawDial();
  const [a, b] = plan();
  $('#needle').setAttribute('x', dialX(Math.min(b, Math.max(a, freq || a))) - 2.5);
  const d = $('#dial');
  d.setAttribute('aria-valuemin', a); d.setAttribute('aria-valuemax', b);
  d.setAttribute('aria-valuenow', freq); d.setAttribute('aria-valuetext', fmt(freq, st.band) + ' ' + unit(st.band));
}
function dialFreq(e) {
  const [a, b, inc] = plan();
  const f = a + (e.clientX - PAD) / ($('#dial').clientWidth - 2 * PAD) * (b - a);
  // A fingertip covers several channels, so a saved station nearby wins.
  const near = presets.filter(p => p.band === st.band)
    .flatMap(freqs).map(f => [Math.abs(dialX(f) - e.clientX), f]).sort((x, y) => x[0] - y[0])[0];
  if (near && near[0] < 5) return near[1];
  const snapped = a + Math.round((f - a) / inc) * inc;
  return Math.min(b - (b - a) % inc, Math.max(a, snapped));
}
$('#dial').onpointerdown = e => {
  if (!st.ready) return;
  $('#dial').setPointerCapture(e.pointerId);
  dragFreq = dialFreq(e); render();
};
$('#dial').onpointermove = e => { if (dragFreq != null) { dragFreq = dialFreq(e); render(); } };
$('#dial').onpointerup = () => { if (dragFreq != null) { const f = dragFreq; dragFreq = null; tune(f); } };
$('#dial').onpointercancel = () => { dragFreq = null; render(); };
$('#dial').onkeydown = e => { if (e.key === 'ArrowLeft') step(-1); if (e.key === 'ArrowRight') step(1); };
addEventListener('resize', () => { drawDial(); render(); });

/* ---- sheets ---- */
function openSheet(kind, title, body, ...actions) {
  sheet = kind;
  $('#toast').hidden = true;
  $('#sheet').replaceChildren(el('header', {}, el('h2', {textContent: title}), ...actions), body);
  $('#sheet').hidden = false;
}
function closeSheet() {
  sheet = null;
  $('#sheet').hidden = true;
  $('#sheet').replaceChildren();
}
window.goBack = () => {
  if (sheet && sheet.back) { sheet.back(); return true; }
  if (editing) { editing = false; renderGrid(); return true; }
  return false;
};
let toastTimer;
function toast(text, label, fn) {
  clearTimeout(toastTimer);
  const hide = () => { $('#toast').hidden = true; };
  $('#toast').replaceChildren(text, ...(label ? [el('button', {textContent: label, onclick: () => { hide(); fn(); }})] : []));
  $('#toast').hidden = false;
  toastTimer = setTimeout(hide, label ? 7000 : 4000);
}

/* ---- station editor ---- */
function openEditor(p) {
  const isNew = !p;
  const d = p ? {...p} : {id: '', name: '', freq: 0, band: st.band, logo: ''};
  editDraft(d, isNew ? null : p.id);
}
function keepCurrent() {
  const p = onAir();
  if (p) { openEditor(p); return; }
  editDraft({id: '', name: st.name, freq: st.freq, band: st.band, logo: '', rds: st.band === 'FM' ? st.name : ''}, null);
}
function editDraft(d, id) {
  let pos = id ? presets.findIndex(x => x.id === id) : presets.length;
  const total = id ? presets.length : presets.length + 1;
  const name = el('input', {id: 'fName', value: d.name, maxLength: 40, autocomplete: 'off', spellcheck: false});
  const freq = el('input', {id: 'fFreq', value: d.freq ? fmt(d.freq, d.band) : '', inputMode: 'decimal', autocomplete: 'off'});
  const alts = el('input', {id: 'fAlts', value: (d.alts || []).map(f => fmt(f, 'FM')).join('  '), inputMode: 'text', autocomplete: 'off', placeholder: 'None'});
  const altField = el('div', {className: 'field'}, el('label', {htmlFor: 'fAlts', textContent: 'Other frequencies for this station, with spaces between'}), alts);
  const stream = el('input', {id: 'fStream', value: d.stream || '', inputMode: 'url', autocomplete: 'off', spellcheck: false, placeholder: 'None'});
  let tested = false;
  const endTest = () => { if (tested) Native.testStream(''); tested = false; test.textContent = 'Test'; };
  const test = el('button', {textContent: 'Test', onclick: () => {
    if (tested) { endTest(); return; }
    const u = streamUrl(stream.value);
    if (!u) { toast('Enter an address that starts with http, or tap Find.'); return; }
    tested = true; test.textContent = 'Stop test';
    Native.testStream(u);
  }});
  const findStream = () => openSearch(true, name.value, s => {
    err.hidden = true;
    show();
    if (!s) return;
    stream.value = s.stream;
    if (!d.logo && s.url) Native.downloadLogo(s.url);
  });
  const err = el('p', {className: 'err', hidden: true});
  const box = logoBox(d);
  box.id = 'edLogo';
  const redraw = () => drawLogo(box, {...d, name: name.value});
  const remove = el('button', {textContent: 'Remove logo', hidden: !d.logo, onclick: () => setLogo('')});
  const autoNote = el('p', {className: 'note', textContent: 'Picked automatically', hidden: !d.auto});
  const setLogo = (file, auto = false) => {
    d.logo = file; d.auto = auto; d.noLogo = !file && !auto;
    remove.hidden = !file; autoNote.hidden = !(file && auto);
    redraw();
  };
  // The guess follows the name for as long as the listener hasn't decided otherwise.
  let asked = 0, askedFor = d.auto ? d.name : null;
  const guess = () => {
    const n = name.value.trim();
    if (!autoOn || d.noLogo || d.logo && !d.auto || n === askedFor || !n && !d.rds) return;
    askedFor = n;
    Native.autoLogo('edit' + ++asked, n, d.rds || '');
  };
  const onAuto = r => { if (r.id === 'edit' + asked && !r.offline && !d.noLogo && (!d.logo || d.auto) && (r.file || d.auto)) setLogo(r.file, true); };
  name.oninput = redraw;
  name.onchange = guess;

  const seg = el('div', {className: 'seg'});
  const drawSeg = () => (seg.replaceChildren(...['FM', 'AM'].map(b =>
    el('button', {textContent: b, className: d.band === b ? 'on' : '', onclick: () => { d.band = b; drawSeg(); }}))), altField.hidden = d.band !== 'FM');
  drawSeg();

  const place = el('span');
  const drawPlace = () => { place.textContent = `Place ${pos + 1} of ${total}`; earlier.disabled = pos === 0; later.disabled = pos >= total - 1; };
  const earlier = el('button', {textContent: 'Earlier', onclick: () => { pos--; drawPlace(); }});
  const later = el('button', {textContent: 'Later', onclick: () => { pos++; drawPlace(); }});
  drawPlace();

  const commit = () => {
    const f = parseFreq(freq.value, d.band);
    if (!f) {
      const [a, b] = plan(d.band);
      err.textContent = `Enter a frequency from ${fmt(a, d.band)} to ${fmt(b, d.band)} ${unit(d.band)}.`;
      err.hidden = false; return;
    }
    const bad = text => { err.textContent = text; err.hidden = false; };
    const more = [];
    for (const t of d.band === 'FM' ? alts.value.trim().split(/[\s;]+|,\s+/).filter(Boolean) : []) {
      const a = parseFreq(t, 'FM');
      if (!a) return bad(`“${t}” isn’t a frequency this tuner can reach.`);
      if (a !== f && !more.includes(a)) more.push(a);
    }
    for (const x of [f, ...more]) {
      const clash = find(x, d.band, id);
      if (clash) return bad(`${clash.name || 'Another station'} already uses ${fmt(x, d.band)}.`);
    }
    const url = streamUrl(stream.value);
    if (stream.value.trim() && !url) return bad('The stream address has to start with http:// or https://.');
    // A learned RDS name belongs to the frequencies, so it goes when none of them stays.
    const kept = !id || [f, ...more].some(x => freqs(d).includes(x));
    const out = {id: id || newId(), name: name.value.trim(), freq: f, band: d.band, logo: d.logo, auto: !!(d.logo && d.auto), noLogo: !!d.noLogo, alts: more, stream: url, rds: d.band === 'FM' && kept && d.rds || ''};
    const before = presets;
    presets = presets.filter(x => x.id !== id);
    presets.splice(pos, 0, out);
    if (!save()) { presets = before; return; }
    endTest(); closeSheet(); renderGrid();
  };
  const cancel = () => { endTest(); closeSheet(); };
  const del = () => {
    const before = presets.slice();
    presets = presets.filter(x => x.id !== id);
    if (!save()) { presets = before; return; }
    if (!presets.length) editing = false;
    endTest(); closeSheet(); renderGrid();
    toast(`${d.name || 'Station'} deleted`, 'Undo', () => { presets = before; save(); renderGrid(); });
  };
  const rds = st.name && d.freq === st.freq && d.band === st.band && st.name !== d.name
    ? el('button', {textContent: `Use “${st.name}”`, onclick: e => { name.value = st.name; e.target.remove(); redraw(); }}) : null;

  const show = () => openSheet({back: cancel, onLogo: f => setLogo(f), onAuto}, id ? 'Edit station' : 'Save station', body,
    id ? el('button', {className: 'danger', textContent: 'Delete', onclick: del}) : null,
    el('button', {textContent: 'Cancel', onclick: cancel}),
    el('button', {className: 'main', textContent: 'Save', onclick: () => {
      err.hidden = true;
      commit();
      if (!err.hidden) err.scrollIntoView({block: 'center'});
    }}));
  const body = el('div', {className: 'body scroll'}, el('div', {className: 'editor'},
    el('div', {className: 'side'}, box, autoNote,
      el('button', {textContent: 'Find logo online', onclick: () => openSearch(false, name.value, file => { show(); if (file) setLogo(file); })}),
      el('button', {textContent: 'Choose a picture', onclick: () => Native.pickLogo()}), remove),
    el('div', {},
      el('div', {className: 'field'}, el('label', {htmlFor: 'fName', textContent: 'Name'}),
        rds ? el('div', {className: 'two'}, name, rds) : name),
      el('div', {className: 'field'}, el('label', {htmlFor: 'fFreq', textContent: 'Frequency'}),
        el('div', {className: 'two'}, freq, seg), err), altField,
      el('div', {className: 'field'}, el('label', {htmlFor: 'fStream', textContent: 'Internet stream, for when the radio signal can’t be found'}),
        el('div', {className: 'find'}, stream, el('button', {textContent: 'Find', onclick: findStream}), test)),
      el('div', {className: 'row'}, earlier, place, later))));
  show();
  guess();
}
const streamUrl = t => { t = t.trim(); try { return /^https?:$/.test(new URL(t).protocol) ? t : ''; } catch (e) { return ''; } };
let lastId = 0;
const newId = () => { lastId = Math.max(Date.now(), lastId + 1); return 's' + lastId.toString(36); };
function parseFreq(text, band) {
  const n = parseFloat(text.trim().replace(',', '.'));
  if (!isFinite(n)) return 0;
  const f = band === 'AM' ? Math.round(n) : Math.round(n * 20) * 5; // FM to 0.05 MHz
  const [a, b] = plan(band);
  return f >= a && f <= b ? f : 0;
}
window.onLogo = r => {
  if (r.error) toast(r.error);
  if (sheet && sheet.onLogo && r.file) sheet.onLogo(r.file);
  if (sheet && sheet.onLogoFail && !r.file) sheet.onLogoFail();
};

/* ---- online search, for a logo or a stream ---- */
const COUNTRIES = ('AD AE AF AG AL AM AO AR AT AU AZ BA BB BD BE BF BG BH BI BJ BN BO BR BS BT BW BY BZ CA CD CF CG CH CI CL CM CN CO CR CU CV CY CZ DE DJ DK DM DO DZ EC EE EG ER ES ET FI FJ FO FR GA GB GD GE GH GI GL GM GN GQ GR GT GW GY HK HN HR HT HU ID IE IL IN IQ IR IS IT JM JO JP KE KG KH KM KR KW KZ LA LB LI LK LR LS LT LU LV LY MA MC MD ME MG MK ML MM MN MO MR MT MU MV MW MX MY MZ NA NE NG NI NL NO NP NZ OM PA PE PG PH PK PL PR PS PT PY QA RO RS RU RW SA SC SD SE SG SI SK SL SM SN SO SR SS SV SY TD TG TH TJ TL TM TN TR TT TW TZ UA UG US UY UZ VA VE VN XK YE ZA ZM ZW').split(' ');
const countryName = code => { try { return new Intl.DisplayNames(['en'], {type: 'region'}).of(code) || code; } catch (e) { return code; } };
function openSearch(streams, query, done) {
  const auto = el('option', {value: '', textContent: 'Where I am'});
  const country = el('select', {ariaLabel: 'Country to show first'}, auto, ...COUNTRIES.map(c => [countryName(c), c]).sort((a, b) => a[0].localeCompare(b[0]))
    .map(([n, c]) => el('option', {value: c, textContent: n})));
  country.value = Native.logoCountry();
  const byGps = el('button', {textContent: 'Find my country by GPS', onclick: () => { Native.askLocation(); byGps.hidden = true; }});
  const drawGps = () => { byGps.hidden = !!country.value || Native.hasLocation(); };
  drawGps();
  country.onchange = () => { Native.setLogoCountry(country.value); drawGps(); go(); };
  const input = el('input', {value: query, placeholder: 'Station name', autocomplete: 'off', spellcheck: false});
  const note = el('p', {className: 'note'});
  const results = el('div', {className: streams ? 'results found' : 'results'});
  const go = () => {
    const q = input.value.trim();
    results.replaceChildren();
    if (q.length < 2) { note.textContent = 'Type the station name to search.'; return; }
    note.textContent = 'Searching…';
    input.blur();
    Native.searchStations(q, country.value, streams);
  };
  input.onkeydown = e => { if (e.key === 'Enter') go(); };
  openSheet({
    back: () => done(null),
    onLogo: done,
    onLogoFail: () => { note.textContent = 'Pick another logo, or search again.'; results.querySelectorAll('button').forEach(b => { b.disabled = false; }); },
    onSearch: r => {
      const list = r && r.list;
      if (r && !country.value && r.country) auto.textContent = `Where I am: ${countryName(r.country)}`;
      if (!list) { note.textContent = 'The search needs internet. Check the connection and try again.'; return; }
      if (!list.length) { note.textContent = 'Nothing found. Try a shorter name, such as the first word.'; return; }
      note.textContent = streams ? 'Tap the station you want. You can test it afterwards.' : 'Tap the logo you want.';
      const near = list.filter(s => s.country === r.country), far = list.filter(s => s.country !== r.country);
      const head = text => el('h3', {textContent: text});
      const card = s => {
        if (streams) {
          const text = el('div', {}, el('b', {textContent: s.name || 'No name'}), el('br'), el('span', {textContent:
            [s.country !== r.country && s.country ? countryName(s.country) : '', /unknown/i.test(s.codec) ? '' : s.codec, s.bitrate ? s.bitrate + ' kbps' : ''].filter(Boolean).join(', ') || s.stream}));
          const box = el('div', {className: 'logo'});
          if (s.url) { box.classList.add('pic'); box.append(el('img', {src: s.url, alt: '', referrerPolicy: 'no-referrer', onerror: () => box.remove()})); }
          return el('button', {onclick: () => done(s)}, s.url ? box : null, text);
        }
        const pic = el('div', {className: 'logo pic'});
        const b = el('button', {onclick: () => {
          note.textContent = 'Downloading…';
          results.querySelectorAll('button').forEach(x => { x.disabled = true; });
          Native.downloadLogo(s.url);
        }}, pic, s.name, ...(s.country === r.country ? [] : [' ', el('small', {textContent: s.country && countryName(s.country)})]));
        pic.append(el('img', {src: s.url, alt: '', referrerPolicy: 'no-referrer', onerror: () => b.remove()}));
        return b;
      };
      results.replaceChildren(...(near.length ? [head(countryName(r.country)), ...near.map(card)] : []),
        ...(far.length ? [head(near.length ? 'Other countries' : `None in ${countryName(r.country) || 'your country'}, but elsewhere`), ...far.map(card)] : []));
    },
  }, streams ? 'Find a stream' : 'Find a logo', el('div', {className: 'body scroll'},
    el('div', {className: 'find'}, input, country, el('button', {className: 'main', textContent: 'Search', onclick: go})),
    el('div', {style: 'height:14px'}), note, byGps, results),
  el('button', {textContent: 'Back', onclick: () => done(null)}));
  go();
}
window.onSearch = r => { if (sheet && sheet.onSearch) sheet.onSearch(r); };

/* ---- scan: seek round the band once, note where the tuner stops ---- */
const SCAN = {settle: 900, name: 2600, timeout: 15000};
window.SCAN = SCAN;
let scan = null;
function openScan() {
  if (!st.ready) { toast('The tuner is not connected.'); return; }
  const note = el('p', {className: 'note'});
  const list = el('div', {className: 'found', style: 'margin-top:14px'});
  const add = el('button', {className: 'main', disabled: true, textContent: 'Add stations'});
  const stop = el('button', {textContent: 'Stop scan'});
  const cancel = el('button', {textContent: 'Cancel'});
  const found = [];
  const start = {freq: st.freq, band: st.band};
  // With TA on, this tuner's seek skips every station without traffic news.
  const hadTa = st.ta;
  if (hadTa) Native.rdsKey(true);
  const run = scan = {alive: true, changed: 0};
  const label = () => {
    const n = found.filter(f => f.on).length;
    add.textContent = n ? `Add ${n} station${n > 1 ? 's' : ''}` : 'Add stations';
    add.disabled = !n || run.alive;
  };
  const leave = () => { run.alive = false; scan = null; closeSheet(); if (hadTa) Native.rdsKey(true); if (start.freq) tune(start.freq, start.band); };
  cancel.onclick = leave;
  stop.onclick = () => { run.alive = false; };
  add.onclick = () => {
    const before = presets;
    for (const f of found.filter(x => x.on)) {
      presets = f.into ? presets.map(p => p.id === f.into ? {...p, alts: [...new Set([...(p.alts || []), f.freq, ...f.alts])]} : p)
        : [...presets, {id: newId(), name: f.name, freq: f.freq, band: f.band, logo: '', alts: f.alts, rds: f.band === 'FM' ? f.name : ''}];
    }
    if (!save()) { presets = before; return; }
    leave(); renderGrid();
  };
  openSheet({back: leave}, 'Scan ' + st.band, el('div', {className: 'body scroll'}, note, list), cancel, stop, add);
  const draw = f => {
    const text = el('div', {}, el('b', {textContent: f.name || 'No name sent'}), el('br'),
      el('span', {textContent: [f.freq, ...f.alts].map(x => fmt(x, f.band)).join(', ') + ' ' + unit(f.band)
        + (f.saved ? ', already saved' : f.into ? ', new for a saved station' : '')}));
    const mark = el('div', {className: 'box'});
    mark.innerHTML = '<svg viewBox="0 0 24 24"><path d="M5 13l5 5L20 7"/></svg>';
    const b = el('button', {className: f.on ? 'on' : '', disabled: f.saved, onclick: () => { f.on = !f.on; b.classList.toggle('on', f.on); label(); }}, mark, text);
    if (f.el) f.el.replaceWith(b); else list.append(b);
    f.el = b;
    b.scrollIntoView({block: 'nearest'});
  };
  const wait = ms => new Promise(r => setTimeout(r, ms));
  (async () => {
    const [min, max] = plan();
    let last = min, stuck = 0;
    note.textContent = 'Going up the band. This takes a minute or two, and the radio plays each station it finds.';
    tune(min);
    await wait(SCAN.settle);
    let stops = 0;
    while (run.alive && stops++ < 80) {
      const t0 = Date.now();
      const from = st.freq;
      run.changed = 0;
      Native.seek(true);
      // Some tuners report every step of a seek, so wait until the number stands still.
      while (run.alive && Date.now() - t0 < SCAN.timeout && !(run.changed && Date.now() - run.changed > SCAN.settle)) await wait(60);
      if (!run.alive) break;
      if (!run.changed || st.freq === from) { if (++stuck > 1) break; continue; }
      stuck = 0;
      if (st.freq <= last && found.length + (last > min) > 0) break; // wrapped round
      last = st.freq;
      const t1 = Date.now();
      while (run.alive && !st.name && Date.now() - t1 < SCAN.name) await wait(60);
      const saved = !!find(last, st.band);
      const twin = !saved && st.band === 'FM' && found.find(x => !x.saved && same(x.name, st.name));
      if (twin) {
        twin.alts.push(last); draw(twin);
      } else {
        const owner = !saved && byName(st.name, st.band);
        const f = {freq: last, alts: [], band: st.band, name: st.name, saved, into: owner ? owner.id : ''};
        f.on = !f.saved;
        found.push(f); draw(f);
      }
      label();
      if (last >= max) break;
    }
    if (scan !== run) return;
    run.alive = false;
    stop.hidden = true;
    note.textContent = found.length ? 'Tap a station to leave it out. You can rename them and add logos afterwards.'
      : 'No stations found. Check that the antenna is connected, then try again.';
    label();
  })();
}

/* ---- settings ---- */
function importStock() {
  const list = JSON.parse(Native.stockPresets()).filter(p => !find(p.freq, p.band));
  if (!list.length) { toast('The stock radio has no stations to copy.'); return; }
  const before = presets;
  presets = presets.concat(list.map(p => ({id: newId(), name: '', freq: p.freq, band: p.band, logo: ''})));
  if (!save()) { presets = before; return; }
  closeSheet(); renderGrid();
  toast(`${list.length} stations copied`, 'Undo', () => { presets = before; save(); renderGrid(); });
}
function openSettings() {
  const regions = el('div', {className: 'regions'});
  const follow = el('div', {className: 'seg'});
  const drawFollow = () => follow.replaceChildren(...[[true, 'On'], [false, 'Off']].map(([v, t]) => el('button', {textContent: t,
    className: !!st.follow === v ? 'on' : '', disabled: !st.ready, onclick: () => { Native.setFollow(v); st = {...st, follow: v}; drawFollow(); }})));
  drawFollow();
  const streamsOn = el('div', {className: 'seg'});
  const drawStreams = () => streamsOn.replaceChildren(...[[true, 'On'], [false, 'Off']].map(([v, t]) => el('button', {textContent: t,
    className: !!st.streams === v ? 'on' : '', onclick: () => { Native.setStreams(v); st = {...st, streams: v}; drawStreams(); }})));
  drawStreams();
  const autoSeg = el('div', {className: 'seg'});
  const drawAuto = () => autoSeg.replaceChildren(...[[true, 'On'], [false, 'Off']].map(([v, t]) => el('button', {textContent: t,
    className: autoOn === v ? 'on' : '', onclick: () => { autoOn = v; Native.setAutoLogos(v); drawAuto(); autoLogos(); }})));
  drawAuto();
  const cardRow = el('div', {className: 'row'});
  const drawCards = () => cardRow.replaceChildren(el('div', {className: 'seg'}, ...[[true, 'On'], [false, 'Off']].map(([v, t]) => el('button', {textContent: t,
    className: !!st.cards === v ? 'on' : '', onclick: () => { Native.setCards(v); st = {...st, cards: v}; drawCards(); }}))),
    el('button', {textContent: 'Show it', onclick: () => Native.showSampleCard()}),
    ...(st.overlay ? [] : [el('button', {className: 'main', textContent: 'Allow over other apps', onclick: () => Native.askOverlay()})]));
  drawCards();
  const carSeg = el('div', {className: 'seg'});
  const drawCar = () => carSeg.replaceChildren(...(st.toyota ? [[0, 'Off'], [1, 'Text line'], [2, 'Instead of frequency']] : [[1, 'On'], [0, 'Off']]).map(([v, t]) => el('button', {textContent: t,
    className: +(st.carText || 0) === v ? 'on' : '', disabled: !st.ready, onclick: () => { Native.setCarText(v); st = {...st, carText: v}; drawCar(); }})));
  drawCar();
  const onOff = (box, value, set, ...more) => box.replaceChildren(el('div', {className: 'seg'}, ...[[true, 'On'], [false, 'Off']].map(([v, t]) =>
    el('button', {textContent: t, className: value === v ? 'on' : '', disabled: !st.ready || st.stock === 'testing', onclick: () => set(v)}))), ...more);
  const stockRow = el('div', {className: 'row'}), stockNote = el('p', {className: 'note'}), resumeRow = el('div', {className: 'row'});
  const allow = () => st.overlay ? [] : [el('button', {className: 'main', textContent: 'Allow over other apps', onclick: () => Native.askOverlay()})];
  const drawStart = () => {
    onOff(stockRow, st.stock === 'on', v => { Native.replaceStock(v); if (!v) st = {...st, stock: 'off'}; drawStart(); });
    stockNote.textContent = st.stock === 'testing' ? 'Testing: the screen goes home and should come back here by itself…'
      : /^failed/.test(st.stock) ? `It didn’t work: ${st.stock.slice(8)}. The stock radio is set again.` : '';
    stockNote.hidden = !stockNote.textContent;
    onOff(resumeRow, !!st.autoResume, v => { Native.setAutoResume(v); st = {...st, autoResume: v}; drawStart(); }, ...(st.autoResume ? allow() : []),
      el('button', {textContent: 'Start log', onclick: () => startReport()}));
  };
  drawStart();
  const report = (title, text) => {
    openSheet({back: openSettings}, title, el('div', {className: 'body scroll'}, el('pre', {textContent: text})),
      el('button', {textContent: 'Back', onclick: openSettings}), el('button', {className: 'main', textContent: 'Send', onclick: () => Native.share(text)}));
  };
  const carReport = () => report('Car display report', 'GT6 EAU Radio 0.2 car display\n' + Native.carReport());
  const startReport = () => report('Start log', 'GT6 EAU Radio 0.2 start log\n' + Native.startReport());
  const draw = () => regions.replaceChildren(...ZONES.map((z, i) => el('button', {
    textContent: z.name, className: st.zone === i ? 'on' : '', disabled: !st.ready,
    onclick: () => { Native.setZone(i); st = {...st, zone: i}; draw(); render(); },
  })));
  draw();
  openSheet({back: closeSheet, onState: () => { draw(); drawFollow(); drawStreams(); drawCar(); drawCards(); drawStart(); }}, 'Settings', el('div', {className: 'body scroll'},
    el('div', {className: 'block'}, el('h3', {textContent: 'Use instead of the stock radio'}),
      el('p', {className: 'note', textContent: 'The Mode button and starting the car open GT6 EAU Radio. Turning it on runs a short test and undoes the change if it fails. Turn it off before you uninstall this app.'}),
      stockNote, el('div', {style: 'height:10px'}), stockRow),
    el('div', {className: 'block'}, el('h3', {textContent: 'Carry on after starting the car'}),
      el('p', {className: 'note', textContent: 'If GT6 EAU Radio was playing when the car went off, it opens and plays again. Opening by itself needs the permission; without it only the sound comes back.'}),
      el('div', {style: 'height:10px'}), resumeRow),
    el('div', {className: 'block'}, el('h3', {textContent: 'Follow stations between regions'}),
      el('p', {className: 'note', textContent: 'Learns every frequency a station uses from its RDS name. If a saved station can’t be heard, it tries its other frequencies.'}),
      el('div', {style: 'height:10px'}), el('div', {className: 'row'}, follow)),
    el('div', {className: 'block'}, el('h3', {textContent: 'Switch to the internet stream'}),
      el('p', {className: 'note', textContent: 'When a station can’t be found on FM and has a stream, play that instead. A 128 kbps stream uses about 60 MB an hour. Off still lets you start one yourself.'}),
      el('div', {style: 'height:10px'}), el('div', {className: 'row'}, streamsOn)),
    el('div', {className: 'block'}, el('h3', {textContent: 'Pick logos automatically'}),
      el('p', {className: 'note', textContent: 'Gives stations without a logo the most probable one from your country. Logos you chose are never replaced.'}),
      el('div', {style: 'height:10px'}), el('div', {className: 'row'}, autoSeg)),
    el('div', {className: 'block'}, el('h3', {textContent: 'Show the station over other apps'}),
      el('p', {className: 'note', textContent: 'When you change station with the steering wheel, its name and logo appear for 3 seconds. Without the permission Android may skip some.'}),
      el('div', {style: 'height:10px'}), cardRow),
    el('div', {className: 'block'}, el('h3', {textContent: 'Station name on the car’s display (test)'}),
      el('p', {className: 'note', textContent: st.toyota ? 'Text line sends the name like a song title. Instead of frequency puts it where the display shows the frequency. Give each about 5 seconds.'
        : 'Passes the name on the way the stock music player passes song titles. Whether your car shows it depends on the CAN box.'}),
      el('div', {style: 'height:10px'}), el('div', {className: 'row'}, carSeg, el('button', {textContent: 'Report', onclick: carReport}))),
    el('div', {className: 'block'}, el('h3', {textContent: 'AF and TA'}),
      el('p', {className: 'note', textContent: 'AF lets the tuner move to a stronger frequency of the same station as you drive. TA is for traffic announcements. While TA is on, seek may stop only at stations with traffic news.'})),
    el('div', {className: 'block'}, el('h3', {textContent: 'Find by genre'}),
      el('p', {className: 'note', textContent: 'Seeks to the next FM station that says it plays this. Few stations send it, so it may find nothing.'}),
      el('div', {className: 'regions'}, ...[1, 4, 10, 11, 12, 14, 24, 7, 27].map(g => el('button', {textContent: GENRES[g],
        disabled: !st.ready || st.band !== 'FM', onclick: () => { Native.genreSeek(g); closeSheet(); toast(`Looking for ${GENRES[g].toLowerCase()}…`); }})))),
    el('div', {className: 'block'}, el('h3', {textContent: 'Tuner region'}),
      el('p', {className: 'note', textContent: 'Sets the frequencies the tuner can reach. It also changes the stock radio, and may reset its presets.'}),
      regions, st.zone < 0 && st.ready ? el('p', {className: 'note', textContent: 'The current region couldn’t be read, so none is marked.'}) : null),
    el('div', {className: 'block'}, el('h3', {textContent: 'Stock radio presets'}),
      el('p', {className: 'note', textContent: 'Copies the frequencies in the tuner’s own memory. Names aren’t stored there.'}),
      el('div', {style: 'height:10px'}),
      el('button', {textContent: 'Copy from the stock radio', disabled: !st.ready, onclick: importStock})),
    el('div', {className: 'block'}, el('h3', {textContent: 'About'}),
      el('p', {className: 'note', textContent: 'GT6 EAU Radio 0.2. Tuner: ' + (st.ready ? 'connected' : 'not connected') + (st.error ? ' (' + st.error + ')' : '') + '. Logo and stream search use radio-browser.info.'}))),
  el('button', {textContent: 'Close', onclick: closeSheet}));
}

/* The service learned a name or a frequency while the station played. */
window.onPresets = list => {
  if (JSON.stringify(list) === JSON.stringify(presets)) return;
  presets = list;
  renderGrid();
};

/* ---- wiring ---- */
const ACTS = {
  seekDown: () => Native.seek(false), seekUp: () => Native.seek(true),
  stepDown: () => step(-1), stepUp: () => step(1), toggle: () => Native.toggle(),
  keep: keepCurrent, bandFM: () => Native.band(true), bandAM: () => Native.band(false),
  scan: openScan, online: () => { const p = onAir(); if (st.online) Native.backToFm(); else if (p) Native.listenOnline(p.id); }, af: () => Native.rdsKey(false), ta: () => Native.rdsKey(true), edit: () => { editing = !editing; renderGrid(); }, settings: openSettings,
};
document.addEventListener('click', e => {
  const b = e.target.closest('[data-act]');
  if (b && !b.disabled) ACTS[b.dataset.act]();
});
window.onState = s => {
  if (scan && s.freq !== st.freq) scan.changed = Date.now();
  st = s;
  render();
  if (sheet && sheet.onState) sheet.onState();
};
try { presets = JSON.parse(Native.loadPresets()); } catch (e) { presets = []; }
renderGrid();
document.fonts && document.fonts.ready.then(() => { drawDial(); render(); });
Native.pageReady();
