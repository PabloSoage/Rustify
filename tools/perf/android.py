"""Times the phone app on a device or emulator, on the `benchmark` build (its own id, so an installed
Rustify is never touched):

    ./gradlew :app:assembleBenchmark
    adb install app/build/outputs/apk/benchmark/app-<abi>-benchmark.apk
    python tools/perf/android.py <serial> start      # cold starts and memory
    python tools/perf/android.py <serial> screens    # frames of Home, Search and the library
    python tools/perf/android.py <serial> scan       # local music: add a folder in Settings first
    python tools/perf/android.py <serial> memory 20  # peak while you do something else

The app must be in English. For the processor: `simpleperf record --app com.varuna.rustify.bench`; the
benchmark build lets the shell read it (app/src/benchmark/AndroidManifest.xml).
"""
import re
import statistics
import subprocess
import sys
import time

APP = "com.varuna.rustify.bench"
SERIAL, WHAT = sys.argv[1:3]


def sh(command):
    return subprocess.run(["adb", "-s", SERIAL, "shell", command], capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def nodes():
    """What is on screen: text -> centre."""
    for _ in range(4):
        sh("rm -f /sdcard/w.xml; uiautomator dump /sdcard/w.xml")
        xml = sh("cat /sdcard/w.xml")
        if "<node" in xml:
            break
        time.sleep(1)
    found = {}
    for node in re.findall(r"<node [^>]*>", xml):
        of = lambda key: (re.search(rf' {key}="([^"]*)"', node) or ["", ""])[1]
        box = list(map(int, re.findall(r"\d+", of("bounds"))))
        if text := of("text") or of("content-desc"):
            found.setdefault(text, ((box[0] + box[2]) // 2, (box[1] + box[3]) // 2))
    sh("rm -f /sdcard/w.xml")
    return found


def tap(pattern):
    for _ in range(6):
        for text, (x, y) in nodes().items():
            if re.search(pattern, text):
                sh(f"input tap {x} {y}")
                time.sleep(1.2)
                return
        time.sleep(0.5)
    sys.exit(f"nothing on screen matches {pattern}")


def start():
    sh(f"am force-stop {APP}")
    time.sleep(1)
    return int(re.search(r"TotalTime: (\d+)", sh(f"am start -W -n {APP}/com.varuna.rustify.MainActivity"))[1])


def memory():
    info = sh(f"dumpsys meminfo {APP}")
    return tuple(int((re.search(rf"{k}:\s+(\d+)", info) or [0, 0])[1]) // 1024 for k in ("TOTAL PSS", "Java Heap", "Native Heap"))


def frames(name, act, scroll):
    sh(f"dumpsys gfxinfo {APP} reset")
    act()
    time.sleep(1.5)
    for a, b in ((1900, 500),) * 6 + ((600, 1900),) * 3 if scroll else ():
        sh(f"input swipe 540 {a} 540 {b} 120")
        time.sleep(0.25)
    info = sh(f"dumpsys gfxinfo {APP}")
    of = lambda key: (re.search(rf"{key}: (.*)", info) or ["", "?"])[1]
    print(f"{name:8} janky {of('Janky frames')}  p50 {of('50th percentile')}  p90 {of('90th percentile')}  {memory()[0]} MB")


if WHAT == "start":
    times = []
    for _ in range(7):
        times.append(start())
        time.sleep(3)
    time.sleep(5)
    print(f"cold start {statistics.median(times)} ms {sorted(times)}; PSS, Java, native: {memory()} MB")
elif WHAT == "screens":
    start()
    time.sleep(4)
    frames("home", lambda: None, True)
    frames("search", lambda: tap("^Search$"), False)
    frames("library", lambda: tap("^Library$"), True)
elif WHAT == "scan":
    start()
    time.sleep(4)
    for step in ("^Open menu", "^Settings$", "^Audio"):
        tap(step)
    chips = nodes()
    for _ in range(5):
        if "," in chips and "Off" in chips:
            break
        sh("input swipe 540 1700 540 900 400")
        time.sleep(1.5)
        chips = nodes()
    done = lambda: re.findall(r"(\d+) local tracks read in (\d+) ms", sh("logcat -d -s LocalMusic"))
    sh("logcat -c")
    # A separator reads every file again; a minimum length only looks for changes. Each is put back.
    for chip, what in ((",", "read all"), ("10 s", "unchanged"), ("30 s", "unchanged"), ("Off", "unchanged"), (",", "read all")):
        before = len(done())
        sh("input tap %d %d" % chips[chip])
        while len(done()) <= before:
            time.sleep(0.4)
        print(what, "%s songs in %s ms" % done()[-1], flush=True)
        time.sleep(1)
elif WHAT == "memory":
    end, peak = time.time() + float(sys.argv[3]), (0, 0, 0)
    while time.time() < end:
        peak = max(peak, memory())
    print(f"peak PSS, Java, native: {peak} MB")
