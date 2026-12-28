// What to download and every version there has been, from releases.json: written when the page is
// published, so that a visit asks GitHub nothing.
'use strict';

const REPO = 'https://github.com/PabloSoage/Rustify/releases';
const KINDS = [
  // [platform, processor, what it is, what its name ends in]; the first of a platform is suggested
  // when the browser does not tell the processor, as Chrome on Android, so no other may leave it blank.
  ['android', 'arm64', 'APK, for almost any phone and Android TV', /android-arm64-v8a\.apk$/],
  ['android', 'arm', 'APK, for old 32-bit phones', /android-armeabi-v7a\.apk$/],
  ['android', 'x64', 'APK, for emulators', /android-x86_64\.apk$/],
  ['android', 'watch', 'APK, for a Wear OS watch', /wear-os\.apk$/],
  ['windows', 'x64', 'Installer', /windows-x86_64-setup\.exe$/],
  ['windows', 'x64', 'MSI package', /windows-x86_64\.msi$/],
  ['windows', 'x64', 'Portable, keeps its data beside it', /windows-x86_64-portable\.zip$/],
  ['mac', 'arm64', 'Apple Silicon', /macos-arm64\.dmg$/],
  ['mac', 'x64', 'Intel', /macos-x86_64\.dmg$/],
  ['linux', 'x64', 'AppImage, for any distribution', /linux-x86_64\.AppImage$/],
  ['linux', 'x64', 'Debian, Ubuntu, Mint', /linux-x86_64\.deb$/],
  ['linux', 'x64', 'Fedora, openSUSE', /linux-x86_64\.rpm$/],
  ['linux', 'x64', 'Portable', /linux-x86_64-portable\.tar\.gz$/],
  ['linux', 'arm64', 'AppImage, ARM', /linux-aarch64\.AppImage$/],
  ['linux', 'arm64', 'Debian, Ubuntu, Raspberry Pi OS, ARM', /linux-aarch64\.deb$/],
  ['linux', 'arm64', 'Fedora, ARM', /linux-aarch64\.rpm$/],
  ['linux', 'arm64', 'Portable, ARM', /linux-aarch64-portable\.tar\.gz$/],
  ['ios', '', 'IPA, signed by AltStore or SideStore with your Apple ID', /ios-unsigned\.ipa$/],
  ['server', 'x64', 'x86-64', /rustify-server.*linux-x86_64\.tar\.gz$/],
  ['server', 'arm64', 'ARM 64-bit, a Raspberry Pi 3 or later', /rustify-server.*linux-aarch64\.tar\.gz$/],
  ['server', 'arm', 'ARM 32-bit', /rustify-server.*linux-armv7\.tar\.gz$/],
];
const NAMES = { android: 'Android', windows: 'Windows', mac: 'macOS', linux: 'Linux', ios: 'iOS', server: 'Server' };
const HOW = {
  android: 'Android 10 or later. Allow your browser or file manager to install apps; later versions install over this one, and the app can update itself. The watch is installed from a computer, as the README says.',
  windows: 'Windows 10 or 11. It is not signed with a paid certificate, so SmartScreen asks once: More info, then Run anyway.',
  mac: 'The first time, right-click the app and choose Open: it is not signed with a paid certificate.',
  linux: 'The Spotify sign-in window needs WebKitGTK 4.1. Without it, the cookie can be pasted instead.',
  ios: 'iOS 16 or later. AltStore or SideStore sign it with your own Apple ID and renew it every week.',
  server: 'The whole app in the browser, from a NAS or any computer that stays on. It opens on port 8484.',
};

const size = (bytes) => bytes > 1e6 ? `${Math.round(bytes / 1e6)} MB` : `${Math.max(1, Math.round(bytes / 1e3))} KB`;
const day = (date) => new Date(`${date}T12:00:00`).toLocaleDateString('en', { year: 'numeric', month: 'short', day: 'numeric' });
const version = (tag) => tag.replace(/^v/, '').replace(/-beta$/, '');
const make = (tag, text = '', props = {}) => Object.assign(document.createElement(tag), { textContent: text }, props);
const link = (release, file) => `${REPO}/download/${encodeURIComponent(release.tag)}/${encodeURIComponent(file.name)}`;

/** The visitor's system and processor, as far as a browser tells. */
export async function here() {
  const agent = navigator.userAgent;
  // An iPad says it is a Mac; only one of them has a touch screen.
  const os = /android/i.test(agent) ? 'android' : /iphone|ipad/i.test(agent) || (/mac os/i.test(agent) && navigator.maxTouchPoints > 1) ? 'ios'
    : /windows/i.test(agent) ? 'windows' : /mac os/i.test(agent) ? 'mac' : /linux|cros/i.test(agent) ? 'linux' : '';
  const more = await navigator.userAgentData?.getHighEntropyValues?.(['architecture', 'bitness']).catch(() => null);
  let arch = { arm: more?.bitness === '32' ? 'arm' : 'arm64', x86: 'x64' }[more?.architecture] ?? '';
  if (!arch && /aarch64|arm64/i.test(agent)) arch = 'arm64';
  return { os, arch };
}

export async function downloads(box, button) {
  const { os, arch } = await here();
  let releases;
  try {
    const answer = await fetch('releases.json');
    if (!answer.ok) throw 0;
    releases = await answer.json();
  } catch { return; }
  const latest = releases[0];
  const of = (platform) => KINDS.filter(([p]) => p === platform)
    .map(([, a, what, end]) => ({ a, what, file: latest.files.find((f) => end.test(f.name)) })).filter((k) => k.file);
  const best = (platform) => of(platform).find((k) => k.a === arch) ?? of(platform)[0];

  if (os && best(os)) {
    button.href = link(latest, best(os).file);
    button.textContent = `Download for ${NAMES[os]}`;
    button.title = `${best(os).file.name}, ${size(best(os).file.size)}`;
  }

  // The platforms, the visitor's own first shown.
  const tabs = make('div', '', { className: 'platforms' }), shown = make('div', '', { className: 'files' });
  shown.setAttribute('aria-live', 'polite');
  const show = (platform) => {
    for (const b of tabs.children) b.setAttribute('aria-pressed', b.dataset.os === platform);
    const all = of(platform), first = best(platform);
    const main = make('a', '', { className: 'main', href: link(latest, first.file) });
    main.append(make('strong', `Rustify ${version(latest.tag)} for ${NAMES[platform]}`), make('span', `${first.what}. ${size(first.file.size)}`));
    const rest = make('ul');
    for (const k of all) if (k.file !== first.file) {
      const li = make('li');
      li.append(make('a', k.what, { href: link(latest, k.file), title: k.file.name }), make('span', size(k.file.size)));
      rest.append(li);
    }
    const about = make('div');
    about.append(main, make('p', HOW[platform], { className: 'intro' }));
    shown.replaceChildren(about, rest);
  };
  for (const platform of Object.keys(NAMES)) if (of(platform).length) {
    const b = make('button', NAMES[platform], { className: 'pill plain', onclick: () => show(platform) });
    b.dataset.os = platform;
    tabs.append(b);
  }
  box.replaceChildren(tabs, shown);
  show(os || 'android');

  // Every version, newest first; the bar is its downloads beside the most downloaded one's.
  const total = (r) => r.files.reduce((sum, f) => sum + f.count, 0);
  const most = Math.max(...releases.map(total)), all = releases.reduce((sum, r) => sum + total(r), 0);
  const history = make('div', '', { className: 'history' });
  history.append(make('h3', 'Every version'), make('p', `${releases.length} releases since ${day(releases.at(-1).date)}, downloaded ${all.toLocaleString('en')} times. Open one for its files.`, { className: 'intro' }));
  const row = (r) => {
    const d = make('details'), s = make('summary'), bar = make('i');
    bar.style.width = `${Math.max(0.5, total(r) / most * 100)}%`;
    const track = make('span', '', { className: 'track' });
    track.append(bar);
    s.append(make('b', version(r.tag)), make('time', day(r.date), { dateTime: r.date }), track, make('span', total(r).toLocaleString('en'), { className: 'count', title: 'downloads' }));
    d.append(s);
    d.addEventListener('toggle', () => {
      if (d.children.length > 1) return;
      const list = make('ul');
      for (const f of r.files) {
        const li = make('li');
        li.append(make('a', f.name, { href: link(r, f) }), make('span', `${size(f.size)}, ${f.count.toLocaleString('en')} downloads`));
        list.append(li);
      }
      const notes = make('p');
      notes.append(make('a', 'What changed', { href: `${REPO}/tag/${encodeURIComponent(r.tag)}` }));
      d.append(notes, list);
    });
    return d;
  };
  history.append(...releases.slice(0, 6).map(row));
  if (releases.length > 6) {
    const older = make('button', `Show the ${releases.length - 6} older ones`, { className: 'pill plain' });
    older.onclick = () => older.replaceWith(...releases.slice(6).map(row));
    history.append(older);
  }
  box.append(history);
}
