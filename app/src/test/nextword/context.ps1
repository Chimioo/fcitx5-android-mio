param([ValidateSet("fit","dev","test","bench","links","probe","topics-dev","topics-test","check")][string]$Mode="dev",[switch]$Build,[switch]$Memory,[switch]$Wide)
$ErrorActionPreference='Stop'
$b='build/learning-audit'
$d='build/nextword-lab'
$tool='C:/msys64/ucrt64/bin'
$previousPath=$env:Path
try {
    $env:Path="$tool;$env:Path"
    if ($Build) {
        $i='lib/libime/src/main/cpp/libime/src'
        $flags=@('-std=c++20','-O3','-DNDEBUG','-DKENLM_MAX_ORDER=3','-DMIO_SEMANTIC_DIM=128','-Wno-attributes',"-I$b/host-inc","-I$i","-I$i/libime/core/kenlm",'-Ilib/libime/build/headers/usr/include/LibIME','-Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils','-Ilib/fcitx5/src/main/cpp/fcitx5/src/lib','-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include',"-I$tool/../include","-I$i/libime/pinyin")
        $objs=(Get-ChildItem "$b/obj-128/*.o").FullName
        $stem=if($Wide){'wide'}elseif($Memory){'memory'}elseif($Mode -eq 'links'){'context_links'}else{'context'}
        if($Memory -or $Wide){$flags+='-finput-charset=UTF-8'; $flags+='-fexec-charset=UTF-8'}
        if($Wide){$flags+='-ffast-math'}
        & "$tool/g++.exe" @flags "$PSScriptRoot/$stem.cpp" @objs "$b/libfcitx_utils_host.a" "$b/libkenlm_host.a" "-L$tool/../lib" -lzstd -lpsapi -o "$d/$stem.exe"
        if($LASTEXITCODE){throw 'compile error'}
    }
    if ($Wide) {
        $OutputEncoding=[Text.UTF8Encoding]::new($false)
        $input | & "$d/wide.exe" $d app/src/main/assets/usr/share/libime/zh_CN.lm $Mode
    } elseif ($Memory) {
        $OutputEncoding=[Text.UTF8Encoding]::new($false)
        $input | & "$d/memory.exe" $d app/src/main/assets/usr/share/libime/zh_CN.lm $Mode
    } elseif ($Mode -eq 'links') {
        $OutputEncoding=[Text.UTF8Encoding]::new($false)
        Get-Content "$d/tags.txt" -Encoding utf8 | & "$d/context_links.exe" app/src/main/assets/usr/share/libime/zh_CN.lm | Set-Content "$d/links.txt" -Encoding ascii
    } elseif ($Mode -eq 'probe') {
        $OutputEncoding=[Text.UTF8Encoding]::new($false)
        $input | & "$d/context.exe" $d app/src/main/assets/usr/share/libime/zh_CN.lm $Mode
    } else {
        & "$d/context.exe" $d app/src/main/assets/usr/share/libime/zh_CN.lm $Mode
    }
    if($LASTEXITCODE){throw "replay failed $Mode"}
} finally {
    $env:Path=$previousPath
}
