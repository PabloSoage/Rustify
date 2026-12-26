// Tundle, the app's daily game, with tunes nobody owns any more: hear one note, then more, and name it.
'use strict';
import { note } from './sound.js';

const TUNES = {
  'Ode to Joy, Beethoven': '64 64 65 67 67 65 64 62 60 60 62 64 64*1.5 62*.5 62*2',
  'Für Elise, Beethoven': '76*.5 75*.5 76*.5 75*.5 76*.5 71*.5 74*.5 72*.5 69*1.5 60*.5 64*.5 69*.5 71*1.5',
  'Symphony No. 5, Beethoven': '67*.5 67*.5 67*.5 63*3 65*.5 65*.5 65*.5 62*3 67*.5 67*.5 67*.5 63*.5',
  'Eine kleine Nachtmusik, Mozart': '67*1.5 62*.5 67*1.5 62*.5 67*.5 62*.5 67*.5 71*.5 74*2 72*1.5 69*.5 72*1.5 69*.5',
  'Twinkle, Twinkle, Little Star': '60 60 67 67 69 69 67*2 65 65 64 64 62 62 60*2',
  'Frère Jacques': '60 62 64 60 60 62 64 60 64 65 67*2 64 65 67*2',
  'Canon in D, Pachelbel': '78*2 76*2 74*2 73*2 71*2 69*2 71*2 73*2',
  'In the Hall of the Mountain King, Grieg': '59*.5 61*.5 62*.5 64*.5 66*.5 62*.5 66 65*.5 61*.5 65 64*.5 60*.5 64',
  'Swan Lake, Tchaikovsky': '66*2 59*.5 61*.5 62*.5 64*.5 66*1.5 62*.5 66*1.5 62*.5 66*1.5 59*.5 62*.5 59*.5',
  'Greensleeves': '69 72*2 74 76*1.5 77*.5 76 74*2 71 67*1.5 69*.5 71 72*2',
  'Toccata in D minor, Bach': '81*.25 79*.25 81*2 79*.25 77*.25 76*.25 74*.25 73 74*2',
  'Spring, Vivaldi': '64 68 68 68 66*.5 64*.5 71*3 71*.5 69*.5 68 68 68 66*.5 64*.5 71*3',
  'William Tell, Rossini': '64*.25 64*.25 64*.5 64*.25 64*.25 64*.5 64*.25 64*.25 69*.5 71*.5 73',
  'Habanera, Bizet': '74 73*.5 72*.75 72*.25 71*.5 70*.5 69 69*.5 68*.5 67*.75 67*.25 66*.5 65*.5 64*.5',
};
const NAMES = Object.keys(TUNES);
const HEARD = [1, 2, 4, 7, 12];
const DAY = Math.floor((Date.now() - new Date().getTimezoneOffset() * 60e3) / 864e5);

export function game(box, onLight) {
  let tune, tries, over, today = true, timers = [];
  const $ = (q) => box.querySelector(q);
  box.innerHTML = `<div class="tries" aria-hidden="true"></div><p class="say" aria-live="polite"></p>
    <p class="row"><button class="pill listen"></button> <button class="pill plain skip">Hear more</button> <button class="pill plain share" hidden>Copy the result</button> <button class="pill plain again" hidden>Another</button></p>
    <div class="names"></div>`;
  for (const name of [...NAMES].sort()) {
    const b = document.createElement('button');
    b.textContent = name; b.onclick = () => guess(name);
    $('.names').append(b);
  }
  const heard = () => HEARD[Math.min(tries.length, 4)];
  function listen() {
    timers.forEach(clearTimeout); timers = [];
    let after = 0;
    TUNES[tune].split(' ').slice(0, over ? 99 : heard()).forEach((part) => {
      const [midi, beats = 1] = part.split('*').map(Number), long = beats * 0.42;
      note(midi, Math.max(0.2, long), 'triangle', after);
      timers.push(setTimeout(() => onLight(midi), after * 1000));
      after += long;
    });
  }
  function draw() {
    $('.tries').innerHTML = HEARD.map((_, i) => `<i class="${tries[i] ?? ''}"></i>`).join('');
    $('.listen').textContent = over ? 'Hear it whole' : heard() === 1 ? 'Hear one note' : `Hear ${heard()} notes`;
    $('.skip').hidden = over;
    $('.share').hidden = $('.again').hidden = !over;
    $('.say').textContent = over ? `${tries.at(-1) === 'right' ? 'That is it' : 'It was'}: ${tune}.`
      : tries.length ? `${5 - tries.length} left.` : today ? 'Today’s tune. Five tries, a little more of it each time.' : 'Another one.';
    [...$('.names').children].forEach((b) => { b.disabled = over || b.classList.contains('out'); });
  }
  function next(how) {
    tries.push(how);
    over = how === 'right' || tries.length === 5;
    draw(); listen();
  }
  function guess(name) {
    if (name !== tune) [...$('.names').children].find((b) => b.textContent === name).classList.add('out');
    next(name === tune ? 'right' : 'wrong');
  }
  function begin(name) {
    tune = name; tries = []; over = false;
    [...$('.names').children].forEach((b) => b.classList.remove('out'));
    draw();
  }
  $('.listen').onclick = listen;
  $('.skip').onclick = () => next('skip');
  $('.again').onclick = () => { today = false; begin(NAMES.filter((n) => n !== tune)[Math.random() * (NAMES.length - 1) | 0]); };
  $('.share').onclick = async () => {
    const squares = HEARD.map((_, i) => ({ right: '🟩', wrong: '🟥', skip: '⬛' })[tries[i]] ?? '⬜').join('');
    try { await navigator.clipboard.writeText(`Rustify Tundle${today ? ` #${DAY - 20812}` : ''} ${squares}`); $('.share').textContent = 'Copied'; } catch { /* no clipboard: the squares are on the page */ }
  };
  // A step that shares no factor with 14, so every tune comes round before one repeats.
  begin(NAMES[DAY * 5 % NAMES.length]);
}
