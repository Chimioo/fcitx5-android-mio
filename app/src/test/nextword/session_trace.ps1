# Run from the repository root. Only writes to build/nextword-lab.
param([string]$Toolchain = 'C:/msys64/ucrt64/bin')
$ErrorActionPreference = 'Stop'
$lab = 'build/nextword-lab'
$model = 'app/src/main/assets/usr/share/libime/mio_living.bin'
$lib = 'Mio-NextWord/prod_living_integration/lib/libime/src/main/cpp/libime/src/libime/pinyin'
$src = "$lib/pinyinliving.cpp"
$raw = "$lab/session_raw.cpp"
$text = Get-Content -LiteralPath $src -Raw -Encoding UTF8
foreach ($gate in @('pr < 0.14F || ', 'pr < 0.05F || ')) {
    if ([regex]::Matches($text, [regex]::Escape($gate)).Count -ne 1) {
        throw "Unexpected Living snapshot, check prefix filter $gate"
    }
    $text = $text.Replace($gate, '')
}
[System.IO.File]::WriteAllText((Join-Path $PWD $raw), $text)
$oldPath = $env:Path
try {
    $env:Path = "$Toolchain;$env:Path"
    foreach ($name in @('session', 'session_raw')) {
        $source = if ($name -eq 'session') { $src } else { $raw }
        $exe = "$lab/${name}_trace.exe"
        & "$Toolchain/g++.exe" -std=c++20 -O3 -march=native -DLIBIMEPINYIN_STATIC_DEFINE `
            -I $lib -I lib/libime/build/headers/usr/include/LibIME `
            "$PSScriptRoot/session_trace.cpp" $source -o $exe
        if ($LASTEXITCODE -ne 0) { throw "Compilation failed for $name" }
        if ($name -eq 'session') {
            & $exe --check-undo $model
            if ($LASTEXITCODE -ne 0) { throw 'Undo probe failed to run' }
        }
        & $exe $model "$lab/home.tsv" "$lab/$name.tsv"
        if ($LASTEXITCODE -ne 0) { throw "Replay failed for $name" }
    }
} finally {
    $env:Path = $oldPath
}
