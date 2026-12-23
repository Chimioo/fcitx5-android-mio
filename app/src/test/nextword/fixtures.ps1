# Recreate only the offline fixtures used by prepare.py.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$folder = New-Item -ItemType Directory -Force 'build/nextword-lab'
$hf = 'https://huggingface.co/datasets/silver/lccc/resolve/main'
$datasets = @(
    ,@('home.json','https://raw.githubusercontent.com/bistu-nlp-lab/CRECIL/main/Orginal_data/My_home.json','BE144BECB53F74E8A5187FF5871C88BE6F6076AA00ADC754A5B8FC00FDDD0CBF')
    ,@('valid.gz',"$hf/lccc_base_valid.jsonl.gz",'5CC27E7AC3447C5A31386178F82FF01CAB56E27827445EF8D429809301491759')
    ,@('test.gz',"$hf/lccc_base_test.jsonl.gz",'CF8757587BDB8F360CC94FC38BAADF9E185BAD65A26155527A8430C048676016')
)
foreach ($dataset in $datasets) {
    $path = Join-Path $folder.FullName $dataset[0]
    if (-not (Test-Path -LiteralPath $path)) {
        Invoke-WebRequest -Uri $dataset[1] -OutFile $path
    }
    if ((Get-FileHash -LiteralPath $path).Hash -ne $dataset[2]) {
        throw "Unexpected dataset version at $path"
    }
}
