# Everything CI checks that does not need another machine, side by side: run it before pushing.
#
#   tools\check.ps1            all of it
#   tools\check.ps1 -Only core,gradle
#
#   core      cargo test + clippy as ci.yml runs them
#   features  the same with every feature of the other platforms (multiplatform.yml's core-features)
#   server    rustify-server's tests + clippy
#   gradle    the app's tests, the shared modules' desktop tests, the watch compiled, and the shared code for
#             iOS (src/iosCheck stands in for the cinterop, the only thing there that needs a Mac)
#             and for the browser
#   deny      cargo-deny over both crates: advisories, licences, sources
#
# What it leaves to CI: the packages of the other systems, the iOS link, and the app in a simulator.
param([string[]]$Only = @('core', 'features', 'server', 'gradle', 'deny'))
$root = Split-Path $PSScriptRoot
$logs = Join-Path $root 'build\check'
New-Item -ItemType Directory -Force $logs | Out-Null

$lanes = [ordered]@{
    core = {
        Set-Location core_engine
        cargo test --all-targets --features mock-env; if ($LASTEXITCODE) { return }
        cargo clippy --all-targets --features mock-env -- -D warnings
    }
    # Its own target directory: sharing one, cargo's lock would queue this lane behind the other.
    features = {
        Set-Location core_engine
        $env:CARGO_TARGET_DIR = 'target/check-features'
        cargo test --all-targets --features 'mock-env,engine,c-api,media-controls,secure-store'; if ($LASTEXITCODE) { return }
        cargo clippy --all-targets --features 'mock-env,desktop-audio,c-api,media-controls,secure-store,window-style,hotkeys' -- -D warnings
    }
    server = {
        Set-Location server
        cargo test; if ($LASTEXITCODE) { return }
        cargo clippy --all-targets -- -D warnings
    }
    gradle = {
        .\gradlew.bat '-Prustify.desktop=true' '-Prustify.ioscheck=true' '-Prustify.web=true' `
            '-Pkotlin.native.enableKlibsCrossCompilation=true' --no-daemon --continue `
            :app:testDebugUnitTest :wear:compileDebugKotlin :shared:desktopTest :sharedUi:desktopTest :terminalApp:jvmTest `
            :sharedUi:compileKotlinIosSimulatorArm64 :sharedUi:compileKotlinWasmJs
    }
    deny = {
        $codes = 'core_engine', 'server', 'desktopApp/login' | ForEach-Object -Parallel {
            cargo deny --manifest-path "$_/Cargo.toml" --config deny.toml check --hide-inclusion-graph | Out-Host
            $LASTEXITCODE
        }
        $global:LASTEXITCODE = [int](($codes | Measure-Object -Maximum).Maximum)
    }
}

# `pwsh -File check.ps1 -Only a,b` hands over one string, "a,b": split it, and never "pass" by running nothing.
$Only = @($Only | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
$unknown = @($Only | Where-Object { $_ -notin $lanes.Keys })
if ($unknown -or -not $Only) { throw "no such lane: $unknown (there are: $($lanes.Keys -join ', '))" }

$clock = [Diagnostics.Stopwatch]::StartNew()
$jobs = foreach ($name in $lanes.Keys | Where-Object { $_ -in $Only }) {
    Start-ThreadJob -Name $name -ArgumentList $root, $lanes[$name].ToString(), (Join-Path $logs "$name.log") {
        param($root, $body, $log)
        $t = [Diagnostics.Stopwatch]::StartNew()
        # A process each: the lanes change directory, and $LASTEXITCODE is one per session.
        pwsh -NoProfile -WorkingDirectory $root -Command "$body; exit `$LASTEXITCODE" *> $log
        [pscustomobject]@{ Code = $LASTEXITCODE; Took = $t.Elapsed }
    }
}
$failed = $false
foreach ($job in $jobs) {
    $r = Receive-Job $job -Wait
    $log = Join-Path $logs "$($job.Name).log"
    # A target this host could not build is SKIPPED in a build that says SUCCESSFUL.
    $skipped = $job.Name -eq 'gradle' -and (Select-String -Path $log -Pattern 'compileKotlin(Ios|Wasm)\S* SKIPPED' -Quiet)
    $ok = $r.Code -eq 0 -and -not $skipped
    '{0,-7} {1,-4} {2:mm\:ss}  {3}' -f $job.Name, ($ok ? 'ok' : 'FAIL'), $r.Took, $log
    if (-not $ok) { $failed = $true; Get-Content $log -Tail 40 }
}
'total {0:mm\:ss}' -f $clock.Elapsed
exit [int]$failed
