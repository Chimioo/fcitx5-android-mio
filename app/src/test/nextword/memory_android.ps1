param([Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$t='app/src/test/nextword'
$d='build/nextword-lab'
$ndk="$env:LOCALAPPDATA/Android/Sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin"
$obj="app/build/intermediates/cmake/debug/obj/x86_64"
& "$ndk/x86_64-linux-android28-clang++.cmd" -std=c++20 -O3 -ffast-math -DNDEBUG -Ilib/libime/build/headers/usr/include/LibIME -Ilib/fcitx5/build/headers/usr/include/Fcitx5/Utils -Ilib/fcitx5/src/main/cpp/prebuilt/boost/include "$t/memory.cpp" "-L$obj" -lIMECore -lFcitx5Utils -o "$d/memory-android"
if($LASTEXITCODE){throw 'NDK build failed'}
$remote="/data/local/tmp/mio-memory"
adb -s $Serial shell mkdir -p $remote
adb -s $Serial push "$d/memory-android" "$d/memory.bin" "$d/memory.tsv" "$d/tiny.f32" "$d/context.tsv" "$d/context-dev.txt" "$d/light.bin" "$d/basic.bin" "$d/linear.bin" "$d/full.bin" "$obj/libIMECore.so" "$obj/libFcitx5Utils.so" "$obj/libc++_shared.so" app/src/main/assets/usr/share/libime/zh_CN.lm "$remote/"
adb -s $Serial shell chmod 700 "$remote/memory-android"
adb -s $Serial shell getprop ro.build.version.release
adb -s $Serial shell "cd $remote && LD_LIBRARY_PATH=. ./memory-android . zh_CN.lm bench" | Tee-Object "$d/memory-latency.txt"
adb -s $Serial shell "cd $remote && LD_LIBRARY_PATH=. ./memory-android . zh_CN.lm bench" | Tee-Object "$d/memory-latency2.txt"
adb -s $Serial shell "cd $remote && LD_LIBRARY_PATH=. ./memory-android . zh_CN.lm dev"
adb -s $Serial pull "$remote/memory-dev.txt" "$d/android-memory-dev.txt"
