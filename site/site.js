// The page: a record that can be scratched, a player with songs it makes up, and some hidden tracks.
// It asks nobody for anything but its own files.
import * as sound from './sound.js';
import { game } from './game.js';
import { downloads, here } from './downloads.js';
import { app as interfaceOf } from './app.js';

/** Where to donate; empty hides the line. */
const DONATE = 'https://ko-fi.com/pablosoage';

const $ = (id) => document.getElementById(id);
const still = matchMedia('(prefers-reduced-motion: reduce)');
const root = document.documentElement;
const clamp = (x, a, b) => Math.min(b, Math.max(a, x));

// ---- Hidden tracks ------------------------------------------------------------------------------------

const HIDDEN = {
  eleven: ['These go to eleven', 'Louder than ten.'],
  sideb: ['Side B', 'A record has two.'],
  backwards: ['Backmasking', 'Some play them the wrong way round.'],
  rust: ['Rust never sleeps', 'It is written in the dead wax. So write it.'],
  cowbell: ['More cowbell', 'The only prescription. Ask for it by name.'],
  prism: ['The dark side', 'Hold a triangle up to the light.'],
  pulsar: ['CP 1919', 'The spectrum has another face. Knock twice.'],
  joy: ['Ode to Joy', 'The piano in the audio lab knows the Ninth.'],
  morse: ['In the key of Morse', 'The barcode is not only for the till.'],
  rider: ['Article 126', 'No brown ones.'],
  barefoot: ['Barefoot', 'One of the four is out of step.'],
  world: ['The World', 'Nine blows to the record, with no breath between them.'],
  tacet: ['4′33″', 'Do nothing, for exactly long enough.'],
};
const KEPT = 'rustify-hidden';
let found = [];
try { found = JSON.parse(localStorage.getItem(KEPT) ?? '[]').filter((k) => k in HIDDEN); } catch { /* storage is off: found for this visit */ }

function toast(text) {
  $('toast').textContent = text;
  $('toast').classList.add('on');
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => $('toast').classList.remove('on'), 4200);
}
function tracks() {
  $('found').textContent = found.length;
  $('hidden').textContent = Object.keys(HIDDEN).length;
  $('list').replaceChildren(...Object.entries(HIDDEN).map(([key, [title, hint]]) => {
    const li = document.createElement('li'), got = found.includes(key);
    li.className = got ? 'got' : '';
    const b = document.createElement('b');
    b.textContent = got ? title : 'Untitled';
    li.append(b, hint);
    return li;
  }));
}
function find(key) {
  if (found.includes(key)) return;
  found.push(key);
  try { localStorage.setItem(KEPT, JSON.stringify(found)); } catch { /* as above */ }
  tracks();
  const all = found.length === Object.keys(HIDDEN).length;
  toast(all ? `${HIDDEN[key][0]}. That is every one of them: the record has gone gold.` : `Hidden track: ${HIDDEN[key][0]}. ${found.length} of ${Object.keys(HIDDEN).length}`);
}
const golden = () => found.length === Object.keys(HIDDEN).length;
tracks();
console.log('%c◉ Rustify%c\nYou read the sleeve notes. So: hold a triangle up to the light, and write what rust never does… or just write rust.\nhttps://github.com/PabloSoage/Rustify', 'font: 700 22px system-ui; color: #e2703a', 'font: 14px system-ui');

// ---- The songs ------------------------------------------------------------------------------------------

const RECORDS = [
  { song: 'Low Tide', artist: 'Marea Alta', a: '#2fb3a4', a2: '#f2d28b', length: 214, bpm: 92, key: 'D minor', root: 50, mode: 'minor', seed: 3, swing: 0.2, lead: 'sine', kick: [0, 7, 10], art: 'waves',
    lyrics: ['The harbour lights are counting down', 'One by one, and none for me', 'I left my name upon the sand', 'And let the morning set it free', 'Low tide, low tide', 'Show me what you hide'] },
  { song: 'Night Bus', artist: 'Orla Finch', a: '#7f8bf5', a2: '#ff9ec4', length: 187, bpm: 118, key: 'F♯ minor', root: 54, mode: 'minor', seed: 8, swing: 0, lead: 'square', kick: [0, 4, 8, 12], art: 'windows',
    lyrics: ['Last one home on the forty-two', 'Every window holds a moon', 'The driver hums an older tune', 'And knows the words I never knew', 'Take the long way round', 'I am nearly found'] },
  { song: 'Paper Suns', artist: 'The Lanternfield', a: '#ee7a2f', a2: '#ffd447', length: 241, bpm: 104, key: 'G major', root: 55, mode: 'major', seed: 5, swing: 0.12, lead: 'triangle', kick: [0, 8, 11], art: 'suns',
    lyrics: ['We cut the daylight out of card', 'And hung it over the back yard', 'It never rained, it never burned', 'It only waited till we learned', 'Paper suns don’t set', 'They haven’t taught them yet'] },
  { song: 'Slow Machines', artist: 'Kilometre Zero', a: '#c8d64a', a2: '#8be0c4', length: 273, bpm: 126, key: 'A minor', root: 45, mode: 'minor', seed: 12, swing: 0, lead: 'sawtooth', kick: [0, 4, 8, 12, 14], art: 'gears',
    lyrics: ['Turn it over, turn it on', 'Hear the engine clear its throat', 'All the hurry has moved on', 'Left us floating in its coat', 'Slow machines', 'Keep the best routines'] },
  { song: 'Rosewater', artist: 'Inés & the Fold', a: '#ef5d74', a2: '#ffc7a6', length: 198, bpm: 84, key: 'E♭ major', root: 51, mode: 'major', seed: 21, swing: 0.3, lead: 'sine', kick: [0, 10], art: 'petals',
    lyrics: ['You kept the letters in a tin', 'With buttons and a safety pin', 'I kept the smell of where you’d been', 'And never let the winter in', 'Rosewater on my sleeve', 'You never really leave'] },
  { song: 'Static Bloom', artist: 'Halfway Signal', a: '#b57cea', a2: '#66e0ff', length: 225, bpm: 140, key: 'C minor', root: 48, mode: 'minor', seed: 30, swing: 0, lead: 'square', kick: [0, 6, 8, 14], art: 'lines',
    lyrics: ['Between two stations something grew', 'A garden made of missing news', 'I tuned it slowly into view', 'And lost it when I thought of you', 'Bloom, static, bloom', 'Fill the empty room'] },
];

/** What else is on each record: the first song is the one with words. */
const MORE = {
  'Low Tide': ['Salt Stairs', 'Gull Season', 'Breakwater', 'The Keeper’s Radio'],
  'Night Bus': ['Last Orders', 'Taxi Rank Waltz', 'Request Stop', 'Depot'],
  'Paper Suns': ['Kite Weather', 'Glue and String', 'Backyard Planets', 'Long Exposure'],
  'Slow Machines': ['Idle', 'Second Gear', 'Toll Road', 'Overdrive'],
  Rosewater: ['Safety Pins', 'Linen', 'Tin of Letters', 'Pressed Flowers'],
  'Static Bloom': ['Between Stations', 'Aerial', 'White Noise Garden', 'Sign-off'],
};
const KEYS = ['C', 'C♯', 'D', 'E♭', 'E', 'F', 'F♯', 'G', 'A♭', 'A', 'B♭', 'B'];
const SONGS = RECORDS.flatMap((r) => [{ ...r, album: r.song }, ...MORE[r.song].map((song, i) => {
  const root = r.root + [5, -2, 3, 7][i];
  return { ...r, album: r.song, song, lyrics: null, root, key: `${KEYS[root % 12]} ${r.mode}`, seed: r.seed + 7 * (i + 1), bpm: r.bpm + [-8, 12, -14, 6][i], length: 160 + (r.seed * 37 + i * 53) % 120 };
})]);

function art({ art: kind, a, a2, picture }) {
  if (picture) return `<img src="${encodeURI(picture)}" alt="" style="width:100%;height:100%;object-fit:cover;display:block">`;
  const each = (n, f) => Array.from({ length: n }, (_, i) => f(i)).join('');
  const inside = {
    waves: () => each(7, (i) => `<path d="M-10 ${38 + i * 10}q15 ${-13 + i} 30 0t30 0 30 0 30 0V110H-10z" fill="${i % 2 ? a : '#0f3b3a'}" opacity="${0.35 + i * 0.09}"/>`) + `<circle cx="70" cy="24" r="11" fill="${a2}"/>`,
    windows: () => each(24, (i) => `<rect x="${8 + (i % 6) * 15}" y="${14 + ((i / 6) | 0) * 20}" width="9" height="13" rx="1.5" fill="${[3, 10, 17].includes(i) ? a2 : i % 4 ? '#20264f' : a}"/>`),
    suns: () => each(5, (i) => `<circle cx="50" cy="${78 - i * 13}" r="${44 - i * 8}" fill="${i % 2 ? a2 : a}" opacity=".92"/>`),
    gears: () => each(4, (i) => `<circle cx="${[30, 68, 40, 82][i]}" cy="${[34, 58, 82, 18][i]}" r="${[22, 19, 13, 11][i]}" fill="none" stroke="${i % 2 ? a2 : a}" stroke-width="7" stroke-dasharray="6 3.5"/>`),
    petals: () => each(9, (i) => `<ellipse cx="50" cy="28" rx="10" ry="25" fill="${i % 2 ? a : a2}" opacity=".78" transform="rotate(${i * 40} 50 50)"/>`),
    lines: () => each(16, (i) => `<path d="M${4 + i * 6.2} ${50 - 40 * Math.abs(Math.sin(i * 0.9))}V${50 + 40 * Math.abs(Math.sin(i * 0.9 + 0.5))}" stroke="${i % 3 ? a : a2}" stroke-width="3" stroke-linecap="round"/>`),
    own: () => each(6, (i) => `<circle cx="50" cy="50" r="${44 - i * 6}" fill="none" stroke="${i % 2 ? a : a2}" stroke-width="2"/>`) + `<circle cx="50" cy="50" r="9" fill="${a}"/>`,
  }[kind]();
  return `<svg viewBox="0 0 100 100" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="100" fill="#151716"/>${inside}</svg>`;
}

// ---- The player --------------------------------------------------------------------------------------------

let song = SONGS[0], queue = SONGS.slice(0, 5), position = 0, playing = false, view = 'home', wasHeld = false;
const now = () => song;
/** How strongly the beat is felt right now, 0 to 1. */
const beat = () => !playing ? 0 : now().own ? (sound.measured(0.06) ?? 0) ** 2 : Math.exp(-4 * ((position * now().bpm / 60) % 1));
/** The spectrum at `x` (0 to 1): the real one of what sounds, or a drawn one while it is silent. */
function level(x) {
  if (!playing) return 0.02;
  if (sound.isLoud() || now().own) { const real = sound.measured(x); if (real !== null) return real; }
  const t = position, mid = 0.5 + 0.5 * Math.sin(t * 5.1 + x * 23) * Math.sin(t * 2.3 - x * 41);
  return Math.min(1, Math.exp(-6 * x) * beat() * 0.8 + mid * (0.75 - 0.55 * x) * (0.7 + 0.3 * Math.sin(t * 0.7)));
}
/** Has what is heard follow what is shown. */
function hear() {
  if (sound.own) {
    if (Math.abs(sound.own.currentTime - position) > 0.3) sound.own.currentTime = position;
    if (playing) sound.own.play().catch(() => setPlaying(false)); else sound.own.pause();
  } else if (playing && sound.isLoud()) sound.play(now(), position);
  else sound.stop();
}

function colours(a, a2) {
  root.style.setProperty('--a', a);
  root.style.setProperty('--a2', a2);
}
function describe() {
  const s = now();
  $('lab-text').textContent = [s.bpm && `${s.bpm} BPM`, s.key].filter(Boolean).join(', ') || 'Measuring its tempo…';
  if (s.bpm === null) $('lab-text').textContent = 'No steady beat found';
}
function choose(next, list = queue) {
  song = next; queue = list.includes(next) ? [...list] : [next];
  position = 0;
  root.classList.remove('rusty');
  colours(song.a, song.a2);
  describe();
  sound.choose(!!song.own);
  if (song.own && !sound.isLoud()) loud(4);
  hear(); named(); ui.draw();
}
const step = (by) => {
  if (by < 0 && position > 3) { position = 0; hear(); ui.tick(); return; }
  choose(queue[(queue.indexOf(song) + by + queue.length) % queue.length]);
};

function named() { document.title = playing ? `♪ ${now().song} · Rustify` : 'Rustify · one player for all your music'; }
function setPlaying(on) {
  playing = on;
  ui.playState();
  hear(); named(); wake();
}
function loud(n) {
  sound.setLoud(n);
  $('volume').value = n;
  $('volume-text').textContent = n ? `Sound ${n}` : 'Sound off';
  $('mute').setAttribute('aria-pressed', n > 0);
  hear();
  if (n === 11) find('eleven');
}

const ui = interfaceOf($('app'), {
  art, now, step, songs: () => SONGS, position: () => position, playing: () => playing, queue: () => queue,
  play: (s, list) => { choose(s, list); setPlaying(true); },
  toggle: () => setPlaying(!playing),
  seek: (to) => { position = clamp(to, 0, now().length - 0.1); hear(); ui.tick(); wake(); },
  open: () => $('file').click(),
}, (to) => {
  view = to;
  for (const b of document.querySelectorAll('.try button[data-view]')) b.setAttribute('aria-pressed', b.dataset.view === to);
  wake();
});
for (const b of document.querySelectorAll('.try button[data-view]')) b.onclick = () => ui.go(b.dataset.view);
const small = matchMedia('(max-width: 760px)');
const shape = (to) => {
  $('app').dataset.shape = to;
  for (const b of document.querySelectorAll('.try button[data-shape]')) b.setAttribute('aria-pressed', b.dataset.shape === to);
  ui.draw(); wake();
};
for (const b of document.querySelectorAll('.try button[data-shape]')) b.onclick = () => shape(b.dataset.shape);
small.addEventListener('change', () => shape(small.matches ? 'phone' : 'desktop'));

$('volume').oninput = (e) => loud(+e.target.value);
$('mute').onclick = () => { loud(sound.isLoud() ? 0 : 5); if (!playing) setPlaying(true); };

// A triangle, held up to the light, does what a prism does.
let held = 0;
$('app').addEventListener('pointerdown', (e) => {
  const button = e.target.closest('.play');
  if (!button) return;
  wasHeld = false;
  held = setTimeout(() => {
    wasHeld = true;
    const app = $('app').getBoundingClientRect(), p = button.getBoundingClientRect();
    $('app').style.setProperty('--px', `${p.left + p.width / 2 - app.left}px`);
    $('app').style.setProperty('--py', `${p.top + p.height / 2 - app.top}px`);
    $('app').classList.add('prism');
    find('prism');
  }, 700);
});
for (const end of ['pointerup', 'pointercancel', 'pointerleave']) $('app').addEventListener(end, () => { clearTimeout(held); $('app').classList.remove('prism'); });
$('app').addEventListener('click', (e) => { if (e.target.closest('.play')) { if (!wasHeld) setPlaying(!playing); wasHeld = false; } });
$('app').addEventListener('contextmenu', (e) => { if (e.target.closest('.play')) e.preventDefault(); });

// ---- A song or a picture of the visitor's ---------------------------------------------------------------------

async function take(file) {
  if (!file) return;
  if (file.type.startsWith('image/')) return picture(file);
  try {
    const element = await sound.load(file);
    let s = SONGS.find((x) => x.own);
    if (!s) { s = { own: true, art: 'own', a: '#e2703a', a2: '#f3c14b' }; SONGS.push(s); }
    Object.assign(s, { song: file.name.replace(/\.[^.]+$/, ''), artist: 'Yours', length: element.duration || 1, bpm: undefined, album: 'Yours', picture: null, lyrics: ['This one is yours.', 'It plays from your own disk', 'and never left this tab.'] });
    element.onended = () => step(1);
    choose(s, [s, ...RECORDS.map((r) => SONGS.find((x) => x.song === r.song))]); setPlaying(true);
    ui.go('player');
    $('demo').scrollIntoView({ behavior: still.matches ? 'auto' : 'smooth' });
    s.bpm = await sound.tempo(file).catch(() => null);
    if (now() === s) describe();
  } catch { toast('This browser cannot play that file.'); }
}
/** The two colours that say most about a picture, as the app chooses them from a cover. */
async function picture(file) {
  const bitmap = await createImageBitmap(file, { resizeWidth: 48, resizeHeight: 48 }).catch(() => null);
  if (!bitmap) return toast('That picture could not be opened.');
  const canvas = new OffscreenCanvas(48, 48), g = canvas.getContext('2d');
  g.drawImage(bitmap, 0, 0);
  const { data } = g.getImageData(0, 0, 48, 48), bins = Array.from({ length: 12 }, () => [0, 0, 0]);
  for (let i = 0; i < data.length; i += 4) {
    const [r, gr, b] = [data[i], data[i + 1], data[i + 2]].map((c) => c / 255), top = Math.max(r, gr, b), span = top - Math.min(r, gr, b);
    if (span < 0.12) continue;
    const hue = ((top === r ? (gr - b) / span : top === gr ? 2 + (b - r) / span : 4 + (r - gr) / span) * 60 + 360) % 360;
    const bin = bins[(hue / 30) | 0], weight = span * top;
    bin[0] += weight; bin[1] += weight * hue; bin[2] += weight * span / top;
  }
  const best = bins.filter((b) => b[0]).sort((x, y) => y[0] - x[0]);
  const shade = (b, light) => b ? `hsl(${Math.round(b[1] / b[0])} ${Math.round(45 + 45 * b[2] / b[0])}% ${light}%)` : `hsl(0 0% ${light + 10}%)`;
  const s = now();
  if (s.picture) URL.revokeObjectURL(s.picture);
  // Light enough for the dark text of the buttons to be read on it.
  Object.assign(s, { a: shade(best[0], 62), a2: shade(best[1] ?? best[0], 76), picture: URL.createObjectURL(file) });
  colours(s.a, s.a2); describe(); ui.draw(); wake();
}
$('open').onclick = () => $('file').click();
$('file').onchange = (e) => { take(e.target.files[0]); e.target.value = ''; };
let over = 0;
addEventListener('dragenter', (e) => { if (e.dataTransfer?.types.includes('Files')) { over++; $('drop').classList.add('on'); } });
addEventListener('dragleave', () => { over = Math.max(0, over - 1); if (!over) $('drop').classList.remove('on'); });
addEventListener('dragover', (e) => e.preventDefault());
addEventListener('drop', (e) => { e.preventDefault(); over = 0; $('drop').classList.remove('on'); take(e.dataTransfer.files[0]); });

// ---- The audio lab ------------------------------------------------------------------------------------------------

function sized(canvas) {
  const scale = Math.min(devicePixelRatio || 1, 2), w = canvas.clientWidth, h = canvas.clientHeight;
  if (canvas.width !== Math.round(w * scale) || canvas.height !== Math.round(h * scale)) {
    canvas.width = Math.round(w * scale); canvas.height = Math.round(h * scale);
  }
  const g = canvas.getContext('2d');
  g.setTransform(scale, 0, 0, scale, 0, 0);
  g.clearRect(0, 0, w, h);
  return [g, w, h];
}

/** The video of a song that has none: its two colours, moved by what sounds. */
function film(canvas) {
  const [g, w, h] = sized(canvas), s = now(), most = Math.hypot(w, h) / 2;
  g.fillStyle = '#0a0a0a'; g.fillRect(0, 0, w, h);
  for (let i = 22; i >= 0; i--) {
    const at = i / 22, r = most * at * (0.75 + 0.5 * level(at));
    g.beginPath();
    for (let k = 0; k <= 90; k++) {
      const angle = k / 90 * Math.PI * 2, out = r * (1 + 0.13 * Math.sin(angle * 3 + position * 0.9 + i * 0.35) * Math.cos(angle * 2 - position * 0.6));
      g[k ? 'lineTo' : 'moveTo'](w / 2 + Math.cos(angle) * out, h / 2 + Math.sin(angle) * out);
    }
    g.globalAlpha = 0.85; g.fillStyle = i % 3 ? (i % 2 ? '#101110' : s.a) : s.a2; g.fill();
  }
  g.globalAlpha = 1;
}
let pulsar = false;
const past = [];
function spectrum(stamp) {
  const [g, w, h] = sized($('spectrum')), s = now();
  if (pulsar) return ridges(g, w, h, stamp);
  const n = Math.max(24, (w / 14) | 0), step = w / n;
  const fill = g.createLinearGradient(0, h, 0, 0);
  fill.addColorStop(0, s.a); fill.addColorStop(1, s.a2);
  g.fillStyle = fill;
  for (let i = 0; i < n; i++) {
    const tall = Math.max(3, level(i / n) * h);
    g.beginPath(); g.roundRect(i * step + 2, h - tall, step - 4, tall, [3, 3, 0, 0]); g.fill();
  }
}
/** The same spectrum over time, one line behind another, as a certain pulsar was once drawn. */
function ridges(g, w, h, stamp) {
  if (!past.length || stamp - past[0].stamp > 90) {
    past.unshift({ stamp, row: Array.from({ length: 60 }, (_, i) => level(i / 60) * Math.exp(-(((i - 30) / 13) ** 2)) + 0.03 * Math.random()) });
    past.length = Math.min(past.length, 26);
  }
  g.lineWidth = 1.5; g.strokeStyle = '#f3f0e7'; g.fillStyle = '#161816';
  for (let k = past.length - 1; k >= 0; k--) {
    const base = h - 8 - k * (h - 70) / 26, wide = Math.min(w * 0.7, 460), left = (w - wide) / 2;
    g.beginPath(); g.moveTo(left, base);
    past[k].row.forEach((v, i) => g.lineTo(left + i / 59 * wide, base - v * 62));
    g.lineTo(left + wide, base); g.fill(); g.stroke();
  }
}
$('spectrum').ondblclick = () => { pulsar = !pulsar; if (pulsar) find('pulsar'); wake(); };

sound.BANDS.forEach((f, i) => {
  const label = document.createElement('label'), slider = document.createElement('input');
  Object.assign(slider, { type: 'range', min: -12, max: 12, step: 1, value: 0, oninput: () => sound.setBand(i, +slider.value) });
  label.append(slider, f < 1000 ? `${f}` : `${f / 1000}k`);
  $('eq').append(label);
});

// ---- The lights, and the keyboard ------------------------------------------------------------------------------------

const ROWS = ['Backquote Digit1 Digit2 Digit3 Digit4 Digit5 Digit6 Digit7 Digit8 Digit9 Digit0 Minus Equal Backspace', 'Tab KeyQ KeyW KeyE KeyR KeyT KeyY KeyU KeyI KeyO KeyP BracketLeft BracketRight Enter',
  'CapsLock KeyA KeyS KeyD KeyF KeyG KeyH KeyJ KeyK KeyL Semicolon Quote Backslash', 'ShiftLeft IntlBackslash KeyZ KeyX KeyC KeyV KeyB KeyN KeyM Comma Period Slash ShiftRight', 'ControlLeft MetaLeft AltLeft Space AltRight ContextMenu ControlRight'].map((r) => r.split(' '));
const lamps = [];
ROWS.forEach((codes, r) => {
  const row = document.createElement('div');
  codes.forEach((code, i) => {
    const key = document.createElement('i');
    if (code === 'Space') key.className = 'space';
    row.append(key);
    lamps.push({ key, code, x: code === 'Space' ? 0.47 : i / (codes.length - 1), y: r / 4, hit: 0 });
  });
  $('keys').append(row);
});
const swatch = document.createElement('canvas').getContext('2d', { willReadFrequently: true });
swatch.canvas.width = swatch.canvas.height = 1;
const known = {};
function parts(colour) {
  if (known[colour]) return known[colour];
  swatch.fillStyle = colour; swatch.fillRect(0, 0, 1, 1);
  return known[colour] = [...swatch.getImageData(0, 0, 1, 1).data.slice(0, 3)];
}
const waves = [];
function lights(stamp) {
  const s = now(), cover = $('by-cover').checked;
  const [from, to] = cover ? [parts(s.a), parts(s.a2)] : [[235, 232, 222], [235, 232, 222]];
  // A swell and not a flash: nothing on this page blinks hard.
  const swell = $('by-beat').checked ? 0.3 + 0.7 * (playing ? 0.5 + 0.5 * Math.cos(position * Math.PI * Math.min(2, (s.bpm || 100) / 60)) : 0.3) : 1;
  while (waves.length && stamp - waves[0].stamp > 1200) waves.shift();
  for (const l of lamps) {
    let much = swell * (0.6 + 0.4 * Math.sin(position * 2 - l.x * 6 + l.y * 4)), white = 0;
    for (const w of waves) white += Math.exp(-(((Math.hypot(l.x - w.x, (l.y - w.y) * 0.4) - (stamp - w.stamp) / 900) / 0.07) ** 2)) * (1 - (stamp - w.stamp) / 1200);
    white = Math.min(1, white);
    much = Math.max(0, much);
    l.key.style.background = `rgb(${from.map((c, n) => { const lit = (c + (to[n] - c) * l.x) * much + 26 * (1 - much); return Math.round(lit + (255 - lit) * white); }).join(' ')})`;
  }
}
const strike = (l) => { waves.push({ x: l.x, y: l.y, stamp: performance.now() }); wake(); };
$('keys').onpointerdown = (e) => { const l = lamps.find((x) => x.key === e.target); if (l) strike(l); };

const PIANO = { KeyA: 60, KeyW: 61, KeyS: 62, KeyE: 63, KeyD: 64, KeyF: 65, KeyT: 66, KeyG: 67, KeyY: 68, KeyH: 69, KeyU: 70, KeyJ: 71, KeyK: 72 };
const JOY = '64 64 65 67 67 65 64 62';
let typed = '', played = [];
addEventListener('keydown', (e) => {
  if (e.ctrlKey || e.metaKey || e.altKey || e.repeat || e.target.matches('input:not([type=range]):not([type=checkbox])')) return;
  if (view === 'lights') { const l = lamps.find((x) => x.code === e.code); if (l) strike(l); }
  if (view === 'lab' && PIANO[e.code]) {
    if (!sound.isLoud()) loud(5);
    sound.note(PIANO[e.code], 0.6);
    played = [...played, PIANO[e.code]].slice(-8);
    if (played.join(' ') === JOY) find('joy');
  }
  if (e.key.length !== 1) return;
  typed = (typed + e.key.toLowerCase()).slice(-12);
  if (typed.endsWith('rust')) {
    root.classList.toggle('rusty'); colours('#d0632b', '#e8a878'); find('rust'); wake();
  }
  if (typed.endsWith('cowbell')) {
    [0, 280, 560, 700, 980].forEach((ms) => setTimeout(() => sound.cowbell(), ms));
    if (!sound.isLoud()) loud(5);
    find('cowbell');
  }
});

// ---- The record --------------------------------------------------------------------------------------------------------

const record = $('grooves');
const needle = { x: 0.78, y: 0.4, on: 0, wanted: 0 };
const ripples = [];
let spin = 0, pace = 0.12, side = 0, flip = 0, turnedBack = 0;
const disc = { x: 0, y: 0, outer: 1 };

/** `text` round a circle, one letter at a time. */
function etched(g, text, radius, from) {
  let angle = from;
  for (const letter of text) {
    const wide = g.measureText(letter).width + 1.5;
    angle += wide / 2 / radius;
    g.save(); g.rotate(angle); g.fillText(letter, 0, -radius); g.restore();
    angle += wide / 2 / radius;
  }
}
function grooves(stamp) {
  const [g, w, h] = sized(record);
  const narrow = w < 760;
  const cx = disc.x = narrow ? w * 0.9 : w * 0.8, cy = disc.y = narrow ? h * 0.92 : h * 0.52;
  const outer = disc.outer = Math.min(narrow ? w * 0.85 : w * 0.46, h * (narrow ? 0.44 : 0.62));
  const nx = needle.x * w, ny = needle.y * h, count = narrow ? 34 : 50, points = narrow ? 110 : 168;
  const style = getComputedStyle(root), gold = golden();
  const [front, back] = gold ? ['#d9a834', '#fbe7a1'] : [style.getPropertyValue('--a'), style.getPropertyValue('--a2')];
  const [a, a2] = side ? [back, front] : [front, back];
  const squash = Math.abs(Math.cos(flip * Math.PI));
  const loudness = playing ? 0.6 + 2.4 * beat() : 0;
  g.save();
  g.translate(cx, 0); g.scale(Math.max(0.02, squash), 1); g.translate(-cx, 0);
  g.lineWidth = 1.15;
  for (let r = 0; r < count; r++) {
    const radius = outer * (0.3 + 0.7 * r / count);
    let near = 0;
    g.beginPath();
    for (let i = 0; i <= points; i++) {
      const angle = i / points * Math.PI * 2, cos = Math.cos(angle), sin = Math.sin(angle);
      const px = cx + cos * radius, py = cy + sin * radius;
      const pull = Math.exp(-((px - nx) ** 2 + (py - ny) ** 2) / 16000) * needle.on;
      if (pull > near) near = pull;
      // What is cut in the groove: a fixed shape that turns with the record, deeper under the needle.
      const turned = angle - spin;
      const cut = Math.sin(turned * 9 + r * 0.7) * Math.sin(turned * 23 - r * 0.35) + 0.6 * Math.sin(turned * 41 + r);
      let out = cut * (0.8 + 15 * pull + loudness);
      for (const wave of ripples) {
        const age = (stamp - wave.t) / 1000, d = Math.hypot(px - wave.x, py - wave.y);
        out += Math.exp(-(((d - age * 520) / 46) ** 2)) * 16 * Math.max(0, 1 - age / 1.8);
      }
      g[i ? 'lineTo' : 'moveTo'](cx + cos * (radius + out), cy + sin * (radius + out));
    }
    g.strokeStyle = near > 0.35 ? a2 : a;
    // The gaps between songs are where the grooves are wider apart, and so dimmer.
    g.globalAlpha = Math.min(1, (r % 9 === 4 ? 0.1 : 0.3 + 0.16 * Math.sin(r * 0.9)) + near * 0.75);
    g.stroke();
  }
  // The dead wax, with what the engraver left there.
  const near = Math.exp(-(((Math.hypot(nx - cx, ny - cy) - outer * 0.25) / (outer * 0.16)) ** 2)) * needle.on;
  g.save();
  g.translate(cx, cy); g.rotate(spin);
  g.textAlign = 'center'; g.fillStyle = '#f3f0e7'; g.globalAlpha = 0.14 + 0.7 * near;
  g.font = `${Math.max(9, outer * 0.026)}px "Segoe Print", "Bradley Hand", cursive`;
  etched(g, side ? 'RSTFY 510 B    hold the triangle up to the light' : 'RSTFY 510 A    rust never sleeps', outer * 0.235, 0.4);
  g.restore();
  g.globalAlpha = 1; g.fillStyle = a;
  g.beginPath(); g.arc(cx, cy, outer * 0.2, 0, 7); g.fill();
  g.save();
  g.translate(cx, cy); g.rotate(spin);
  g.fillStyle = '#0c0d0c'; g.textAlign = 'center';
  const fit = (text, y, much, weight, x = 0) => {
    g.font = `${weight} ${outer * much}px system-ui`;
    g.fillText(text, outer * x, outer * y, outer * 0.32);
  };
  fit(side ? 'Hidden tracks' : now().song, -0.085, 0.042, 700);
  fit(side ? `${found.length} of ${Object.keys(HIDDEN).length}` : now().artist, 0.12, 0.036, 500);
  g.globalAlpha = 0.65; fit(side ? 'Side B' : 'Side A', 0.055, 0.022, 600);
  fit('33⅓', 0.008, 0.022, 600, -0.1);
  g.restore();
  g.globalAlpha = 1; g.fillStyle = '#0c0d0c';
  g.beginPath(); g.arc(cx, cy, outer * 0.018, 0, 7); g.fill();
  g.restore();
}

// Each letter of the title stands on its own, for the music to push.
const letters = [];
{
  const title = $('title'), text = title.textContent;
  title.setAttribute('aria-label', text);
  title.setAttribute('role', 'heading'); title.setAttribute('aria-level', '1');
  title.replaceChildren(...text.split(' ').flatMap((word) => {
    const w = document.createElement('span');
    w.className = 'w'; w.setAttribute('aria-hidden', 'true');
    for (const letter of word) { const i = document.createElement('i'); i.textContent = letter; w.append(i); letters.push({ el: i, tall: 0, was: '' }); }
    return [w, ' '];
  }));
}
function title(step) {
  letters.forEach((l, i) => {
    const wanted = playing ? level(0.04 + i / letters.length * 0.8) ** 1.5 * 0.24 : 0;
    l.tall += (wanted - l.tall) * Math.min(1, step * (wanted > l.tall ? 22 : 7));
    const now = l.tall < 0.002 ? '' : `scaleY(${(1 + l.tall).toFixed(3)})`;
    if (now !== l.was) l.el.style.transform = l.was = now;
  });
}

addEventListener('pointermove', (e) => {
  quiet = performance.now();
  if (still.matches) return;
  needle.x = e.clientX / innerWidth;
  needle.y = (e.clientY + scrollY) / Math.max(record.clientHeight, 1);
  needle.wanted = 1; wake();
}, { passive: true });
document.addEventListener('pointerleave', () => { needle.wanted = 0; });

// The record turns under the hand, and goes on by itself when let go.
let hand = null;
const angleOf = (e) => Math.atan2(e.clientY + scrollY - disc.y, e.clientX - disc.x);
const distance = (e) => Math.hypot(e.clientX - disc.x, e.clientY + scrollY - disc.y);
const onRecord = (e) => !e.target.closest('a, button, input, h1, p, .app, header') && scrollY < record.clientHeight && distance(e) < disc.outer;
addEventListener('pointerdown', (e) => {
  if (!onRecord(e)) return;
  if (e.pointerType !== 'touch') e.preventDefault();
  hand = { angle: angleOf(e), from: distance(e), moved: 0, t: performance.now(), touch: e.pointerType === 'touch' };
  turnedBack = 0;
});
addEventListener('pointermove', (e) => {
  root.style.cursor = hand && !hand.touch ? 'grabbing' : onRecord(e) ? 'grab' : '';
  if (!hand || hand.touch) return;
  const angle = angleOf(e), t = performance.now();
  let by = angle - hand.angle;
  if (by > Math.PI) by -= 2 * Math.PI; else if (by < -Math.PI) by += 2 * Math.PI;
  spin += by; hand.moved += Math.abs(by); hand.angle = angle;
  pace = by / Math.max(0.008, (t - hand.t) / 1000); hand.t = t;
  sound.scratch(pace);
  turnedBack = by < 0 ? turnedBack - by : Math.max(0, turnedBack - by * 2);
  if (turnedBack > Math.PI * 4) find('backwards');
  wake();
});
addEventListener('pointerup', (e) => {
  if (!hand) return;
  if (hand.moved < 0.04) {
    if (hand.from < disc.outer * 0.2) { flip = 0.0001; find('sideb'); }
    else { hit(e); if (!still.matches) { ripples.push({ x: e.clientX, y: e.clientY + scrollY, t: performance.now() }); if (ripples.length > 4) ripples.shift(); } }
  }
  hand = null; wake();
});
addEventListener('pointercancel', () => { hand = null; });

// Hit it fast enough and it hits back; at the ninth, time stops for as many seconds.
const world = $('world');
let hits = 0, lastHit = 0, stopped = false;
function hit(e) {
  const t = performance.now();
  hits = t - lastHit < 700 ? hits + 1 : 1; lastHit = t;
  if (hits < 3) return;
  const ora = document.createElement('b');
  ora.className = 'ora'; ora.textContent = 'ORA'; ora.setAttribute('aria-hidden', 'true');
  ora.style.left = `${e.clientX}px`; ora.style.top = `${e.clientY}px`;
  ora.style.rotate = `${Math.random() * 40 - 20}deg`;
  document.body.append(ora);
  setTimeout(() => ora.remove(), 600);
  if (sound.isLoud()) sound.note(38 + hits, 0.09, 'square');
  if (hits >= 9) { hits = 0; stopTime(e); }
}
function stopTime(e) {
  const resume = playing;
  if (playing) setPlaying(false);
  stopped = true;
  world.style.setProperty('--x', `${e.clientX}px`); world.style.setProperty('--y', `${e.clientY}px`);
  world.className = ''; world.hidden = false;
  let second = 0;
  const say = () => { $('seconds').textContent = second === 0 ? 'Time has stopped.' : second < 9 ? `${second} second${second > 1 ? 's have' : ' has'} passed` : 'Time moves again.'; };
  const move = () => {
    clearInterval(clock); removeEventListener('keydown', escape);
    world.hidden = true; stopped = false;
    if (resume && !document.hidden) setPlaying(true);
    find('world'); wake();
  };
  const escape = (k) => { if (k.key === 'Escape') move(); };
  const clock = setInterval(() => {
    second++;
    if (second < 9 && sound.isLoud()) sound.note(84, 0.03, 'square');
    if (second === 9) world.className = 'over';
    if (second <= 9) say();
    if (second === 12) move();
  }, 1000);
  say(); world.onclick = move; addEventListener('keydown', escape);
}

// ---- One loop, asleep when there is nothing to move ------------------------------------------------------------------------

let last = 0, running = false;
function wake() { if (!running) { running = true; last = 0; requestAnimationFrame(frame); } }
function frame(stamp) {
  if (stopped) { running = false; return; }
  const passed = last ? Math.min(0.1, (stamp - last) / 1000) : 0;
  last = stamp;
  if (playing) {
    position = sound.own ? sound.own.currentTime : position + passed;
    if (!sound.own && position >= now().length) step(1);
    ui.tick();
  }
  needle.on += (needle.wanted - needle.on) * Math.min(1, passed * 6);
  while (ripples.length && stamp - ripples[0].t > 1800) ripples.shift();
  if (!hand) {
    // 33⅓ turns a minute are 3.5 radians a second.
    const wanted = still.matches ? 0 : playing ? 3.49 : 0.12;
    pace += (wanted - pace) * Math.min(1, passed * 2.2);
    spin += pace * passed;
  }
  if (flip) {
    const before = flip;
    flip += still.matches ? 1 : passed * 1.7;
    if (before < 0.5 && flip >= 0.5) side = 1 - side;
    if (flip >= 1) flip = 0;
  }
  const seen = scrollY < record.clientHeight;
  if (seen) { grooves(stamp); if (!still.matches) title(passed); }
  if (view === 'lab') spectrum(stamp);
  if (view === 'lights') lights(stamp);
  if (ui.video()) film(ui.video());
  if (!document.hidden && (playing || (seen && !still.matches) || ripples.length || flip || (view === 'lights' && waves.length))) requestAnimationFrame(frame);
  else running = false;
}
for (const what of ['scroll', 'resize']) addEventListener(what, wake, { passive: true });
document.addEventListener('visibilitychange', () => {
  // Without frames the made-up song would play on and the page stand still: what sounds stops, and says so.
  if (document.hidden && playing && !sound.own) { setPlaying(false); document.title = 'Intermission · Rustify'; }
  else named();
  wake();
});
$('by-beat').onchange = $('by-cover').onchange = wake;

// Four minutes and thirty-three seconds of nothing, performed by the visitor.
let quiet = performance.now();
for (const what of ['keydown', 'scroll', 'pointerdown']) addEventListener(what, () => { quiet = performance.now(); }, { passive: true });
setInterval(() => { if (playing || document.hidden) quiet = performance.now(); else if (performance.now() - quiet > 273e3) find('tacet'); }, 1000);

// ---- The rest of the page -----------------------------------------------------------------------------------------------------

document.querySelectorAll('.does > div').forEach((row) => {
  row.addEventListener('pointermove', (e) => {
    const box = row.getBoundingClientRect();
    row.style.setProperty('--x', `${e.clientX - box.left}px`);
    row.style.setProperty('--y', `${e.clientY - box.top}px`);
  });
  row.addEventListener('pointerleave', () => row.style.removeProperty('--x'));
});

$('race').querySelector('button').onclick = (e) => {
  const lanes = ['YouTube', 'Your server', 'Your files', 'Archive'].map((name) => ({ name, takes: 500 + Math.random() * 1700 }));
  const first = Math.min(...lanes.map((l) => l.takes));
  const rows = lanes.map((l) => {
    const row = document.createElement('div'), bar = document.createElement('i');
    row.append(l.name, bar);
    // The others stop where they were when the first arrived.
    const reached = first / l.takes;
    if (still.matches) bar.style.transform = `scaleX(${reached})`;
    else bar.animate([{ transform: 'scaleX(0)' }, { transform: `scaleX(${reached})` }], { duration: first, fill: 'forwards' });
    if (l.takes === first) setTimeout(() => row.classList.add('won'), still.matches ? 0 : first);
    return row;
  });
  $('race').replaceChildren(e.currentTarget, ...rows);
  e.target.textContent = 'Again';
};

// The phone beside the list shows the screen each line talks about.
const seen = new IntersectionObserver((rows) => {
  for (const r of rows) if (r.isIntersecting) for (const img of document.querySelectorAll('.shown img')) img.classList.toggle('on', img.dataset.of === r.target.dataset.shows);
}, { rootMargin: '-45% 0px -50% 0px' });
document.querySelectorAll('.does > div').forEach((row) => seen.observe(row));

document.querySelectorAll('.copy').forEach((b) => {
  b.onclick = async () => {
    const code = b.previousElementSibling;
    try { await navigator.clipboard.writeText(code.textContent); b.textContent = 'Copied'; setTimeout(() => { b.textContent = 'Copy'; }, 2000); } catch { getSelection().selectAllChildren(code); }
  };
});

// Four transport keys on a zebra crossing, as far across as the page has been read.
const crossing = $('crossing'), walkers = crossing.firstElementChild;
function walk() {
  const box = crossing.getBoundingClientRect(), far = clamp((innerHeight - box.top) / (innerHeight * 0.75), 0, 1);
  if (box.top > innerHeight) return;
  walkers.style.transform = `translateX(${(still.matches ? 0.5 : far) * (crossing.clientWidth - walkers.clientWidth)}px)`;
  [...walkers.children].forEach((w, i) => { w.style.transform = still.matches ? '' : `rotate(${Math.sin(far * 26 + (i === 2 ? Math.PI : 0)) * 5}deg)`; });
}
addEventListener('scroll', walk, { passive: true });
walkers.onclick = (e) => { if (e.target.closest('#barefoot')) find('barefoot'); };

const SWEETS = ['#e0453a', '#f0a029', '#f2d53c', '#4fae52', '#3c87d6'], brown = 6 + Math.floor(Math.random() * 12);
for (let i = 0; i < 23; i++) {
  const b = document.createElement('button');
  b.style.background = i === brown ? '#6b4025' : SWEETS[(i * 7 + (i >> 2)) % 5];
  b.setAttribute('aria-label', i === brown ? 'A brown one' : 'A sweet');
  b.onclick = () => {
    if (i !== brown) return toast('That colour is fine. Read the contract again.');
    b.classList.add('gone'); find('rider');
  };
  $('sweets').append(b);
}

const MORSE = { R: '.-.', U: '..-', S: '...', T: '-', I: '..', F: '..-.', Y: '-.--' };
const bars = [];
for (const letter of 'RUSTIFY') {
  for (const sign of MORSE[letter]) bars.push([1, sign === '-' ? 3 : 1], [0, 1]);
  bars.push([0, 2]);
}
const code = $('barcode');
for (const [on, wide] of bars) {
  const bar = document.createElement('i');
  bar.className = on ? 'on' : ''; bar.style.width = `${wide * 1.7}px`;
  code.append(bar);
}
code.onclick = () => {
  let after = 0;
  bars.forEach(([on, wide], i) => {
    if (on) {
      sound.note(79, wide * 0.08, 'square', after);
      setTimeout(() => { code.children[i].classList.add('lit'); setTimeout(() => code.children[i].classList.remove('lit'), wide * 80); }, after * 1000);
    }
    after += wide * 0.09;
  });
  if (!sound.isLoud()) loud(4);
  setTimeout(() => find('morse'), after * 1000);
};

game($('view-tundle'), () => { if (!sound.isLoud()) loud(5); });
// A tune asked for is to be heard, whatever the volume was.
$('view-tundle').addEventListener('click', (e) => { if (e.target.matches('.listen, .skip, .names button') && !sound.isLoud()) loud(5); }, true);
downloads($('downloads'), $('download'));
here().then(({ os }) => { const recipe = os && document.querySelector(`#recipes [data-os~=${os}]`); if (recipe) recipe.open = true; });
if (DONATE) { $('donate').hidden = false; $('donate').querySelector('a').href = DONATE; }

colours(song.a, song.a2); describe();
shape(small.matches ? 'phone' : 'desktop');
wake();
