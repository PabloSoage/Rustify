// desktopApp/login/src/player.js — run in every page of the player's window before its own scripts.
(function () {
  if (location.hostname !== 'open.spotify.com' || window.top !== window) return;

  // The player keeps its media element out of the document: it is met when it plays.
  var elements = [];
  var realPlay = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () {
    if (elements.indexOf(this) < 0) elements.push(this);
    return realPlay.apply(this, arguments);
  };
  function sounding() {
    var known = elements.filter(function (e) { return e.duration > 0; });
    return known.find(function (e) { return !e.paused; }) || known[known.length - 1] || null;
  }

  function one(selector) { return document.querySelector(selector); }
  function press(selector) {
    var button = one(selector);
    if (!button || button.disabled) return false;
    button.click();
    return true;
  }
  var TOGGLE = '[data-testid="control-button-playpause"]';

  // What asks for money or another app has no place in a window of Rustify's.
  var css = '[data-testid="upgrade-button"],a[href="/download"],a[href*="spotify.com/download"],' +
    'a[role="menuitem"][href*="/premium/"]{display:none!important}';
  function dress() {
    if (!document.head || document.getElementById('rustify-style')) return;
    var style = document.createElement('style');
    style.id = 'rustify-style';
    style.textContent = css;
    document.head.appendChild(style);
  }
  document.addEventListener('DOMContentLoaded', dress);

  var volume = 1, wanted = null, wantedUntil = 0;

  // A song asked for: its page is opened, and its button pressed once it is there.
  function open(uri) {
    var parts = /^spotify:(track|album|playlist|artist|episode|show):([A-Za-z0-9]{10,40})$/.exec(uri || '');
    if (!parts) return;
    var path = '/' + parts[1] + '/' + parts[2];
    sessionStorage.setItem('rustify-open', JSON.stringify({ path: path, until: Date.now() + 20000 }));
    location.assign(path);
  }
  try {
    var kept = JSON.parse(sessionStorage.getItem('rustify-open') || 'null');
    if (kept && kept.until > Date.now()) { wanted = kept.path; wantedUntil = kept.until; }
    sessionStorage.removeItem('rustify-open');
  } catch (e) {}

  function start() {
    if (!wanted) return;
    if (Date.now() > wantedUntil || location.pathname.indexOf(wanted) < 0) { wanted = null; return; }
    // Once: a second press pauses it.
    if (press('[data-testid="action-bar-row"] [data-testid="play-button"]')) wanted = null;
  }

  window.__rustify = function (command) {
    var e = sounding();
    switch (command.do) {
      case 'open': open(command.uri); break;
      case 'play': if (!e || e.paused) press(TOGGLE); break;
      case 'pause': if (e && !e.paused) press(TOGGLE); break;
      case 'next': press('[data-testid="control-button-skip-forward"]'); break;
      case 'previous': press('[data-testid="control-button-skip-back"]'); break;
      case 'seek': if (e) e.currentTime = Math.max(0, command.ms / 1000); break;
      case 'volume': volume = Math.min(1, Math.max(0, command.to)); break;
    }
    tell(true);
  };

  // What is neither a song nor an episode is silenced while it lasts.
  var hushed = false;
  function hush(e) {
    var now = one('[data-testid="now-playing-widget"]');
    if (!e || !now) return;
    var ad = !!one('[data-testid="context-item-info-ad-subtitle"],[data-testid="ad-companion-card"]') ||
      (e.duration > 0 && e.duration <= 65 && !now.querySelector('a[href*="/track/"],a[href*="/episode/"],a[href*="uri=spotify"]'));
    if (ad && !e.muted) { e.muted = true; hushed = true; }
    else if (!ad && hushed) { e.muted = false; hushed = false; }
  }

  var last = '';
  function tell(always) {
    var e = sounding(), meta = navigator.mediaSession && navigator.mediaSession.metadata;
    var link = one('[data-testid="now-playing-widget"] a[href*="/track/"], [data-testid="now-playing-widget"] a[href*="uri=spotify"]');
    var id = link && /(?:track\/|track(?::|%3A))([A-Za-z0-9]{22})/.exec(link.href);
    var art = meta && meta.artwork && meta.artwork.length ? meta.artwork[meta.artwork.length - 1].src : null;
    var state = {
      playing: !!e && !e.paused && !e.ended,
      positionMs: e ? Math.round(e.currentTime * 1000) : 0,
      durationMs: e && isFinite(e.duration) ? Math.round(e.duration * 1000) : 0,
      title: meta ? meta.title : null, artist: meta ? meta.artist : null, album: meta ? meta.album : null,
      cover: art, trackId: id ? id[1] : null,
      signedIn: !one('[data-testid="login-button"]') && !!one('[data-testid="user-widget-link"]'),
      canPlay: !!one(TOGGLE)
    };
    if (e && Math.abs(e.volume - volume) > 0.01) e.volume = volume;
    var text = JSON.stringify(state);
    if (always || text !== last) { last = text; window.ipc.postMessage(text); }
  }
  setInterval(function () { dress(); start(); hush(sounding()); tell(false); }, 500);
})();
