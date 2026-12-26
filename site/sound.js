// What this page sounds like: a small synthesiser for its made-up songs, an equaliser, and a way in
// for a song of the visitor's own, which is read here and sent nowhere. Silent until asked.
'use strict';

export const BANDS = [60, 250, 1000, 4000, 12000];
const PROGRESSIONS = [[0, 5, 2, 6], [0, 3, 5, 4], [0, 4, 5, 3], [0, 2, 3, 4]];
const MODES = { minor: [0, 2, 3, 5, 7, 8, 10], major: [0, 2, 4, 5, 7, 9, 11] };
const hertz = (midi) => 440 * 2 ** ((midi - 69) / 12);

let ctx, eq, volume, analyser, spectrum, noise, bus = null, timer = 0;
let loud = 0;

function open() {
  if (ctx) { ctx.resume(); return; }
  ctx = new AudioContext();
  eq = BANDS.map((f) => new BiquadFilterNode(ctx, { type: 'peaking', frequency: f, Q: 0.9 }));
  volume = new GainNode(ctx, { gain: 0 });
  const limit = new DynamicsCompressorNode(ctx, { threshold: -10, ratio: 12 });
  analyser = new AnalyserNode(ctx, { fftSize: 4096, smoothingTimeConstant: 0.78 });
  [...eq, analyser, volume, limit, ctx.destination].reduce((from, to) => (from.connect(to), to));
  spectrum = new Uint8Array(analyser.frequencyBinCount);
  noise = new AudioBuffer({ length: ctx.sampleRate, sampleRate: ctx.sampleRate });
  const data = noise.getChannelData(0);
  for (let i = 0; i < data.length; i++) data[i] = Math.random() * 2 - 1;
  setLoud(loud);
}

/** 0 to 11. */
export function setLoud(n) {
  loud = n;
  if (n > 0 && !ctx) open();
  if (ctx) volume.gain.setTargetAtTime((n / 11) ** 2 * 0.9, ctx.currentTime, 0.03);
}
export const isLoud = () => loud > 0;
export function setBand(i, db) { open(); eq[i].gain.setTargetAtTime(db, ctx.currentTime, 0.02); }

/** The real spectrum at `x` (0 to 1, low to high), or null when nothing of ours is sounding. */
export function measured(x) {
  if (!ctx || (!bus && !own)) return null;
  if (measured.at !== ctx.currentTime) { analyser.getByteFrequencyData(spectrum); measured.at = ctx.currentTime; }
  const bin = (f) => f / ctx.sampleRate * analyser.fftSize;
  const from = bin(35 * 400 ** x), to = Math.max(from + 1, bin(35 * 400 ** (x + 0.02)));
  let most = 0;
  for (let i = from | 0; i < to && i < spectrum.length; i++) most = Math.max(most, spectrum[i]);
  return most / 255;
}

// ---- Voices -----------------------------------------------------------------------------------------

function voice(to, midi, at, long, { type = 'triangle', much = 0.2, cut = 2400, attack = 0.01 } = {}) {
  const osc = new OscillatorNode(ctx, { type, frequency: hertz(midi) });
  const low = new BiquadFilterNode(ctx, { type: 'lowpass', frequency: cut });
  const env = new GainNode(ctx, { gain: 0 });
  env.gain.setValueAtTime(0, at);
  env.gain.linearRampToValueAtTime(much, at + attack);
  env.gain.setTargetAtTime(0, at + Math.max(attack, long * 0.6), long * 0.25);
  osc.connect(low).connect(env).connect(to);
  osc.start(at); osc.stop(at + long * 2 + 0.1);
}
function kick(to, at) {
  const osc = new OscillatorNode(ctx), env = new GainNode(ctx);
  osc.frequency.setValueAtTime(130, at); osc.frequency.exponentialRampToValueAtTime(42, at + 0.12);
  env.gain.setValueAtTime(0.75, at); env.gain.exponentialRampToValueAtTime(0.001, at + 0.26);
  osc.connect(env).connect(to); osc.start(at); osc.stop(at + 0.3);
}
function hiss(to, at, long, much, frequency) {
  const source = new AudioBufferSourceNode(ctx, { buffer: noise }), env = new GainNode(ctx);
  const high = new BiquadFilterNode(ctx, { type: 'highpass', frequency });
  env.gain.setValueAtTime(much, at); env.gain.exponentialRampToValueAtTime(0.001, at + long);
  source.connect(high).connect(env).connect(to); source.start(at, Math.random() * 0.5, long + 0.05);
}

/** One note of the visitor's, heard whatever the volume was. */
export function note(midi, long = 0.5, type = 'triangle', after = 0) {
  open();
  voice(eq[0], midi, ctx.currentTime + 0.01 + after, long, { type, much: 0.3, cut: 3600 });
}
export function cowbell() {
  open();
  for (const f of [587, 845]) {
    const osc = new OscillatorNode(ctx, { type: 'square', frequency: f }), env = new GainNode(ctx);
    env.gain.setValueAtTime(0.16, ctx.currentTime); env.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.35);
    osc.connect(env).connect(eq[0]); osc.start(); osc.stop(ctx.currentTime + 0.4);
  }
}
export function scratch(speed) {
  if (!ctx || !loud) return;
  hiss(eq[0], ctx.currentTime, 0.05, Math.min(0.25, Math.abs(speed) * 0.05), 500 + Math.min(3000, Math.abs(speed) * 400));
}

// ---- The made-up songs ------------------------------------------------------------------------------------

/** Plays `song` from `position`, made up as it goes: the same place always sounds the same. */
export function play(song, position) {
  stop();
  if (own) return;
  open();
  const run = bus = new GainNode(ctx, { gain: 1 });
  run.connect(eq[0]);
  const start = ctx.currentTime - position + 0.06, sixteenth = 60 / song.bpm / 4, scale = MODES[song.mode];
  const chords = PROGRESSIONS[song.seed % PROGRESSIONS.length];
  const degree = (d, octave = 0) => song.root + scale[((d % 7) + 7) % 7] + 12 * (Math.floor(d / 7) + octave);
  const dice = (n) => { const x = Math.sin(n * 127.1 + song.seed * 311.7) * 43758.5; return x - Math.floor(x); };
  let step = Math.ceil(position / sixteenth);
  const ahead = () => {
    while (start + step * sixteenth < ctx.currentTime + 0.25) {
      const swing = step % 2 ? song.swing * sixteenth : 0, at = Math.max(ctx.currentTime, start + step * sixteenth + swing);
      const bar = Math.floor(step / 16), beat = step % 16, chord = chords[bar % 4], full = bar % 16 >= 4;
      if (beat === 0) for (const d of [0, 2, 4]) voice(run, degree(chord + d, 1), at, sixteenth * 15, { type: 'sawtooth', much: 0.035, cut: 700 + 500 * dice(bar), attack: 0.3 });
      if (full && song.kick.includes(beat)) kick(run, at);
      if (full && beat % 4 === 2) hiss(run, at, 0.05, 0.08, 7000);
      if (full && (beat === 4 || beat === 12)) hiss(run, at, 0.16, 0.13, 1800);
      if (beat % 8 === 0 || dice(step) > 0.86) voice(run, degree(chord, -1), at, sixteenth * 3, { type: 'triangle', much: 0.3, cut: 500 });
      // A phrase of two bars that comes back, so it is a tune and not chance.
      const d = dice(beat + 16 * (bar % 2));
      if (d > 0.52) voice(run, degree(chord + [0, 2, 4, 6, 7, 9][Math.floor(dice(d * 99) * 6)], 1), at, sixteenth * 2.2, { type: song.lead, much: 0.09, cut: 2600 });
      step++;
    }
  };
  ahead();
  timer = setInterval(ahead, 60);
}

export function stop() {
  clearInterval(timer);
  if (bus) {
    const old = bus;
    bus = null;
    old.gain.setTargetAtTime(0, ctx.currentTime, 0.03);
    setTimeout(() => old.disconnect(), 400);
  }
}

// ---- A song of the visitor's ---------------------------------------------------------------------------------

/** The `<audio>` with the visitor's file while it is the one chosen. */
export let own = null;
let element = null;

export async function load(file) {
  open();
  if (!element) {
    element = new Audio();
    ctx.createMediaElementSource(element).connect(eq[0]);
  }
  if (element.src) URL.revokeObjectURL(element.src);
  element.src = URL.createObjectURL(file);
  await new Promise((done, fail) => { element.onloadedmetadata = done; element.onerror = () => fail(new Error('not a song this browser can play')); });
  return element;
}
export function choose(isOwn) {
  if (!isOwn) element?.pause();
  own = isOwn ? element : null;
}

/** The tempo of `file`, from how its loudness repeats; null when it does not. */
export async function tempo(file) {
  if (file.size > 40e6) return null;
  const buffer = await new OfflineAudioContext(1, 1, 22050).decodeAudioData(await file.arrayBuffer());
  const data = buffer.getChannelData(0), hop = 256, rate = buffer.sampleRate / hop;
  const first = Math.min(data.length / 4, 20 * buffer.sampleRate) | 0, n = Math.min((data.length - first) / hop, 60 * rate) | 0;
  const rise = new Float32Array(n);
  let before = 0;
  for (let i = 0; i < n; i++) {
    let sum = 0;
    for (let j = 0; j < hop; j++) sum += data[first + i * hop + j] ** 2;
    const now = Math.log(1e-6 + sum);
    rise[i] = Math.max(0, now - before); before = now;
  }
  const mean = rise.reduce((a, b) => a + b, 0) / n;
  let best = 0, found = null, all = 0, count = 0;
  for (let bpm = 70; bpm <= 180; bpm += 0.5) {
    const lag = 60 / bpm * rate;
    let sum = 0;
    for (const times of [1, 2, 4]) {
      const l = Math.round(lag * times);
      for (let i = 0; i + l < n; i++) sum += (rise[i] - mean) * (rise[i + l] - mean) / (n - l);
    }
    all += Math.abs(sum); count++;
    if (sum > best) { best = sum; found = bpm; }
  }
  return best > 1.6 * all / count ? Math.round(found) : null;
}
