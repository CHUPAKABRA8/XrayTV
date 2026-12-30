$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$LibsDir = Join-Path $Root "app\libs"
$AssetsDir = Join-Path $Root "app\src\main\assets"

New-Item -ItemType Directory -Force -Path $LibsDir, $AssetsDir | Out-Null

$Downloads = @(
    @{
        Name = "libv2ray.aar (AndroidLibXrayLite v26.12.22)"
        Url  = "https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.12.22/libv2ray.aar"
        Dest = Join-Path $LibsDir "libv2ray.aar"
        MinBytes = 10000000
    },
    @{
        Name = "geoip.dat (Loyalsoldier)"
        Url  = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat"
        Dest = Join-Path $AssetsDir "geoip.dat"
        MinBytes = 1000000
    },
    @{
        Name = "geosite.dat (v2fly compact dlc.dat)"
        Url  = "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat"
        Dest = Join-Path $AssetsDir "geosite.dat"
        MinBytes = 500000
    }
)

foreach ($item in $Downloads) {
    Write-Host "Downloading $($item.Name)..."
    $tmp = "$($item.Dest).tmp"
    Invoke-WebRequest -Uri $item.Url -OutFile $tmp -UseBasicParsing
    $size = (Get-Item $tmp).Length
    if ($size -lt $item.MinBytes) {
        Remove-Item -Force $tmp -ErrorAction SilentlyContinue
        throw "Downloaded file too small ($size bytes): $($item.Name)"
    }
    Move-Item -Force $tmp $item.Dest
    Write-Host "  OK -> $($item.Dest) ($([math]::Round($size / 1MB, 2)) MB)"
}

Write-Host "All binary dependencies are ready."
