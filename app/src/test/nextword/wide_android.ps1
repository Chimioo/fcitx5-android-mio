param([Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,[switch]$Reuse,[switch]$ReuseNative)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$t='app/src/test/nextword'
$d='build/nextword-lab'
$u="$d/wide-ui"
$sdk="$env:LOCALAPPDATA/Android/Sdk"
$ndk="$sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin"
$obj="app/build/intermediates/cmake/debug/obj/x86_64"
$bt="$sdk/build-tools/36.0.0"
$jar="$sdk/platforms/android-36/android.jar"
$jdk='C:/Program Files/Java/jdk-21.0.12.1'
$oldJava=$env:JAVA_HOME
try {
$env:JAVA_HOME=$jdk
if((adb -s $Serial shell getprop ro.product.cpu.abi).Trim() -ne 'x86_64'){throw 'Use a disposable x86_64 emulator.'}
if(!$Reuse){
    New-Item -ItemType Directory -Force "$u/classes","$u/lib/x86_64" | Out-Null
    $flags=@('-std=c++20','-O3','-ffast-math','-DNDEBUG','-Ilib/libime/build/headers/usr/include/LibIME','-Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils','-Ilib/fcitx5/src/main/cpp/prebuilt/boost/include',"-L$obj")
    if(!$ReuseNative){
        & "$ndk/x86_64-linux-android28-clang++.cmd" @flags "$t/wide_android.cpp" -shared -fPIC -lIMECore -lFcitx5Utils -o "$u/lib/x86_64/libwidebench.so"
        & "$ndk/x86_64-linux-android28-clang++.cmd" @flags "$t/wide.cpp" -lIMECore -lFcitx5Utils -o "$d/wide-android"
    }
    foreach ($so in 'libIMECore.so','libFcitx5Utils.so','libc++_shared.so'){
        Copy-Item "$obj/$so" "$u/lib/x86_64/$so" -Force
    }
    & "$jdk/bin/javac.exe" -encoding UTF-8 --release 8 -classpath $jar -d "$u/classes" "$t/wide_ui/Bench.java"
    $classes=(Get-ChildItem "$u/classes/org/mio/wide/*.class").FullName
    & "$bt/d8.bat" --lib $jar --min-api 29 --output $u @classes
    & "$bt/aapt2.exe" link -I $jar --manifest "$t/wide_ui/AndroidManifest.xml" -o "$u/ui.apk"
    & "$jdk/bin/jar.exe" uf "$u/ui.apk" -C $u classes.dex -C $u lib
    & "$bt/zipalign.exe" -f 4 "$u/ui.apk" "$u/aligned.apk"
    & "$bt/apksigner.bat" sign --ks "$env:USERPROFILE/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out "$u/run.apk" "$u/aligned.apk"
    adb -s $Serial install -r "$u/run.apk"
    $remote='/data/local/tmp/mio-wide'
    adb -s $Serial shell mkdir -p $remote
    $files=@('tiny.f32','context.tsv','context-dev.txt','light.bin','basic.bin','linear.bin','full.bin','memory.bin','memory.tsv','wide.bin','wide-local.bin','wide-rank.bin','wide-android')
    $paths=$files | ForEach-Object {"$d/$_"}
    adb -s $Serial push @paths "$obj/libIMECore.so" "$obj/libFcitx5Utils.so" "$obj/libc++_shared.so" app/src/main/assets/usr/share/libime/zh_CN.lm "$remote/"
    adb -s $Serial shell "cd $remote && chmod 700 wide-android && tar cf - *.bin *.f32 *.tsv context-dev.txt zh_CN.lm | run-as org.mio.wide sh -c 'mkdir -p files && cd files && tar xf -'"
    adb -s $Serial shell "cd $remote && LD_LIBRARY_PATH=. ./wide-android . zh_CN.lm bench" | Tee-Object "$d/wide-latency.log"
}
adb -s $Serial shell am start -S -W -n org.mio.wide/.Bench
}finally{$env:JAVA_HOME=$oldJava}
