// The demo: Rustify's own interface, drawn for the browser. Its screens, sizes and colours are the app's;
// the player behind it is the page's (site.js), which this only shows and commands.
'use strict';

const ICONS = {
  home: 'M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z',
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0016 9.5 6.5 6.5 0 109.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  library: 'M20 2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-2 5h-3v5.5a2.5 2.5 0 11-1-2V5h4zM4 6H2v14c0 1.1.9 2 2 2h14v-2H4z',
  more: 'M12 8a2 2 0 100-4 2 2 0 000 4zm0 2a2 2 0 100 4 2 2 0 000-4zm0 6a2 2 0 100 4 2 2 0 000-4z',
  menu: 'M3 18h18v-2H3zm0-5h18v-2H3zm0-7v2h18V6z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6z',
  check: 'M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20z',
  shuffle: 'M10.59 9.17L5.41 4 4 5.41l5.17 5.17zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04z',
  previous: 'M6 6h2v12H6zm3.5 6l8.5 6V6z',
  next: 'M6 18l8.5-6L6 6zM16 6v12h2V6z',
  play: 'M8 5v14l11-7z',
  pause: 'M6 19h4V5H6zm8-14v14h4V5z',
  queue: 'M19 9H2v2h17zm0-4H2v2h17zM2 15h13v-2H2zm15-2v6l5-3z',
  words: 'M14 17H4v2h10zm6-8H4v2h16zM4 15h16v-2H4zM4 5v2h16V5z',
  drag: 'M20 9H4v2h16zM4 15h16v-2H4z',
  close: 'M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
};
const icon = (name, size = 24) => `<svg class="icon" viewBox="0 0 24 24" width="${size}" height="${size}" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`;
const fold = (text) => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
const time = (s) => `${(s / 60) | 0}:${String((s % 60) | 0).padStart(2, '0')}`;
const shuffled = (list) => list.map((s) => [Math.random(), s]).sort((a, b) => a[0] - b[0]).map(([, s]) => s);

function make(tag, name = '', ...inside) {
  const el = document.createElement(tag);
  if (name) el.className = name;
  el.append(...inside);
  return el;
}
/** A button that is only an icon, with the name it goes by. */
function tap(name, label, act, size) {
  const b = make('button', 'tap');
  b.innerHTML = icon(name, size); b.setAttribute('aria-label', label); b.onclick = act;
  return b;
}

/** The accents Settings, Appearance offers; the first is the one the app comes with. */
const COLOURS = [['Green', '#1db954'], ['Blue', '#4fc3f7'], ['Indigo', '#7c9cff'], ['Violet', '#b388ff'], ['Pink', '#ff80ab'], ['Coral', '#ff8a65'], ['Amber', '#ffb74d'], ['Yellow', '#ffeb3b'], ['Teal', '#64ffda'], ['White', '#e0e0e0']];
const GENRES = [
  ['Chill', '#1e3264', (s) => s.bpm < 95], ['Workout', '#777777', (s) => s.bpm > 125], ['Electronic', '#0d73ec', (s) => ['square', 'sawtooth'].includes(s.lead)], ['Indie', '#608108', (s) => ['The Lanternfield', 'Orla Finch'].includes(s.artist)],
  ['Pop', '#e8115b', (s) => s.mode === 'major'], ['Focus', '#503750', (s) => s.bpm > 95 && s.bpm < 116], ['Sleep', '#1e3264', (s) => s.bpm < 84], ['Party', '#af2896', (s) => s.kick?.length >= 4],
];

/**
 * Draws the app in `root`. `player` is what the page plays with: songs(), now(), position(), playing(),
 * queue(), play(song, queue), toggle(), step(by), seek(seconds), art(song) and open(), to pick a file.
 */
export function app(root, player, onView) {
  const { art } = player;
  const $ = (q) => root.querySelector(q);
  const saved = new Set();
  let view = 'home', page = null, tab = 'Playlists', order = 'Recent', filter = 'All', query = '', back = [], video = false;

  // ---- Pieces every screen uses ----

  const cover = (s, name = 'cover') => { const c = make('div', name); c.innerHTML = Array.isArray(s) ? s.map((x) => `<div>${art(x)}</div>`).join('') : art(s); if (Array.isArray(s)) c.classList.add('four'); return c; };
  const songs = () => player.songs();
  const albums = () => [...new Set(songs().filter((s) => !s.own).map((s) => s.album))].map((name) => {
    const list = songs().filter((s) => s.album === name);
    return { kind: 'Album', title: name, by: list[0].artist, cover: list[0], songs: list, about: `2026 · ${list.length} songs` };
  });
  const artists = () => albums().map((a) => ({ kind: 'Artist', title: a.by, cover: a.cover, songs: a.songs, round: true, about: `${a.songs.length} songs` }));
  const mix = (title, about, list) => ({ kind: 'Playlist', title, by: about, songs: list, cover: [...new Map(list.map((s) => [s.album, s])).values()].slice(0, 4), about: `Rustify · ${list.length} songs` });
  const playlists = () => {
    const all = songs().filter((s) => !s.own), every = (n, from) => all.filter((_, i) => i % 5 === (from + ((i / 5) | 0)) % 5 || i % 5 === n);
    return [mix('Daily mix', 'Made this morning from what you play', every(1, 2)), mix('Sunday, slowly', 'Nothing over 100 beats a minute', all.filter((s) => s.bpm < 100)),
      mix('Late trains', 'For the way home', every(0, 3)), mix('Wide awake', 'Everything over 120', all.filter((s) => s.bpm > 120))].map((p) => (p.cover.length < 4 ? { ...p, cover: p.cover[0] } : p));
  };

  function save(s, size) {
    const b = tap(saved.has(s) ? 'check' : 'add', saved.has(s) ? 'Remove from your library' : 'Add to your library', (e) => {
      e.stopPropagation();
      if (saved.has(s)) saved.delete(s); else saved.add(s);
      draw();
    }, saved.has(s) ? 14 : size);
    b.classList.toggle('saved', saved.has(s));
    return b;
  }
  function row(s, i, list, subtitle = s.artist) {
    const r = make('div', 'song'), go = make('button', 'go'), what = make('span', 'names2', make('b', '', s.song), make('small', '', subtitle));
    r.classList.toggle('on', s === player.now());
    go.append(make('i', '', i === null ? '' : `${i + 1}`), cover(s), what);
    go.onclick = () => (s === player.now() ? player.toggle() : player.play(s, list));
    r.append(go, make('time', '', time(s.length)), save(s), tap('more', `More about ${s.song}`, (e) => menu(e.currentTarget, [
      ['Go to the album', () => open(albums().find((a) => a.title === s.album)), !s.own], ['Go to the artist', () => open(artists().find((a) => a.title === s.artist)), !s.own],
      [saved.has(s) ? 'Remove from your library' : 'Add to your library', () => { if (saved.has(s)) saved.delete(s); else saved.add(s); draw(); }, true]].filter((x) => x[2]))));
    return r;
  }
  function card(p) {
    const b = make('button', p.round ? 'card round' : 'card', cover(p.cover), make('b', '', p.title), make('span', '', p.round ? 'Artist' : p.by));
    b.onclick = () => open(p);
    return b;
  }
  const shelf = (title, cards) => make('div', 'shelf', make('h4', '', title), make('div', 'cards', ...cards));

  /** A list under the button that opened it; anything else pressed closes it. */
  function menu(from, items) {
    $('.menu')?.remove();
    const m = make('div', 'menu'), box = root.getBoundingClientRect(), at = from.getBoundingClientRect();
    m.setAttribute('role', 'menu');
    for (const [label, act, , on] of items) {
      const b = make('button', on ? 'on' : '', label);
      b.setAttribute('role', 'menuitem');
      b.onclick = () => { shut(); act(); };
      m.append(b);
    }
    root.append(m);
    m.style.right = `${box.right - at.right}px`;
    m.style.top = `${Math.min(at.bottom - box.top, box.height - m.offsetHeight - 12)}px`;
    m.firstChild.focus({ preventScroll: true });
    const shut = () => { m.remove(); removeEventListener('pointerdown', outside, true); };
    const outside = (e) => { if (!m.contains(e.target)) shut(); };
    addEventListener('pointerdown', outside, true);
    m.onkeydown = (e) => {
      if (e.key === 'Escape') { shut(); from.focus({ preventScroll: true }); }
      const by = { ArrowDown: 1, ArrowUp: -1 }[e.key];
      if (by) { e.preventDefault(); [...m.children].at(([...m.children].indexOf(document.activeElement) + by) % m.children.length).focus(); }
    };
  }

  // ---- The screens ----

  const chips = (names, chosen, act) => make('div', 'chips', ...names.map((n) => { const b = make('button', n === chosen ? 'on' : '', n); b.setAttribute('aria-pressed', n === chosen); b.onclick = () => act(n); return b; }));

  function searchBar(end) {
    const bar = make('label', 'searchbar'), input = make('input');
    bar.innerHTML = icon('search');
    Object.assign(input, { type: 'text', placeholder: 'What do you want to listen to?', value: query, autocomplete: 'off', spellcheck: false });
    input.setAttribute('aria-label', 'Search the demo');
    input.oninput = () => { query = input.value; if (view !== 'search') { view = 'search'; draw(); $('.searchbar input').focus({ preventScroll: true }); } else { results(); clear.hidden = !query; } };
    const clear = tap('close', 'Clear', () => { query = ''; draw(); });
    clear.hidden = !query;
    bar.append(input, clear, ...(end ? [end] : []));
    return bar;
  }
  function results() {
    const box = $('.results'), q = fold(query.trim());
    if (!q) {
      return box.replaceChildren(make('h4', '', 'Browse all'), make('div', 'genres', ...GENRES.map(([name, colour, of]) => {
        const b = make('button', '', name), list = songs().filter((s) => !s.own && of(s));
        b.style.setProperty('--g', colour); b.onclick = () => open(mix(name, 'From the six records here', list));
        return b;
      })));
    }
    const has = (...texts) => q.split(/\s+/).every((word) => texts.some((t) => fold(t).includes(word)));
    const t = songs().filter((s) => has(s.song, s.artist, s.album)), al = albums().filter((a) => has(a.title, a.by)), ar = artists().filter((a) => has(a.title));
    // What begins like what was typed goes before what only has it inside.
    const begins = (x) => [x.song, x.artist, x.album].some((v) => fold(v).split(/[^\p{L}\p{N}]+/u).some((w) => w.startsWith(q)));
    t.sort((x, y) => begins(y) - begins(x));
    const show = (name) => filter === 'All' || filter === name, parts = [];
    if (t.length && show('Tracks')) parts.push(make('h4', '', 'Tracks'), ...t.slice(0, filter === 'All' ? 5 : 40).map((s) => row(s, null, t, `Track • ${s.artist}`)));
    if (al.length && show('Albums')) parts.push(shelf('Albums', al.map(card)));
    if (ar.length && show('Artists')) parts.push(shelf('Artists', ar.map(card)));
    box.replaceChildren(...(parts.length ? parts : [make('p', 'empty', `Nothing here is called “${query.trim()}”. The app asks everywhere else.`)]));
  }

  const SCREENS = {
    home() {
      const hour = new Date().getHours(), all = songs(), first = albums();
      const head = make('div', 'head', make('h3', '', hour >= 5 && hour < 12 ? 'Good morning' : hour >= 12 && hour < 18 ? 'Good afternoon' : 'Good evening'),
        tap('menu', 'Menu', (e) => menu(e.currentTarget, [['Audio lab', () => go('lab')], ['Tundle', () => go('tundle')], ['Keyboard lights', () => go('lights')], ['Appearance', () => go('look')]])));
      const own = all.filter((s) => s.own).map((s) => { const c = card({ title: s.song, by: s.artist, cover: s }); c.onclick = () => player.play(s, all); return c; });
      return [head, shelf('Played lately', [...own, ...first.map(card)]), shelf('Made for you', playlists().map(card)), shelf('Artists you like', artists().map(card))];
    },
    search() {
      const box = make('div', 'results');
      queueMicrotask(results);
      return [searchBar(), chips(['All', 'Tracks', 'Albums', 'Artists'], filter, (n) => { filter = n; draw(); }), box];
    },
    library() {
      const dots = tap('more', 'More options', (e) => menu(e.currentTarget, [...['Recent', 'Added', 'A–Z'].map((n) => [n, () => { order = n; draw(); }, true, n === order]), ['Open a song of yours', player.open]]));
      const sort = (list) => (order === 'A–Z' ? [...list].sort((a, b) => a.title.localeCompare(b.title)) : order === 'Added' ? [...list].reverse() : list);
      const tabs = make('div', 'tabs', ...['Playlists', 'Albums', 'Artists', 'Liked Tracks', 'Local Music'].map((n) => { const b = make('button', n === tab ? 'on' : '', n); b.setAttribute('aria-pressed', n === tab); b.onclick = () => { tab = n; draw(); }; return b; }));
      const own = songs().filter((s) => s.own), liked = [...saved];
      const pick = () => { const b = make('button', 'green', 'Open a song of yours'); b.onclick = player.open; return b; };
      const inside = {
        Playlists: () => [make('div', 'grid', ...sort(playlists()).map(card))], Albums: () => [make('div', 'grid', ...sort(albums()).map(card))], Artists: () => [make('div', 'grid', ...sort(artists()).map(card))],
        'Liked Tracks': () => (liked.length ? liked.map((s, i) => row(s, i, liked)) : [make('p', 'empty', 'Press + on a song and it is here.')]),
        'Local Music': () => (own.length ? own.map((s, i) => row(s, i, own)) : [make('p', 'empty', 'A file from your disk plays here, and is sent nowhere.'), pick()]),
      }[tab]();
      return [searchBar(dots), tabs, ...inside];
    },
    page() {
      const p = page, go = (list) => player.play(list[0], list), mine = p.songs.includes(player.now()) && player.playing();
      const head = make('div', p.round ? 'top round' : 'top', cover(p.cover), make('div', 'about', make('small', 'kind', p.kind), make('h3', '', p.title), make('p', '', p.kind === 'Album' ? `By ${p.by}` : p.by ?? ''), make('small', '', p.about)));
      const all = tap(mine ? 'pause' : 'play', mine ? 'Pause' : 'Play all', () => (mine ? player.toggle() : go(p.songs)), 30);
      return [tap('back', 'Back', goBack), head, make('div', 'both', all, tap('shuffle', 'Shuffle', () => go(shuffled(p.songs)), 26)), ...p.songs.map((s, i) => row(s, i, p.songs))];
    },
    player() {
      const s = player.now(), behind = cover(s, 'behind');
      const pair = make('div', 'pair', ...['Image', 'Video'].map((n) => { const on = (n === 'Video') === video, b = make('button', on ? 'on' : '', n); b.setAttribute('aria-pressed', on); b.onclick = () => { video = n === 'Video'; draw(); }; return b; }));
      const seek = make('input', 'slide seek');
      Object.assign(seek, { type: 'range', min: 0, max: 1000, oninput: () => player.seek(seek.value / 1000 * s.length) });
      seek.setAttribute('aria-label', 'Position');
      const play = make('button', 'big play');
      const buttons = make('div', 'controls', tap('shuffle', 'Shuffle what comes next', () => { const q = player.queue(), i = q.indexOf(s); q.splice(i + 1, q.length, ...shuffled(q.slice(i + 1))); go('queue'); }, 26), tap('previous', 'Previous', () => player.step(-1), 36), play, tap('next', 'Next', () => player.step(1), 36), tap('queue', 'Queue', () => go('queue'), 30));
      const picture = make('div', 'picture', video ? make('canvas', 'video') : cover(s));
      const who = make('div', 'who', make('div', '', make('h3', '', s.song), make('p', 'by', s.artist), make('p', '', s.own ? 'From your disk' : s.album)), save(s, 28));
      const words = make('div', 'words');
      if (s.lyrics) words.append(make('div', '', ...s.lyrics.map((line, n) => { const b = make('button', '', line); b.onclick = () => { player.seek(n * s.length / s.lyrics.length + 0.01); if (!player.playing()) player.toggle(); }; return b; })));
      else words.append(make('p', 'empty', 'Instrumental'));
      return [behind, make('div', 'head', tap('back', 'Back', goBack), pair, tap('more', 'More options', (e) => menu(e.currentTarget, [['Audio lab', () => go('lab')], ['Go to the album', () => open(albums().find((a) => a.title === s.album)), !s.own], ['Keyboard lights', () => go('lights')]].filter((x) => x[2] !== false)))),
        make('div', 'now', picture, make('div', 'side2', who, seek, make('div', 'clock', make('span', 'at'), make('span', '', time(s.length))), buttons, words))];
    },
    queue() {
      const q = player.queue(), at = q.indexOf(player.now()), coming = q.slice(at + 1), list = make('div', 'coming');
      coming.forEach((s, i) => {
        const r = make('div', 'song'), grip = tap('drag', `Move ${s.song}`, () => {}), b = make('button', 'go', cover(s), make('span', 'names2', make('b', '', s.song), make('small', '', s.artist)));
        const move = (to) => { if (to < 0 || to >= coming.length) return false; q.splice(at + 1 + to, 0, ...q.splice(at + 1 + i, 1)); draw(); return true; };
        b.onclick = () => player.play(s, q);
        grip.onkeydown = (e) => { const by = { ArrowUp: -1, ArrowDown: 1 }[e.key]; if (by) { e.preventDefault(); if (move(i + by)) root.querySelectorAll('.coming .grip')[i + by].focus(); } };
        grip.onpointerdown = (e) => {
          const y = e.clientY, tall = r.offsetHeight;
          grip.setPointerCapture(e.pointerId); r.classList.add('held');
          grip.onpointermove = (m) => { r.style.transform = `translateY(${m.clientY - y}px)`; };
          grip.onpointercancel = () => draw();
          grip.onpointerup = (u) => { grip.onpointermove = null; const by = Math.round((u.clientY - y) / tall); if (!by || !move(Math.max(0, Math.min(coming.length - 1, i + by)))) draw(); };
        };
        grip.classList.add('grip');
        r.append(grip, b); list.append(r);
      });
      const on = make('div', 'song on', make('span', 'go', cover(player.now()), make('span', 'names2', make('b', '', player.now().song), make('small', '', player.now().artist))));
      return [make('div', 'head', make('h3', '', 'Queue'), tap('close', 'Close the queue', goBack)), make('h5', '', 'Now playing'), on, make('h5', '', coming.length ? 'Next up. Drag to change the order' : 'Nothing after this one'), list];
    },
    look() {
      const chosen = root.dataset.look ?? '';
      const set = (value) => { if (value) root.style.setProperty('--a', value); else root.style.removeProperty('--a'); root.dataset.look = value || 'cover'; draw(); };
      const dots = COLOURS.map(([name, c]) => { const b = make('button', 'dot'); b.style.background = c; b.setAttribute('aria-label', name); b.setAttribute('aria-pressed', chosen === c); b.onclick = () => set(c); return b; });
      const b = make('button', chosen === 'cover' ? 'green' : 'outline', 'From the cover');
      b.setAttribute('aria-pressed', chosen === 'cover'); b.onclick = () => set('');
      return [make('div', 'head', tap('back', 'Back', goBack), make('h3', '', 'Appearance')), make('div', 'box', make('b', '', 'Accent colour'), make('p', '', 'One of these, or the one that says most about the cover of what is playing.'), make('div', 'dots', ...dots), b)];
    },
  };
  const FIXED = { lab: 'Audio lab', tundle: 'Tundle', lights: 'Keyboard lights' };

  // ---- Going about ----

  function go(to) {
    if (to === view) return;
    if (['home', 'search', 'library'].includes(to)) back = []; else back.push([view, page]);
    view = to; draw(true);
  }
  function open(p) { back.push([view, page]); page = p; view = 'page'; draw(true); }
  function goBack() { [view, page] = back.pop() ?? ['home', null]; draw(true); }

  const screen = $('.screen'), drawn = $('.drawn');
  function draw(fresh = false) {
    $('.menu')?.remove();
    const top = screen.scrollTop, fixed = FIXED[view];
    root.dataset.view = view;
    for (const v of root.querySelectorAll('.view')) v.hidden = v.id !== `view-${view}`;
    drawn.className = `drawn is-${view}`;
    drawn.replaceChildren(...(fixed ? [make('div', 'head', tap('back', 'Back', goBack), make('h3', '', fixed))] : SCREENS[view]()));
    if (fresh) { screen.scrollTop = 0; drawn.classList.add('in'); } else screen.scrollTop = top;
    const home = ['home', 'search', 'library'].includes(view) ? view : [...back].reverse().map(([v]) => v).find((v) => ['home', 'search', 'library'].includes(v)) ?? 'home';
    for (const b of root.querySelectorAll('.rail button')) { b.classList.toggle('on', b.dataset.go === home); if (b.dataset.go === view) b.setAttribute('aria-current', 'page'); else b.removeAttribute('aria-current'); }
    const s = player.now(), mini = $('.mini');
    mini.querySelector('.cover').innerHTML = art(s);
    mini.querySelector('b').textContent = s.song; mini.querySelector('small').textContent = s.artist;
    const old = mini.querySelector('.keep'), keep = save(s); keep.classList.add('keep'); old.replaceWith(keep);
    line = -1; playState(); tick(); onView(view);
  }
  function playState() {
    const on = player.playing();
    for (const b of root.querySelectorAll('.play')) { b.innerHTML = icon(on ? 'pause' : 'play', b.classList.contains('big') ? 40 : 28); b.setAttribute('aria-label', on ? 'Pause' : 'Play'); }
  }
  let line = -1;
  /** What moves while it plays: the clocks, the bars and the line being sung. */
  function tick() {
    const s = player.now(), at = player.position() / s.length;
    $('.mini .thin').style.setProperty('--at', at);
    if (view !== 'player') return;
    const seek = drawn.querySelector('.seek');
    seek.value = Math.round(at * 1000); seek.style.setProperty('--at', at);
    seek.setAttribute('aria-valuetext', `${time(player.position())} of ${time(s.length)}`);
    drawn.querySelector('.at').textContent = time(player.position());
    if (!s.lyrics) return;
    const n = Math.min(s.lyrics.length - 1, (at * s.lyrics.length) | 0);
    if (n === line) return;
    line = n;
    const words = drawn.querySelector('.words'), rows = words.firstChild;
    [...rows.children].forEach((b, i) => b.classList.toggle('on', i === n));
    rows.style.transform = `translateY(${words.clientHeight * 0.2 - rows.children[n].offsetTop}px)`;
  }

  $('.rail').append(...[['home', 'Home'], ['search', 'Search'], ['library', 'Library']].map(([to, label]) => {
    const b = make('button'); b.innerHTML = `<span>${icon(to)}</span>${label}`; b.dataset.go = to;
    b.onclick = () => { if (view === to) screen.scrollTo({ top: 0 }); else go(to); };
    return b;
  }));
  $('.mini .names2').parentElement.onclick = () => go('player');
  $('.mini .previous').innerHTML = icon('previous'); $('.mini .next').innerHTML = icon('next');
  $('.mini .previous').onclick = () => player.step(-1); $('.mini .next').onclick = () => player.step(1);
  $('.mini .thin').onclick = (e) => { const box = e.currentTarget.getBoundingClientRect(); player.seek((e.clientX - box.left) / box.width * player.now().length); };
  root.style.setProperty('--a', COLOURS[0][1]); root.dataset.look = COLOURS[0][1];

  return { draw, tick, playState, go, view: () => view, video: () => (view === 'player' && video ? drawn.querySelector('.video') : null) };
}
