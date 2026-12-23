param([switch]$Fetch,[switch]$BuildData,[switch]$Train)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$t='app/src/test/nextword'
$d='build/nextword-lab'
$py="$d/venv/Scripts/python.exe"
$previousPath=$env:Path
$previousUtf=$env:PYTHONUTF8
try {
    $env:PYTHONUTF8='1'
    $env:Path="C:/msys64/ucrt64/bin;$env:Path"
    $p="$d/lccc-train.gz"
    if($Fetch -and !(Test-Path -LiteralPath $p)){
        $ProgressPreference='SilentlyContinue'
        Invoke-WebRequest -Uri 'https://huggingface.co/datasets/silver/lccc/resolve/main/lccc_base_train.jsonl.gz' -OutFile "$p.partial" -TimeoutSec 600
        if((Get-FileHash "$p.partial").Hash -ne '2162e0ed923fba62329cabf7e1493fbe59248afc94a62508e4abdea61e624627'){throw 'Unexpected corpus checksum'}
        Rename-Item -LiteralPath "$p.partial" -NewName 'lccc-train.gz'
    }
    if($BuildData){
        if((Get-FileHash $p).Hash -ne '2162e0ed923fba62329cabf7e1493fbe59248afc94a62508e4abdea61e624627'){throw 'Unexpected corpus checksum'}
        foreach($step in 'wide_prepare','wide_build'){
            & 'C:/msys64/ucrt64/bin/g++.exe' -std=c++20 -O3 "$t/$step.cpp" -lz -o "$d/$step.exe"
            & "$d/$step.exe" $d
        }
    }
    if($Train){
        & "$t/context.ps1" -Wide -Build -Mode fit
        & $py "$t/wide_train.py" $d | Tee-Object "$d/wide-train.log"
    }
    foreach($phase in 'dev','test'){
        if($Train){
            & "$t/context.ps1" -Wide -Mode "topics-$phase"
            & "$t/context.ps1" -Wide -Mode $phase
        }
        & $py "$t/wide_eval.py" $d $phase | Tee-Object "$d/wide-$phase.log"
    }
    & $py "$t/wide_novel.py" $d | Tee-Object "$d/wide-novel.log"
} finally {
    $env:Path=$previousPath
    $env:PYTHONUTF8=$previousUtf
}
