# SPDX-License-Identifier: LGPL-2.1-or-later
# Run after an Android build has generated the Fcitx and libime export headers.
param(
    [string]$Toolchain = 'C:\msys64\ucrt64\bin',
    [switch]$Benchmark,
    [switch]$SemanticTrial,
    [switch]$RerankEval,
    [switch]$ComposeReplay,
    [ValidateSet('24', '64', '128')][string]$SemanticDim = '24'
)
$ErrorActionPreference = 'Stop'
$previousPath = $env:Path
Push-Location (Join-Path $PSScriptRoot '../../../..')
try {
    $env:Path = "$Toolchain;$previousPath"
    $compiler = Join-Path $Toolchain 'g++.exe'
    $ime = 'lib/libime/src/main/cpp/libime/src'
    $utils = 'lib/fcitx5/src/main/cpp/fcitx5/src/lib/fcitx-utils'
    $sources = @(
        'app/src/test/cpp/pinyin_learning_audit.cpp'
        "$ime/libime/pinyin/pinyinhabits.cpp"
        "$ime/libime/pinyin/pinyinusertwin.cpp"
        "$ime/libime/pinyin/pinyindata.cpp"
        "$ime/libime/pinyin/pinyinencoder.cpp"
        "$ime/libime/pinyin/pinyinsyllablefst.cpp"
        "$utils/cutf8.cpp"
        "$utils/log.cpp"
    )
    $flags = @(
        '-std=c++20', '-O1', '-flto', '-Wno-attributes', '-DMIO_ENABLE_SMART_LEARNING', "-I$ime"
        '-Ilib/libime/build/headers/usr/include/LibIME'
        '-Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils'
        '-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include'
    )
    $folder = New-Item -ItemType Directory -Force -Path 'build/learning-audit'
    if ($SemanticTrial) {
        $trialSources = @('app/src/test/cpp/pinyin_semantic_trial.cpp') +
            ($sources | Where-Object { $_ -notmatch 'pinyinhabits|pinyin_learning_audit' })
        $widths = 24, 64, 128
        foreach ($width in $widths) {
            $exe = Join-Path $folder.FullName "semantic-$width.exe"
            $profile = Join-Path $folder.FullName "synthetic-$width.profile"
            & $compiler @flags -O2 "-DMIO_SEMANTIC_DIM=$width" @trialSources -o $exe
            if ($LASTEXITCODE) { throw "Failed to build $width" }
            & $exe $profile
            if ($LASTEXITCODE) { throw "Replay failed for $width" }
        }
        foreach ($width in $widths) {
            $exe = Join-Path $folder.FullName "semantic-$width.exe"
            foreach ($from in $widths) {
                if ($from -eq $width) { continue }
                Write-Host "Reading $from at $width"
                & $exe "$folder/migrated-$from-$width.profile" "$folder/synthetic-$from.profile"
                if ($LASTEXITCODE) { throw "Migration failed from $from to $width" }
            }
        }
        exit 0
    }
    $flags += "-DMIO_SEMANTIC_DIM=$SemanticDim"
    if ($RerankEval -or $ComposeReplay) {
        $ar = Join-Path $Toolchain 'ar.exe'
        $objDir = New-Item -ItemType Directory -Force -Path (Join-Path $folder.FullName "obj-$SemanticDim")
        $hostInc = New-Item -ItemType Directory -Force -Path (Join-Path $folder.FullName 'host-inc')
        $cfgPath = Join-Path $hostInc.FullName 'config.h'
        @'
#pragma once
#define LIBIME_INSTALL_PKGDATADIR "/usr/share/libime"
#define LIBIME_INSTALL_LIBDATADIR "/usr/lib/libime"
#define FCITX_INSTALL_PREFIX "/usr"
#define FCITX_INSTALL_SYSCONFDIR "/etc"
#define FCITX_INSTALL_LIBDIR "/usr/lib"
#define FCITX_INSTALL_LIBDATADIR "/usr/lib"
#define FCITX_INSTALL_LIBEXECDIR "/usr/libexec"
#define FCITX_INSTALL_DATADIR "/usr/share"
#define FCITX_INSTALL_PKGDATADIR "/usr/share/fcitx5"
#define FCITX_INSTALL_BINDIR "/usr/bin"
#define FCITX_INSTALL_LOCALEDIR "/usr/share/locale"
#define FCITX_INSTALL_ADDONDIR "/usr/lib/fcitx5"
#define FCITX_LIBRARY_SUFFIX ".dll"
#define FCITX_VERSION_STRING "5.1.22"
'@ | Set-Content -Path $cfgPath -Encoding ASCII

        $kenlmDir = "$ime/libime/core/kenlm"
        $kenlmLib = Join-Path $folder.FullName 'libkenlm_host.a'
        if (-not (Test-Path $kenlmLib)) {
            $kenlmObjDir = New-Item -ItemType Directory -Force -Path (Join-Path $folder.FullName 'obj')
            $kenlmSrcs = @(
                Get-ChildItem "$kenlmDir/lm/*.cc"
                Get-ChildItem "$kenlmDir/util/*.cc"
                Get-ChildItem "$kenlmDir/util/double-conversion/*.cc"
            ) | Where-Object { $_.Name -notmatch 'test\.cc$|main\.cc$' }
            $kenlmObjs = @()
            foreach ($s in $kenlmSrcs) {
                $obj = Join-Path $kenlmObjDir.FullName ($s.BaseName + '_' + $s.Directory.Name + '.o')
                if (-not (Test-Path $obj)) {
                    & $compiler -std=c++17 -O2 -DNDEBUG -DKENLM_MAX_ORDER=3 -Wno-attributes `
                        "-I$kenlmDir" '-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include' `
                        -c $s.FullName -o $obj
                    if ($LASTEXITCODE -ne 0) { throw "Failed to compile $($s.Name)" }
                }
                $kenlmObjs += $obj
            }
            & $ar rcs $kenlmLib @kenlmObjs
            if ($LASTEXITCODE -ne 0) { throw 'Failed to archive libkenlm_host.a' }
        }

        $evalFlags = @(
            '-std=c++20', '-O2', '-DNDEBUG', '-DKENLM_MAX_ORDER=3', '-DMIO_ENABLE_SMART_LEARNING', "-DMIO_SEMANTIC_DIM=$SemanticDim",
            '-Wno-attributes', "-I$($hostInc.FullName)", "-I$ime", "-I$kenlmDir",
            '-Ilib/libime/build/headers/usr/include/LibIME',
            '-Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils',
            '-Ilib/fcitx5/src/main/cpp/fcitx5/src/lib',
            '-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include',
            "-I$Toolchain/../include"
        )
        $utilLib = Join-Path $folder.FullName 'libfcitx_utils_host.a'
        if (-not (Test-Path $utilLib)) {
            $utilObjDir = New-Item -ItemType Directory -Force -Path (Join-Path $folder.FullName 'obj-utils')
            $utilSrcs = @(
                'connectableobject.cpp', 'cutf8.cpp', 'element.cpp', 'fs.cpp',
                'inputbuffer.cpp', 'log.cpp', 'misc.cpp', 'stringutils.cpp', 'unixfd.cpp', 'utf8.cpp'
            ) | ForEach-Object { "$utils/$_" }
            $utilObjs = @()
            foreach ($s in $utilSrcs) {
                $obj = Join-Path $utilObjDir.FullName (([System.IO.Path]::GetFileNameWithoutExtension($s)) + '.o')
                if (-not (Test-Path $obj)) {
                    & $compiler @evalFlags -c $s -o $obj
                    if ($LASTEXITCODE -ne 0) { throw "Failed to compile $s" }
                }
                $utilObjs += $obj
            }
            & $ar rcs $utilLib @utilObjs
            if ($LASTEXITCODE -ne 0) { throw 'Failed to archive libfcitx_utils_host.a' }
        }

        $coreSrcs = @(
            'datrie.cpp', 'dictionary.cpp', 'decoder.cpp', 'languagemodel.cpp',
            'inputbuffer.cpp', 'lattice.cpp', 'userlanguagemodel.cpp', 'historybigram.cpp',
            'segmentgraph.cpp', 'utils.cpp', 'prediction.cpp', 'triedictionary.cpp'
        ) | ForEach-Object { "$ime/libime/core/$_" }
        $pySrcs = @(
            'pinyincontext.cpp', 'pinyindata.cpp', 'pinyindecoder.cpp', 'pinyindictionary.cpp',
            'pinyinencoder.cpp', 'pinyinime.cpp', 'pinyinmatchstate.cpp', 'shuangpinprofile.cpp',
            'pinyinprediction.cpp', 'pinyincorrectionprofile.cpp', 'pinyinpersonalprofile.cpp',
            'pinyinhabits.cpp', 'pinyinliving.cpp', 'pinyinusertwin.cpp', 'pinyinsyllablefst.cpp'
        ) | ForEach-Object { "$ime/libime/pinyin/$_" }

        # Compile libime sources incrementally (rebuild any .cpp whose timestamp or any header is newer).
        $latestHeader = (Get-ChildItem -Recurse "$ime/libime" -Include *.h | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime
        $imeObjs = @()
        foreach ($s in ($coreSrcs + $pySrcs)) {
            $tag = ([System.IO.Path]::GetFileName([System.IO.Path]::GetDirectoryName($s))) + '_' + ([System.IO.Path]::GetFileNameWithoutExtension($s))
            $obj = Join-Path $objDir.FullName "$tag.o"
            $srcTime = (Get-Item $s).LastWriteTime
            $needBuild = (-not (Test-Path $obj)) -or ((Get-Item $obj).LastWriteTime -lt $srcTime) -or ((Get-Item $obj).LastWriteTime -lt $latestHeader)
            if ($needBuild) {
                & $compiler @evalFlags -c $s -o $obj
                if ($LASTEXITCODE -ne 0) { throw "Failed to compile $s" }
            }
            $imeObjs += $obj
        }

        if ($ComposeReplay) {
            $evalExe = Join-Path $folder.FullName "compose-$SemanticDim.exe"
            & $compiler @evalFlags 'app/src/test/cpp/living_compose_eval.cpp' @imeObjs $utilLib $kenlmLib "-L$Toolchain/../lib" -lzstd -lpsapi -o $evalExe
            if ($LASTEXITCODE) { throw 'Failed to build compose replay' }
            $intent = Join-Path $folder.FullName "intent-$SemanticDim.exe"
            & $compiler @evalFlags 'app/src/test/cpp/living_intent_eval.cpp' "$objDir/pinyin_pinyinliving.o" -o $intent
            if ($LASTEXITCODE) { throw 'Failed to build next-token replay' }
            $continuation = Join-Path $folder.FullName "continuation-$SemanticDim.exe"
            & $compiler @evalFlags 'app/src/test/cpp/living_continuation_eval.cpp' @imeObjs $utilLib $kenlmLib "-L$Toolchain/../lib" -lzstd -lpsapi -o $continuation
            if ($LASTEXITCODE) { throw 'Failed to build continuation replay' }
            $novel = Join-Path $folder.FullName "novel-$SemanticDim.exe"
            & $compiler @evalFlags 'app/src/test/cpp/living_novel_eval.cpp' "$objDir/pinyin_pinyinliving.o" -o $novel
            if ($LASTEXITCODE) { throw 'Failed to build Living replay' }
            $unit = Join-Path $folder.FullName "living-test-$SemanticDim.exe"
            & $compiler @evalFlags -UNDEBUG 'app/src/test/nextword/living/test_prod_living.cpp' `
                "$objDir/pinyin_pinyinliving.o" -o $unit
            if ($LASTEXITCODE) { throw 'Failed to build Living regressions' }
            & $unit
            if ($LASTEXITCODE) { throw 'Living regression failed' }
            $scopeTest = Join-Path $folder.FullName "living-scope-$SemanticDim.exe"
            $addon = 'lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons/im/pinyin'
            & $compiler @evalFlags "-I$addon" 'app/src/test/cpp/living_scope_test.cpp' @imeObjs $utilLib $kenlmLib "-L$Toolchain/../lib" -lzstd -lpsapi -o $scopeTest
            if ($LASTEXITCODE) { throw 'Failed to build Living scope test' }
            & $scopeTest
            if ($LASTEXITCODE) { throw 'Living scope regression failed' }
            $upgradeTest = Join-Path $folder.FullName "prediction-upgrade-$SemanticDim.exe"
            & $compiler @evalFlags -UNDEBUG "-I$addon" 'app/src/test/cpp/pinyin_prediction_upgrade_test.cpp' @imeObjs $utilLib $kenlmLib "-L$Toolchain/../lib" -lzstd -lpsapi -o $upgradeTest
            if ($LASTEXITCODE) { throw 'Failed to build prediction upgrade test' }
            & $upgradeTest
            if ($LASTEXITCODE) { throw 'Prediction upgrade regression failed' }
            $probe = Join-Path $folder.FullName "living-context-$SemanticDim.exe"
            & $compiler @evalFlags 'app/src/test/cpp/living_long_context.cpp' "$objDir/pinyin_pinyinliving.o" -o $probe
            if ($LASTEXITCODE) { throw 'Failed to build Living context probe' }
            Write-Host "Run $evalExe home.tsv dev|test off|on|peer output.tsv"
            Write-Host "Run $intent home.tsv dev|test output.tsv [short]"
            Write-Host "Run $continuation home.tsv dev|test output.tsv [--zero|--split]"
            Write-Host "Run $novel home.tsv dev|test output.tsv [--frozen]"
            exit 0
        }
        $evalExe = Join-Path $folder.FullName "rerank-eval-$SemanticDim.exe"
        & $compiler @evalFlags 'app/src/test/cpp/pinyin_rerank_eval.cpp' @imeObjs $utilLib $kenlmLib "-L$Toolchain/../lib" -lzstd -lpsapi -o $evalExe
        if ($LASTEXITCODE -ne 0) { throw 'Failed to build rerank eval' }
        & $evalExe
        exit $LASTEXITCODE
    }
    if ($Benchmark) {
        $bench = Join-Path $folder.FullName 'learning-bench.exe'
        & $compiler @flags -O2 -fno-lto 'app/src/test/cpp/pinyin_learning_bench.cpp' `
            "$ime/libime/pinyin/pinyinhabits.cpp" "$utils/cutf8.cpp" -o $bench
        if ($LASTEXITCODE -ne 0) { throw 'Failed to build the learning benchmark' }
        & $bench
        exit $LASTEXITCODE
    }
    $binary = Join-Path $folder.FullName 'learning-audit.exe'
    & $compiler @flags @sources -o $binary
    if ($LASTEXITCODE -ne 0) { throw 'Failed to build the learning audit' }
    & $binary
    exit $LASTEXITCODE
} finally {
    $env:Path = $previousPath
    Pop-Location
}
