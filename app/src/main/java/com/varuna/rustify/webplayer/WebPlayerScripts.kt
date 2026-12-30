package com.varuna.rustify.webplayer

/** What [WebPlayerController] runs in Spotify's page: reading its state, pressing its buttons, and what a WebView lacks. */
internal object WebPlayerScripts {
    const val JS_PAGE_NOTICE = """
        (function(){
          try {
            // Ordered: the things that exist only to say something wrong first, and open dialogs
            // last — a dialog is worth reporting (the first measurement found two open and nobody
            // knew what they were) but it is the one most likely to be something ordinary.
            var sels = ['[role="alert"]', '[role="alertdialog"]', '[aria-live="assertive"]',
                        '[data-testid*="error"]', '[data-testid*="notification"]',
                        '[data-testid*="toast"]', '[data-testid*="banner"]',
                        '[role="dialog"]', '[aria-modal="true"]'];
            // Only what is actually on screen. The first measurement reported Spotify's language
            // chooser and a country list, which are in the markup of every page and were never shown
            // to anyone — an invisible dialog is not the page telling the user something, and quoting
            // it as if it were is how a diagnostic starts inventing leads.
            function visible(el){
              try {
                if (!el.offsetParent && getComputedStyle(el).position !== 'fixed') return false;
                var r = el.getBoundingClientRect();
                return r.width > 0 && r.height > 0;
              } catch (x) { return false; }
            }
            var out = [];
            for (var i = 0; i < sels.length && out.length < 3; i++) {
              var els = document.querySelectorAll(sels[i]);
              for (var j = 0; j < els.length && out.length < 3; j++) {
                if (!visible(els[j])) continue;
                var t = (els[j].textContent || '').trim().replace(/\s+/g, ' ');
                if (t && out.indexOf(t) === -1) out.push(t.slice(0, 70));
              }
            }
            return out.join(' | ');
          } catch (e) { return ''; }
        })();
    """

    /** Hides what asks for Premium or for another app, and silences what is neither a song nor an episode while it lasts. */
    const val JS_QUIET = """
        (function(){
          if (window.__rustifyQuiet) return;
          window.__rustifyQuiet = true;
          var ours = false;
          setInterval(function(){
            try {
              if (document.head && !document.getElementById('rustify-quiet')) {
                var style = document.createElement('style');
                style.id = 'rustify-quiet';
                style.textContent = '[data-testid="upgrade-button"],a[href="/download"],a[href*="spotify.com/download"],' +
                  'a[role="menuitem"][href*="/premium/"]{display:none!important}';
                document.head.appendChild(style);
              }
              var e = window.__rustifyMedia, now = document.querySelector('[data-testid="now-playing-widget"]');
              if (!e || !now) return;
              var ad = !!document.querySelector('[data-testid="context-item-info-ad-subtitle"],[data-testid="ad-companion-card"]') ||
                (e.duration > 0 && e.duration <= 65 && !now.querySelector('a[href*="/track/"],a[href*="/episode/"],a[href*="uri=spotify"]'));
              if (ad && !e.muted) { e.muted = true; ours = true; }
              else if (!ad && ours) { e.muted = false; ours = false; }
            } catch (x) {}
          }, 400);
        })();
    """

    const val JS_PAGE_STATE =
        "(function(){try{return document.readyState+'|'+(window.isSecureContext?'1':'0')+'|'+location.href;}" +
        "catch(e){return 'error|0|';}})();"

    fun click(testId: String) =
        "(function(){var b=document.querySelector('[data-testid=\"$testId\"]'); if(b){b.click();}})();"

    /**
     * Finds the element producing sound, which is **not** always in the document.
     *
     * `document.querySelector('video,audio')` was the whole detection, and on the phone page it
     * finds nothing while the song is audibly playing: the element is constructed in script and fed
     * by MSE without ever being appended. Everything downstream then went wrong at once — the
     * self-test reported "playback starts" as failed on a track it could hear, and
     * [awaitPlaybackStart] read "metadata but no player of its own" and fired a Spotify Connect
     * takeover at a page that *was* the player, which is what made the song stop and restart.
     *
     * So collect from three places — the document, the element the hook below caught calling
     * `play()`, and same-origin frames — and then **choose**, rather than taking the first hit. A
     * page can hold more than one: web players routinely keep a silent, muted element alive purely
     * to own the media session, and picking that one turns a false negative into the worse failure,
     * a self-test that passes while nothing is audible. The score prefers, in order, an element that
     * is running, one that can be heard, and one whose duration looks like a song.
     */
    const val JS_MEDIA_FN = """
        function __rmMedia(){
          var seen = [];
          function add(e){ if (e && seen.indexOf(e) === -1) seen.push(e); }
          var nodes = document.querySelectorAll('video,audio');
          for (var i = 0; i < nodes.length; i++) add(nodes[i]);
          add(window.__rustifyMedia);
          var fs = document.getElementsByTagName('iframe');
          for (var j = 0; j < fs.length; j++) {
            try {
              var d = fs[j].contentDocument;
              if (!d) continue;
              var inner = d.querySelectorAll('video,audio');
              for (var k = 0; k < inner.length; k++) add(inner[k]);
            } catch (x) {}
          }
          if (!seen.length) return null;
          function score(e){
            var s = 0;
            if (!e.paused) s += 8;
            if (!e.muted && e.volume > 0) s += 4;
            if (isFinite(e.duration) && e.duration > 1) s += 2;
            if (e.currentTime > 0) s += 1;
            return s;
          }
          var best = seen[0], bestScore = score(best);
          for (var n = 1; n < seen.length; n++) {
            var s2 = score(seen[n]);
            if (s2 > bestScore) { best = seen[n]; bestScore = s2; }
          }
          return best;
        }
    """

    /**
     * Records whichever media element the page plays, attached to the document or not.
     *
     * Patching the prototype catches it at the only moment it is guaranteed to be reachable — the
     * call that starts it — and the capturing listeners catch elements handed to a source that
     * starts on its own. Installed on every navigation; the `window` flag keeps it to one layer.
     */
    const val JS_MEDIA_HOOK = """
        (function(){
          try {
            if (window.__rustifyMediaHook) return 'already';
            window.__rustifyMediaHook = true;
            var proto = window.HTMLMediaElement && HTMLMediaElement.prototype;
            if (proto && proto.play) {
              var play = proto.play;
              proto.play = function(){
                try { window.__rustifyMedia = this; } catch (e) {}
                return play.apply(this, arguments);
              };
            }
            ['playing', 'loadedmetadata', 'timeupdate'].forEach(function(t){
              document.addEventListener(t, function(e){
                var el = e && e.target;
                if (el && typeof el.currentTime === 'number') window.__rustifyMedia = el;
              }, true);
            });
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Takes out a consent dialog that can no longer be answered — **if there is one, and there was
     * not.**
     *
     * Written because the device picker came back with "Configuración de cookies" as the only labelled
     * control on the page, which read as OneTrust's banner sitting over everything: the filter lists
     * block `cdn.cookielaw.org/otSDKStub.js`, so the markup would render with no script left to
     * dismiss it. The next measurement reported no `consent:` at all — this removed nothing, because
     * with its script blocked OneTrust never builds a banner in the first place. That string was one
     * of Spotify's own page controls, and what actually fixed the picker was widening the selectors
     * that look for device entries; it now answers `switched to "Este navegador web"`.
     *
     * Kept, because it costs a guard and two id lookups per mutation batch and it removes a real
     * variable: if the filter lists ever let the SDK through half-way, or Spotify changes provider, a
     * modal consent dialog over the player is exactly the kind of thing that would look like yet
     * another unexplained failure. When there is nothing to remove it says nothing, which is the
     * behaviour a diagnostic should have.
     *
     * The overlay would be removed rather than accepted. Consent cannot be recorded anyway with the
     * SDK blocked, and clicking "accept" on somebody's behalf to unblock a page is not ours to do.
     */
    const val JS_DISMISS_CONSENT = """
        (function(){
          try {
            if (window.__rustifyConsent) return 'already';
            window.__rustifyConsent = true;
            window.__rustifyConsentRemoved = 0;
            var SELS = ['#onetrust-consent-sdk', '#onetrust-banner-sdk', '#onetrust-pc-sdk',
                        '.onetrust-pc-dark-filter', '.ot-fade-in'];
            function present(){
              return document.getElementById('onetrust-consent-sdk') ||
                     document.getElementById('onetrust-banner-sdk');
            }
            function sweep(){
              var removed = 0;
              for (var i = 0; i < SELS.length; i++) {
                var els = document.querySelectorAll(SELS[i]);
                for (var j = 0; j < els.length; j++) { els[j].remove(); removed++; }
              }
              if (removed) {
                try {
                  document.documentElement.style.overflow = '';
                  if (document.body) {
                    document.body.style.overflow = '';
                    document.body.classList.remove('ot-overflow-hidden');
                  }
                } catch (e) {}
                window.__rustifyConsentRemoved += removed;
              }
              return removed;
            }
            sweep();
            var mo = new MutationObserver(function(){ if (present()) sweep(); });
            mo.observe(document.documentElement, { childList: true, subtree: true });
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Gives the rejection a stack, by catching it where it is *created* instead of where it lands.
     *
     * One line has survived twelve rounds of narrowing: `rejected: undefined`, from the page under
     * test, and everything else on that page is explained. `unhandledrejection` cannot help — a value
     * rejected with `undefined` carries no stack, because nothing was ever thrown. But the *call* that
     * rejected it has one, and that is reachable if we are holding the `reject` function when it is
     * called.
     *
     * So `Promise` is wrapped: the executor's `reject`, and the static `Promise.reject`. When either
     * is called with `undefined` or `null` — deliberate abandonment, not an error — three frames of
     * the stack go to the console. Minified frames still name the chunk and the function, which is
     * three chunks more than "undefined".
     *
     * **This one has a real cost and it is worth stating.** `RP.prototype = P.prototype` keeps
     * `instanceof` working, but `Promise.prototype.constructor` still points at the original, so code
     * comparing `x.constructor === Promise` now sees false. And only promises the page builds with
     * `new Promise` or `Promise.reject` pass through here at all — `async`/`await` and `.then` chains
     * use the intrinsic constructor and are invisible to this. It is desktop-only, like the rest, so
     * the phone page that actually plays is untouched.
     *
     * How to tell if it broke something rather than measured it: the build counters. If `made`, `mse`
     * and `eme` come back as anything other than `1, 1, 7`, the wrapper changed the page's behaviour
     * and its output cannot be trusted.
     */
    const val JS_PROMISE_TRACE = """
        (function(){
          try {
            if (window.__rustifyPromise) return 'already';
            if (!window.Promise) return 'unsupported';
            window.__rustifyPromise = true;
            var P = window.Promise;
            function frames(){
              try {
                return String(new Error().stack || '').split('\n').slice(2, 5)
                       .map(function(s){ return s.trim().replace(/^at\s+/, ''); })
                       .join(' < ').slice(0, 180);
              } catch (x) { return '?'; }
            }
            // Stamped like every other message, but inline: this hook is declared before the shared
            // pg() helper and a const cannot reach forward.
            function note(where, v){
              try {
                var seg = (location.pathname.split('/').filter(Boolean).pop() || 'root').slice(0, 8);
                console.error('[rustify:' + seg + '] ' + where + '(' +
                              (v === null ? 'null' : 'undefined') + ') @ ' + frames());
              } catch (x) {}
            }
            var RP = function(executor){
              return new P(function(res, rej){
                executor(res, function(v){
                  if (v === undefined || v === null) note('reject', v);
                  rej(v);
                });
              });
            };
            RP.prototype = P.prototype;
            RP.resolve = P.resolve.bind(P);
            RP.all = P.all.bind(P);
            RP.race = P.race.bind(P);
            if (P.allSettled) RP.allSettled = P.allSettled.bind(P);
            if (P.any) RP.any = P.any.bind(P);
            RP.reject = function(v){
              if (v === undefined || v === null) note('Promise.reject', v);
              return P.reject(v);
            };
            window.Promise = RP;
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * `pg()` — the page a console message came from, as its last path segment.
     *
     * Shared by the hooks below, because without it the error list cannot be trusted. Opening a track
     * is a navigation, and the page being navigated *away* from has requests in flight: those abort at
     * commit, and an aborted `fetch` rejects with the same `TypeError: Failed to fetch` as one that
     * never left. Three runs produced three different sets of failing hosts, which is what that noise
     * looks like. `intl-es` is the home page the test starts on; the track id is the page under test.
     */
    const val JS_PAGE_TAG = """
        function pg(){
          try {
            var p = location.pathname.split('/').filter(Boolean);
            return (p[p.length - 1] || 'root').slice(0, 8);
          } catch (x) { return '?'; }
        }
    """

    /**
     * Asks again, without whatever this CDM refuses, when an EME request is turned down.
     *
     * Written for a hypothesis the next measurement killed. The split probe reports `pstate:ok
     * plicense:NotSupportedError`: persistent *state* is supported after all, and the only refusal is
     * `persistent-license` — the session type offline downloads need and streaming never asks for. So
     * Widevine is not what stops the desktop page. Four of five configurations pass and each one
     * instantiates a CDM.
     *
     * It stays because it costs nothing and can only run after the page's own request has already
     * failed — the worst case is the failure that was going to happen anyway — and because the
     * counter it keeps is now the more useful half: **whether the page asks for EME at all**. A page
     * that never asks has died before the part where DRM could matter.
     *
     * It says so in the console when it fires, because a shim that silently changes what a page asked
     * for is worse than no shim.
     */
    const val JS_EME_RELAX = """
        (function(){
          try {
            if (window.__rustifyEme) return 'already';
            if (!navigator.requestMediaKeySystemAccess) return 'unsupported';
            window.__rustifyEme = true;
            $JS_PAGE_TAG
            var orig = navigator.requestMediaKeySystemAccess.bind(navigator);
            // Kept reachable so the self-test can still measure what the CDM really refuses. Asking
            // through the shim would answer "supported" for the one configuration being investigated.
            window.__rustifyEmeOrig = orig;
            navigator.requestMediaKeySystemAccess = function(keySystem, configs){
              try { window.__rustifyEmeCalls = (window.__rustifyEmeCalls || 0) + 1; } catch (e) {}
              return orig(keySystem, configs).catch(function(err){
                var relaxed = [], changed = false;
                try {
                  (configs || []).forEach(function(c){
                    var copy = {};
                    for (var k in c) copy[k] = c[k];
                    if (copy.persistentState === 'required') { copy.persistentState = 'optional'; changed = true; }
                    if (copy.sessionTypes && copy.sessionTypes.join(',') !== 'temporary') {
                      copy.sessionTypes = ['temporary'];
                      changed = true;
                    }
                    relaxed.push(copy);
                  });
                } catch (e) { throw err; }
                if (!changed) throw err;
                console.error('[rustify:' + pg() + '] EME retried without persistent state (was ' +
                              ((err && err.name) || '?') + ')');
                return orig(keySystem, relaxed);
              });
            };
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Routes what `console.error` never sees into the same pipe.
     *
     * A bundled application catches most of its own failures, and an unhandled promise rejection is
     * not guaranteed to reach [WebChromeClient.onConsoleMessage] on every WebView build. Both are
     * re-emitted as console errors here, tagged, so the one channel that is being read carries them.
     *
     * Naming what failed is the whole job, and the first version did not. Two things get thrown that
     * are not `Error`s and reduce to nothing useful when concatenated:
     *
     *  - A capture-phase `error` listener on `window` also receives the **resource** load failures
     *    that bubble up from elements. Those carry no message at all — the previous version printed
     *    them as the bare word "error" — but they do carry the URL that would not load, which is the
     *    only part worth having.
     *  - A promise rejected with `undefined`, or with a plain object, printed as "unknown". Reported
     *    by shape now, so at least its type and fields survive.
     *
     * Every message carries the page it came from — see [JS_PAGE_TAG].
     */
    const val JS_ERROR_HOOK = """
        (function(){
          try {
            if (window.__rustifyErrHook) return 'already';
            window.__rustifyErrHook = true;
            function cut(v, n){ try { return String(v).slice(0, n); } catch (x) { return '?'; } }
            $JS_PAGE_TAG
            window.addEventListener('error', function(e){
              try {
                var t = e && e.target;
                if (t && t !== window && (t.src || t.href)) {
                  console.error('[rustify:' + pg() + '] resource failed: ' + (t.tagName || '?') + ' ' +
                                cut(t.src || t.href, 120));
                  return;
                }
                var m = (e && (e.message || (e.error && e.error.message))) || 'no message';
                console.error('[rustify:' + pg() + '] uncaught: ' + cut(m, 160) +
                              (e && e.filename ? ' @ ' + cut(e.filename, 60) : ''));
              } catch (x) {}
            }, true);
            window.addEventListener('unhandledrejection', function(e){
              try {
                var r = e ? e.reason : undefined;
                var d;
                if (r === undefined) d = 'undefined';
                else if (r === null) d = 'null';
                else if (r.message) d = (r.name ? r.name + ': ' : '') + cut(r.message, 160);
                else if (typeof r === 'object') {
                  try { d = cut(JSON.stringify(r), 160); }
                  catch (y) { d = Object.prototype.toString.call(r); }
                } else d = cut(r, 160);
                var at = (r && r.stack) ? cut(String(r.stack).split('\n')[1], 80) : '';
                console.error('[rustify:' + pg() + '] rejected: ' + d + (at ? ' @' + at : ''));
              } catch (x) {}
            });
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Makes the rest of the browser agree with the user agent string, for the desktop page only.
     *
     * `WebSettings.userAgentString` rewrites one header and nothing else. Everything else a page can
     * ask still answers Android: `navigator.userAgentData.mobile` is true, its platform is "Android",
     * `navigator.platform` is a Linux string and `maxTouchPoints` is not zero. A page that trusts the
     * header gets the desktop bundle; a page that then asks the client hints — which is what a modern
     * player does — gets told it is on a phone after the desktop code has already been chosen. The
     * halves disagree, and the half that builds the player is the one that loses.
     *
     * This is the difference between our WebView and the Firefox that works on the same device with
     * "request desktop site": Gecko does not implement client hints at all, so there is nothing there
     * to contradict the header.
     *
     * Only the low-entropy surface is covered — it is what feature detection reads, and the request
     * headers (`Sec-CH-UA-Mobile`, `Sec-CH-UA-Platform`) cannot be reached from here at all.
     */
    const val JS_DESKTOP_SHIM = """
        (function(){
          try {
            if (window.__rustifyDesktopShim) return 'already';
            window.__rustifyDesktopShim = true;
            function def(obj, name, value){
              try {
                Object.defineProperty(obj, name, { get: function(){ return value; }, configurable: true });
              } catch (e) {}
            }
            def(navigator, 'platform', 'Win32');
            def(navigator, 'maxTouchPoints', 0);
            def(navigator, 'vendor', 'Google Inc.');
            var brands = (navigator.userAgentData && navigator.userAgentData.brands) || [];
            def(navigator, 'userAgentData', {
              brands: brands,
              mobile: false,
              platform: 'Windows',
              getHighEntropyValues: function(){
                return Promise.resolve({
                  architecture: 'x86', bitness: '64', brands: brands, fullVersionList: brands,
                  mobile: false, model: '', platform: 'Windows', platformVersion: '10.0.0'
                });
              },
              toJSON: function(){ return { brands: brands, mobile: false, platform: 'Windows' }; }
            });
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Counts the three things a page must do before it can make a sound, so that "no media element"
     * can say *how far it got*.
     *
     * Every diagnosis so far has run out of road at the same place: every check passes, no player is
     * built, and the only unexplained line is a promise rejected with `undefined` from a minified
     * vendor chunk. That message names nothing. These counters do — a page that never constructed a
     * media element, never opened a `MediaSource` and never asked for a key system failed somewhere
     * well before playback, and one that did all three and still has no element failed at the end.
     * Opposite investigations, and until now nothing separated them.
     *
     * `Audio` and `MediaSource` are wrapped as well as `document.createElement`, because `new Audio()`
     * does not go through the document, and constructing a `MediaSource` is the step that actually
     * commits to streaming (unlike `isTypeSupported`, which anyone can ask). The wrappers keep the
     * original prototypes and statics, so `instanceof` and feature detection are unaffected.
     *
     * Desktop only. The phone page works, and instrumenting a working path with this much monkey
     * patching risks breaking the one mode that plays.
     */
    const val JS_BUILD_PROBE = """
        (function(){
          try {
            if (window.__rustifyBuildProbe) return 'already';
            window.__rustifyBuildProbe = true;
            window.__rustifyMade = 0;
            window.__rustifyMse = 0;
            // The elements themselves, so the report can say what state they were left in. Kept out
            // of __rmMedia deliberately: a created, silent element must never be mistaken for
            // playback, which is the failure that reads as success.
            window.__rustifyMadeEls = [];
            function keep(el){
              try { if (window.__rustifyMadeEls.length < 3) window.__rustifyMadeEls.push(el); } catch (e) {}
            }
            // Never reset: JS_EME_RELAX may have counted before this ran.
            window.__rustifyEmeCalls = window.__rustifyEmeCalls || 0;
            var create = document.createElement;
            document.createElement = function(tag){
              var el = create.apply(document, arguments);
              try {
                var t = String(tag).toLowerCase();
                if (t === 'audio' || t === 'video') { window.__rustifyMade++; keep(el); }
              } catch (e) {}
              return el;
            };
            var A = window.Audio;
            if (A) {
              var W = function(src){
                var el = src === undefined ? new A() : new A(src);
                try { window.__rustifyMade++; keep(el); } catch (e) {}
                return el;
              };
              W.prototype = A.prototype;
              window.Audio = W;
            }
            var MS = window.MediaSource;
            if (MS) {
              var M = function(){
                var ms = new MS();
                // Kept, not just counted. Its own readyState is the difference between a source that
                // was never attached to the element and one that was and got no data.
                try { window.__rustifyMse++; window.__rustifyMsObj = ms; } catch (e) {}
                return ms;
              };
              M.prototype = MS.prototype;
              M.isTypeSupported = function(t){ return MS.isTypeSupported(t); };
              window.MediaSource = M;
            }
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Tells the page it is on screen, and gives it frames, because it is neither.
     *
     * This WebView is **deliberately never attached to a window** — that is what lets audio survive
     * leaving the screen (see [mainHandler]) — and a document with nowhere to draw is a hidden
     * document. Two consequences, and the second one is not cosmetic:
     *
     *  - `document.visibilityState` reads `hidden`, and a player that waits to be seen before doing
     *    anything waits forever.
     *  - **`requestAnimationFrame` never fires.** Frames are driven by the compositor, and a hidden
     *    document has no frames. Anything a page sequences through rAF simply stops — not with an
     *    error, not slowly, just never — which is precisely the shape of this failure: a player built
     *    completely (element, media source, seven EME negotiations) and then nothing.
     *
     * Lying about the property does not bring the frames back; those come from the compositor, which
     * is not reading our getter. So rAF is re-implemented on a timer, and only when the document
     * really was hidden when this ran — the real value is recorded first, and reported by the
     * self-test, so this can be told apart from a page that was visible and stalled anyway.
     *
     * **Measured, and it was not this**: `vis:visible raf:yes`. A detached WebView still reports a
     * visible document and still gets frames, so neither branch of the argument above applies here and
     * the timer path never installs. Kept for the measurement, which is the part that earned its place
     * — it is now one line on the report instead of a plausible story nobody had checked.
     *
     * Negative ids for the timer-backed callbacks, so `cancelAnimationFrame` can route each id back to
     * whichever mechanism issued it and the two can never collide.
     *
     * Desktop only, for the same reason as [JS_BUILD_PROBE]: the phone page plays, and it plays
     * detached, so it does not need this and must not be risked by it.
     */
    const val JS_VISIBLE_SHIM = """
        (function(){
          try {
            if (window.__rustifyVisShim) return 'already';
            window.__rustifyVisShim = true;
            // Recorded before anything is changed - it is the measurement this whole shim rests on.
            window.__rustifyVis = document.visibilityState;
            window.__rustifyRaf = 'pending';
            try {
              window.requestAnimationFrame(function(){
                if (window.__rustifyRaf === 'pending') window.__rustifyRaf = 'yes';
              });
              setTimeout(function(){
                if (window.__rustifyRaf === 'pending') window.__rustifyRaf = 'no';
              }, 600);
            } catch (e) {}
            function def(name, value){
              try {
                Object.defineProperty(document, name, {
                  get: function(){ return value; }, configurable: true
                });
              } catch (e) {}
            }
            def('visibilityState', 'visible');
            def('hidden', false);
            def('webkitVisibilityState', 'visible');
            def('webkitHidden', false);
            var stalled = window.__rustifyVis !== 'visible';
            if (stalled && window.requestAnimationFrame) {
              var raf = window.requestAnimationFrame.bind(window);
              var caf = window.cancelAnimationFrame ? window.cancelAnimationFrame.bind(window) : null;
              var timers = {}, next = 1;
              window.requestAnimationFrame = function(cb){
                var id = next++;
                timers[id] = setTimeout(function(){
                  delete timers[id];
                  try { cb(performance.now()); } catch (e) {}
                }, 16);
                return -id;
              };
              window.cancelAnimationFrame = function(id){
                if (id < 0) { clearTimeout(timers[-id]); delete timers[-id]; return; }
                if (caf) return caf(id);
              };
            }
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /**
     * Names the request that dies, for a page whose own error reporting says only `undefined`.
     *
     * The player is a network application before it is an audio one: it fetches a token, resolves the
     * hosts it should talk to, opens a websocket to be reachable as a device, and registers itself as
     * one. Any of those failing leaves it sitting there with nothing to play through — which is what
     * we see — and none of them announce themselves. One already showed up by accident, *Failed to
     * resolve endpoints via x-resolve. Using fallbacks!*, and there was no way to tell whether the
     * fallbacks then worked.
     *
     * Only Spotify's own hosts are reported, and only failures. Everything else on that page is
     * advertising, consent and telemetry, and it drowns the interesting line — the self-test shows a
     * handful of errors, so what goes in them has to be worth the space. Websockets are reported
     * whatever the host, since there are only a couple and a closed one is never routine.
     */
    const val JS_NET_HOOK = """
        (function(){
          try {
            if (window.__rustifyNetHook) return 'already';
            window.__rustifyNetHook = true;
            function cut(v, n){ try { return String(v).slice(0, n); } catch (x) { return '?'; } }
            $JS_PAGE_TAG
            function loc(u){
              try { var a = document.createElement('a'); a.href = u; return a; } catch (x) { return null; }
            }
            function tag(u){
              var a = loc(u);
              return a ? a.hostname + cut(a.pathname, 36) : cut(u, 56);
            }
            function ours(u){
              var a = loc(u);
              return !a || /spotify|scdn\.co|pscdn\.co/.test(a.hostname);
            }
            // Bound to window on purpose: a module calling bare `fetch()` in strict mode passes an
            // undefined receiver, and native fetch answers that with "Illegal invocation" — which
            // would break every request on the page instead of measuring them.
            var of = window.fetch && window.fetch.bind(window);
            if (of) {
              // Kept reachable so the reachability probe does not report itself as page traffic.
              window.__rustifyFetchOrig = of;
              window.fetch = function(input){
                var u = (input && input.url) || input;
                return of.apply(null, arguments).then(function(r){
                  try {
                    if (r && !r.ok && ours(u)) console.error('[rustify:' + pg() + '] http ' + r.status + ' ' + tag(u));
                  } catch (x) {}
                  return r;
                }, function(e){
                  try {
                    if (ours(u)) console.error('[rustify:' + pg() + '] fetch failed: ' + tag(u) +
                                               ' - ' + cut((e && e.message) || e, 60));
                  } catch (x) {}
                  throw e;
                });
              };
            }
            var XP = window.XMLHttpRequest && XMLHttpRequest.prototype;
            if (XP && XP.open && XP.send) {
              var open = XP.open, send = XP.send;
              XP.open = function(method, url){
                try { this.__rustifyUrl = url; } catch (e) {}
                return open.apply(this, arguments);
              };
              XP.send = function(){
                var self = this;
                try {
                  self.addEventListener('error', function(){
                    if (ours(self.__rustifyUrl)) console.error('[rustify:' + pg() + '] xhr failed: ' + tag(self.__rustifyUrl));
                  });
                  self.addEventListener('load', function(){
                    if (self.status >= 400 && ours(self.__rustifyUrl)) {
                      console.error('[rustify:' + pg() + '] xhr ' + self.status + ' ' + tag(self.__rustifyUrl));
                    }
                  });
                } catch (e) {}
                return send.apply(this, arguments);
              };
            }
            var OW = window.WebSocket;
            if (OW) {
              var S = function(url, protocols){
                var ws = protocols === undefined ? new OW(url) : new OW(url, protocols);
                try {
                  var opened = false, msgs = 0, at = Date.now();
                  ws.addEventListener('open', function(){ opened = true; at = Date.now(); });
                  ws.addEventListener('message', function(){ msgs++; });
                  ws.addEventListener('error', function(){
                    console.error('[rustify:' + pg() + '] ws error: ' + tag(url));
                  });
                  ws.addEventListener('close', function(e){
                    // 1000 is a normal close. Anything else, on a socket the player needs to stay
                    // reachable through, is the failure rather than the cleanup.
                    //
                    // The code alone was not enough: a 4000 is application-chosen, which already says
                    // the handshake succeeded and the server hung up on purpose. Whether it ever
                    // opened, how many messages arrived first and how long it lasted are what say
                    // *why* - a socket closed before its first message never delivered the connection
                    // id the player needs, and one that dies after 30 idle seconds is a timeout.
                    if (!e || e.code !== 1000) {
                      console.error('[rustify:' + pg() + '] ws closed ' + ((e && e.code) || '?') + ' ' + tag(url) +
                                    (opened ? ' opened' : ' never opened') +
                                    ' msgs ' + msgs + ' after ' + (Date.now() - at) + 'ms' +
                                    (e && e.reason ? ' reason ' + cut(e.reason, 40) : ''));
                    }
                  });
                } catch (x) {}
                return ws;
              };
              S.prototype = OW.prototype;
              ['CONNECTING', 'OPEN', 'CLOSING', 'CLOSED'].forEach(function(k){ S[k] = OW[k]; });
              window.WebSocket = S;
            }
            return 'installed';
          } catch (e) { return 'error'; }
        })();
    """

    /** Backs [mediaReport]. Declared here because it interpolates [JS_MEDIA_FN]. */
    val JS_MEDIA_REPORT = """
        (function(){
          try {
            $JS_MEDIA_FN
            var inDom = document.querySelectorAll('video,audio').length;
            var m = __rmMedia();
            // How far it got, not just that it did not arrive — see [JS_BUILD_PROBE].
            if (!m) {
              var made = window.__rustifyMade === undefined ? '?' : window.__rustifyMade;
              var line = 'no media element (made ' + made +
                         ', mse ' + (window.__rustifyMse === undefined ? '?' : window.__rustifyMse) +
                         ', eme ' + (window.__rustifyEmeCalls || 0) + ')';
              // What the elements it *did* build were left holding.
              //
              // The previous version reported `nosrc` from `e.src` alone, and that was wrong in a way
              // that inverted the conclusion: MSE is attached either through `URL.createObjectURL` —
              // which does set `src` — or by assigning the MediaSource straight to `srcObject`, which
              // does not. An element fed the modern way reads as having no source at all.
              //
              // So: how it was attached, and then the four things that say where it stopped.
              // `networkState` separates "no source" (0) from "fetching" (2) and "nothing to fetch"
              // (3); `buffered.length` says whether any audio ever arrived; the MediaSource's own
              // readyState says whether it was ever attached (`open`) or is still `closed`; and the
              // source buffer count says whether the player got as far as asking for a format.
              var els = window.__rustifyMadeEls || [];
              for (var i = 0; i < els.length && i < 2; i++) {
                var e = els[i];
                var src = e.src ? 'src' : (e.srcObject ? 'srcobj' : 'nosrc');
                line += ' [rs' + e.readyState + ' net' + e.networkState + ' ' + src +
                        (e.error ? ' err' + e.error.code : '') +
                        ' buf' + ((e.buffered && e.buffered.length) || 0) +
                        (e.paused ? '' : ' running') + ']';
              }
              var ms = window.__rustifyMsObj;
              if (ms) {
                line += ' [ms:' + ms.readyState +
                        ' sb' + ((ms.sourceBuffers && ms.sourceBuffers.length) || 0) + ']';
              }
              // Whether the page was even considered on screen, and whether it was getting frames.
              // Both measured before [JS_VISIBLE_SHIM] changed either.
              if (window.__rustifyVis) {
                line += ' vis:' + window.__rustifyVis + ' raf:' + (window.__rustifyRaf || '?');
              }
              // Whether a consent overlay was in the way, and how much of it there was.
              if (window.__rustifyConsentRemoved) line += ' consent:' + window.__rustifyConsentRemoved;
              return line;
            }
            function t(v){ return isFinite(v) ? Math.round(v) + 's' : '?'; }
            return (m.paused ? 'paused' : 'playing') + ' ' + t(m.currentTime) + '/' + t(m.duration) +
                   ' · ' + (m.muted ? 'muted' : 'vol ' + m.volume) +
                   ' · ' + inDom + ' in DOM' + (document.contains(m) ? '' : ' · detached');
          } catch (e) { return 'error'; }
        })();
    """

    val JS_PLAY = """
        (function(){
          $JS_MEDIA_FN
          var m = __rmMedia();
          if (m && m.paused) { m.play().catch(function(){}); return; }
          var b = document.querySelector('[data-testid="control-button-playpause"]');
          if (b) b.click();
        })();
    """

    val JS_PAUSE = """
        (function(){
          $JS_MEDIA_FN
          var m = __rmMedia();
          if (m && !m.paused) m.pause();
        })();
    """

    /**
     * Presses play on a page that has not played anything yet.
     *
     * The previous version only acted `if (m && m.paused)` — that is, only when a media element
     * already existed. But a freshly loaded Spotify page has **no** `<video>`/`<audio>` at all; the
     * player creates it when playback starts. So on exactly the page this is meant for, `m` was null
     * and the button was never clicked. The track opened, sat there, and the watchdog timed out.
     *
     * Order matters: the big button on an entity page starts *that* entity, whereas the transport
     * bar's button resumes whatever the session last had.
     */
    val JS_AUTOPLAY = """
        (function(){
          try {
            $JS_MEDIA_FN
            var m = __rmMedia();
            if (m && !m.paused) return 'already playing';
            // A bare .click() is not what a tap looks like. The phone page — the one that actually
            // plays — is built for touch, and a control that waits for pointerdown/pointerup sees
            // nothing in a lone click event. Press the way a finger does, then click.
            function press(b){
              var r = b.getBoundingClientRect();
              var x = r.left + r.width / 2, y = r.top + r.height / 2;
              var opts = { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y };
              try {
                var pd = Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts);
                b.dispatchEvent(new PointerEvent('pointerdown', pd));
                b.dispatchEvent(new MouseEvent('mousedown', opts));
                b.dispatchEvent(new PointerEvent('pointerup', pd));
                b.dispatchEvent(new MouseEvent('mouseup', opts));
              } catch (e) {}
              b.click();
            }
            var sels = [
              '[data-testid="action-bar-row"] [data-testid="play-button"]',
              '[data-testid="play-button"]',
              '[data-testid="control-button-playpause"]'
            ];
            for (var i = 0; i < sels.length; i++) {
              var b = document.querySelector(sels[i]);
              if (b) { press(b); return 'clicked ' + sels[i]; }
            }
            // Spotify has renamed these test ids before. The accessible name is the more durable
            // handle, and it is localised, so match the start of it in the languages the app ships.
            var btns = document.querySelectorAll('button[aria-label]');
            for (var j = 0; j < btns.length; j++) {
              var label = (btns[j].getAttribute('aria-label') || '').toLowerCase();
              if (/^(play|reproducir|reproduzir|lire|abspielen|riprod)/.test(label) ||
                  label.indexOf('再生') === 0) {
                press(btns[j]);
                return 'clicked aria "' + label.slice(0, 24) + '"';
              }
            }
            if (m) { m.play().catch(function(){}); return 'element play()'; }
            return 'no play control on page';
          } catch (e) { return 'error: ' + ((e && e.message) || 'unknown'); }
        })();
    """

    fun pointerJs(fx: Float, fy: Float, action: String, dx: Float = 0f, dy: Float = 0f) =
        "window.__rustifyPointer&&window.__rustifyPointer($fx,$fy,'$action',$dx,$dy);"

    /**
     * A synthetic mouse for a page that was written for one.
     *
     * Spotify's web player is a desktop application: rows play on double-click, controls appear on
     * hover, and at the zoom needed to fit a 1024px layout on a phone its buttons are a few device
     * pixels across — so a finger can neither hit them nor express what they expect. The screen
     * drives a cursor over the page and calls in here to replay it as mouse events.
     *
     * Coordinates arrive as fractions of the *visual* viewport and are converted through
     * `visualViewport`, so they stay correct when the page is zoomed or panned. `elementFromPoint`
     * then resolves the target the same way a real pointer would.
     *
     * Hover is tracked so that leaving an element emits `mouseout`/`mouseleave` — React components
     * that show a control on enter would otherwise never hide it again. Note that CSS `:hover` does
     * not respond to synthetic events at all (they are untrusted); anything driven purely by CSS
     * stays hidden, which is why double-click is still the way to play a row.
     */
    const val JS_POINTER_BRIDGE = """
        (function(){
          try {
            if (window.__rustifyPointer) return;
            var hovered = null;
            function at(fx, fy){
              var vv = window.visualViewport;
              var x = (vv ? vv.offsetLeft : 0) + fx * (vv ? vv.width : window.innerWidth);
              var y = (vv ? vv.offsetTop : 0) + fy * (vv ? vv.height : window.innerHeight);
              return { x: x, y: y, el: document.elementFromPoint(x, y) };
            }
            function fire(el, type, x, y, extra){
              if (!el) return;
              var init = { bubbles: true, cancelable: true, view: window,
                           clientX: x, clientY: y, button: 0, buttons: 0 };
              if (extra) { for (var k in extra) init[k] = extra[k]; }
              el.dispatchEvent(new MouseEvent(type, init));
            }
            function scroller(el){
              var n = el;
              while (n && n !== document.body && n !== document.documentElement) {
                var s = window.getComputedStyle(n);
                if (n.scrollHeight > n.clientHeight + 1 && /(auto|scroll|overlay)/.test(s.overflowY)) return n;
                n = n.parentElement;
              }
              return null;
            }
            window.__rustifyPointer = function(fx, fy, action, dx, dy){
              try {
                var p = at(fx, fy);
                if (action === 'move') {
                  if (hovered !== p.el) {
                    if (hovered) {
                      fire(hovered, 'mouseout', p.x, p.y, { relatedTarget: p.el });
                      fire(hovered, 'mouseleave', p.x, p.y, { bubbles: false });
                    }
                    if (p.el) {
                      fire(p.el, 'mouseover', p.x, p.y, { relatedTarget: hovered });
                      fire(p.el, 'mouseenter', p.x, p.y, { bubbles: false });
                    }
                    hovered = p.el;
                  }
                  fire(p.el, 'mousemove', p.x, p.y);
                  return 'move';
                }
                if (action === 'click' || action === 'dblclick') {
                  if (hovered !== p.el) {
                    fire(p.el, 'mouseover', p.x, p.y, { relatedTarget: hovered });
                    hovered = p.el;
                  }
                  fire(p.el, 'mousemove', p.x, p.y);
                  fire(p.el, 'mousedown', p.x, p.y, { buttons: 1 });
                  fire(p.el, 'mouseup', p.x, p.y);
                  fire(p.el, 'click', p.x, p.y, { detail: 1 });
                  if (action === 'dblclick') {
                    fire(p.el, 'mousedown', p.x, p.y, { buttons: 1, detail: 2 });
                    fire(p.el, 'mouseup', p.x, p.y, { detail: 2 });
                    fire(p.el, 'click', p.x, p.y, { detail: 2 });
                    fire(p.el, 'dblclick', p.x, p.y, { detail: 2 });
                  }
                  return action;
                }
                if (action === 'scroll') {
                  var n = scroller(p.el);
                  if (n) { n.scrollBy(dx, dy); } else { window.scrollBy(dx, dy); }
                  return 'scroll';
                }
                return 'unknown';
              } catch (e) { return 'error'; }
            };
          } catch (e) {}
        })();
    """

    /**
     * Lays the page out at [width] CSS pixels and scales it so that width fills the screen.
     *
     * The explicit `initial-scale` is the part that matters. `loadWithOverviewMode` computes its
     * fit-to-screen zoom when the page loads, and the viewport meta is rewritten *after* that, so
     * the page was re-laid out wide but never re-zoomed — which is why it needed horizontal
     * scrolling. Computing the scale here re-applies it every time the width changes.
     */
    fun viewportJs(width: Int) = """
        (function(){
          try {
            var w = $width;
            var m = document.querySelector('meta[name="viewport"]');
            if (!m) {
              m = document.createElement('meta');
              m.setAttribute('name','viewport');
              (document.head || document.documentElement).appendChild(m);
            }
            var sw = window.screen.width || document.documentElement.clientWidth || w;
            var scale = Math.round((sw / w) * 1000) / 1000;
            var want = 'width=' + w + ', initial-scale=' + scale + ', user-scalable=yes';
            if (m.getAttribute('content') !== want) m.setAttribute('content', want);
          } catch (e) {}
        })();
    """

    /**
     * Plays a track row on a **two-finger tap**.
     *
     * Spotify's desktop player plays a row on double-click; a single click only selects it, and the
     * per-row play button only appears on hover, which a touchscreen never produces. So on a phone
     * tapping a song appears to do nothing at all.
     *
     * A two-finger tap is used rather than forwarding every single tap, which made ordinary
     * navigation launch songs by accident, and rather than a double tap, which the WebView already
     * owns for zoom. Two fingers down, neither moving, both released quickly: the row under the
     * first finger gets a synthetic `dblclick`.
     *
     * Guarded by a flag on `window` so the SPA re-applying it never stacks listeners, and attached to
     * `document` so it survives the SPA replacing the DOM.
     */
    const val JS_TAP_TO_PLAY = """
        (function(){
          try {
            if (window.__rustifyTwoFingerPlay) return;
            window.__rustifyTwoFingerPlay = true;
            var MOVE_SLOP = 14, MAX_MS = 600;
            var pending = null;
            document.addEventListener('touchstart', function(e){
              if (e.touches.length === 2) {
                var t = e.touches[0];
                pending = { x: t.clientX, y: t.clientY, at: Date.now(), moved: false };
              } else if (e.touches.length > 2) {
                pending = null;
              }
            }, true);
            document.addEventListener('touchmove', function(e){
              if (!pending) return;
              var t = e.touches[0];
              if (!t) return;
              if (Math.abs(t.clientX - pending.x) > MOVE_SLOP ||
                  Math.abs(t.clientY - pending.y) > MOVE_SLOP) pending.moved = true;
            }, true);
            document.addEventListener('touchend', function(e){
              if (!pending) return;
              if (e.touches.length > 0) return;            // wait for both fingers to lift
              var p = pending; pending = null;
              if (p.moved || Date.now() - p.at > MAX_MS) return;
              var el = document.elementFromPoint(p.x, p.y);
              if (!el || !el.closest) return;
              var row = el.closest('[data-testid="tracklist-row"], [data-testid="track-list-row"], [data-testid="tracklist-row-container"]');
              if (!row) return;
              row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true, cancelable: true, view: window }));
            }, true);
            document.addEventListener('touchcancel', function(){ pending = null; }, true);
          } catch (e) {}
        })();
    """

    /**
     * Prefers `navigator.mediaSession.metadata`, which the page maintains itself, over reading its
     * markup. Falls back to the media element for timing.
     */
    val JS_READ_STATE = """
        (function(){
          try {
            $JS_MEDIA_FN
            var m = __rmMedia();
            var md = (navigator.mediaSession && navigator.mediaSession.metadata) || null;
            var art = '';
            if (md && md.artwork && md.artwork.length) { art = md.artwork[md.artwork.length-1].src || ''; }
            // The first ten seconds of a song are not encrypted, so a device that is refused the licence plays them and stops.
            var refused = performance.getEntriesByType('resource').some(function(e){
              return /\/widevine-license\/.*\/license/.test(e.name) && (e.responseStatus === 401 || e.responseStatus === 403);
            });
            return JSON.stringify({
              available: !!m || !!md,
              local: !!m,
              playing: !!m && !m.paused && !m.ended,
              starved: !!m && !m.paused && !m.ended && m.readyState < 3,
              refused: refused,
              title: md ? (md.title || '') : '',
              artist: md ? (md.artist || '') : '',
              artwork: art,
              position: m ? (m.currentTime || 0) : 0,
              duration: (m && isFinite(m.duration)) ? m.duration : 0
            });
          } catch (e) { return JSON.stringify({available:false}); }
        })();
    """
}
