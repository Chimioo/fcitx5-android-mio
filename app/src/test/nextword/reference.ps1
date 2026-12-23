$ErrorActionPreference='Stop'
$b='build/learning-audit'
$d="build/nextword-lab"
$tool='C:/msys64/ucrt64/bin'
$previousPath = $env:Path
try {
$env:Path="$tool;$env:Path"
$i='lib/libime/src/main/cpp/libime/src'
$flags=@('-std=c++20','-O2','-DNDEBUG','-DKENLM_MAX_ORDER=3','-DMIO_SEMANTIC_DIM=128','-Wno-attributes',"-I$b/host-inc","-I$i","-I$i/libime/core/kenlm",'-Ilib/libime/build/headers/usr/include/LibIME','-Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils','-Ilib/fcitx5/src/main/cpp/fcitx5/src/lib','-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include',"-I$tool/../include","-I$i/libime/pinyin")
$objs=(Get-ChildItem "$b/obj-128/*.o").FullName
if (-not $objs) { throw "Build the host evaluation objects with run_learning_audit.ps1 -RerankEval -SemanticDim 128 first." }
& "$tool/g++.exe" @flags "app/src/test/nextword/reference.cpp" @objs "$b/libfcitx_utils_host.a" "$b/libkenlm_host.a" "-L$tool/../lib" -lzstd -lpsapi -o "$d/reference.exe"
if($LASTEXITCODE){throw 'compile error'}
foreach ($name in 'home','chat'){
    & "$d/reference.exe" "$d/$name.tsv" "$d/$name.ref"
    if($LASTEXITCODE){throw "replay failed $name"}
}
} finally {
    $env:Path = $previousPath
}
