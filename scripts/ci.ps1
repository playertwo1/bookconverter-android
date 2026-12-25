#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Executa o CI 100% local do BookConverter Android (spotlessCheck + detekt + testes JVM + :app:lintDebug + :app:lintRelease + assembleDebug + :app:assembleRelease sem assinatura).

.DESCRIPTION
    Roda `./gradlew spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true --stacktrace` sem depender de GitHub Actions,
    chaves de provedores de IA ou keystore de release.
    Detecta automaticamente o Android SDK local quando ANDROID_HOME / ANDROID_SDK_ROOT
    e local.properties nao estao configurados.
    No Windows, quando o caminho do repositorio e muito longo (>120 caracteres) e pode
    estourar o limite MAX_PATH (260) do CMake 3.22.1, mapeia temporariamente uma letra
    de unidade via `subst` e remove o mapeamento ao finalizar.

.PARAMETER KeepProviderKeys
    Mantem OPENAI_API_KEY, ANTHROPIC_API_KEY e GEMINI_API_KEY no ambiente (por padrao sao
    removidas durante o CI local para manter ProviderSpikeTest pulado e offline).

.PARAMETER GradleArgs
    Argumentos extras encaminhados ao Gradle Wrapper (ex.: --no-daemon, --info).
#>
[CmdletBinding()]
param(
    [switch]$KeepProviderKeys,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArgs = @()
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$isWin = $IsWindows -or ($env:OS -eq 'Windows_NT')

function Resolve-AndroidSdk {
    param([string]$Root)

    if ($env:ANDROID_HOME -and (Test-Path -LiteralPath $env:ANDROID_HOME)) {
        return $env:ANDROID_HOME
    }
    if ($env:ANDROID_SDK_ROOT -and (Test-Path -LiteralPath $env:ANDROID_SDK_ROOT)) {
        return $env:ANDROID_SDK_ROOT
    }

    $localProps = Join-Path $Root 'local.properties'
    if (Test-Path -LiteralPath $localProps) {
        $sdkLine = Get-Content -LiteralPath $localProps | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($sdkLine) {
            return $null
        }
    }

    $candidates = @()
    if ($env:LOCALAPPDATA) {
        $candidates += Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    }
    if ($env:USERPROFILE) {
        $candidates += Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk'
    }
    if ($env:HOME) {
        $candidates += Join-Path $env:HOME 'Android/Sdk'
        $candidates += Join-Path $env:HOME 'Library/Android/sdk'
    }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return $candidate
        }
    }

    return $null
}

function Mount-ShortDriveIfNeeded {
    param([string]$Path)

    if (-not $isWin -or $Path.Length -le 120) {
        return $null
    }

    $usedDrives = [System.IO.DriveInfo]::GetDrives() | ForEach-Object { $_.Name.Substring(0, 1).ToUpperInvariant() }
    foreach ($letter in @('Z','Y','X','W','V','U','T','S','R','Q','P','O','N','M')) {
        if ($usedDrives -notcontains $letter) {
            $drive = "${letter}:"
            & subst $drive $Path | Out-Null
            if ($LASTEXITCODE -eq 0) {
                return $drive
            }
        }
    }

    return $null
}

$stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
$savedEnv = @{}
$tempDrive = $null
$workRoot = $repoRoot

try {
    $tempDrive = Mount-ShortDriveIfNeeded -Path $repoRoot
    if ($tempDrive) {
        $workRoot = "$tempDrive\"
    }

    $gradlew = if ($isWin) {
        Join-Path $workRoot 'gradlew.bat'
    } else {
        Join-Path $workRoot 'gradlew'
    }

    if (-not (Test-Path -LiteralPath $gradlew)) {
        Write-Error "[ci] Gradle Wrapper nao encontrado em: $gradlew"
        exit 1
    }

    Push-Location $workRoot
    try {
        Write-Host '============================================================' -ForegroundColor Cyan
        Write-Host '[ci] BookConverter Android - CI Local (spotlessCheck + detekt + test + :app:lintDebug + :app:lintRelease + assembleDebug + :app:assembleRelease)' -ForegroundColor Cyan
        Write-Host '============================================================' -ForegroundColor Cyan
        Write-Host "[ci] Repositorio: $repoRoot"
        if ($tempDrive) {
            Write-Host "[ci] Caminho curto temporario (MAX_PATH CMake): $workRoot"
        }

        $detectedSdk = Resolve-AndroidSdk -Root $workRoot
        if ($detectedSdk) {
            if (-not $env:ANDROID_HOME) {
                $savedEnv['ANDROID_HOME'] = $null
                $env:ANDROID_HOME = $detectedSdk
            }
            if (-not $env:ANDROID_SDK_ROOT) {
                $savedEnv['ANDROID_SDK_ROOT'] = $null
                $env:ANDROID_SDK_ROOT = $detectedSdk
            }
            Write-Host "[ci] Android SDK: $detectedSdk"
        } else {
            Write-Host '[ci] Android SDK: usando configuracao existente (local.properties ou ambiente)'
        }

        if (-not $KeepProviderKeys) {
            foreach ($key in @('OPENAI_API_KEY', 'ANTHROPIC_API_KEY', 'GEMINI_API_KEY')) {
                $currentValue = [Environment]::GetEnvironmentVariable($key, 'Process')
                if ($null -ne $currentValue) {
                    $savedEnv[$key] = $currentValue
                    [Environment]::SetEnvironmentVariable($key, $null, 'Process')
                }
            }
            Write-Host '[ci] Chaves de provedor: desativadas no CI local (ProviderSpikeTest sera pulado)'
        } else {
            Write-Host '[ci] Chaves de provedor: mantidas conforme -KeepProviderKeys'
        }

        foreach ($key in @('KEYSTORE_PATH', 'KEYSTORE_PASSWORD', 'KEY_ALIAS', 'KEY_PASSWORD')) {
            $currentValue = [Environment]::GetEnvironmentVariable($key, 'Process')
            if ($null -ne $currentValue) {
                $savedEnv[$key] = $currentValue
                [Environment]::SetEnvironmentVariable($key, $null, 'Process')
            }
        }

        $tasks = @('spotlessCheck', 'detekt', 'test', ':app:lintDebug', ':app:lintRelease', 'assembleDebug', ':app:assembleRelease', '-PallowUnsignedRelease=true', '--stacktrace') + $GradleArgs
        Write-Host "[ci] Executando: $gradlew $($tasks -join ' ')"
        Write-Host ''

        & $gradlew @tasks
        $exitCode = $LASTEXITCODE

        $stopwatch.Stop()
        $elapsed = $stopwatch.Elapsed.ToString('mm\:ss\.ff')

        if ($exitCode -ne 0) {
            Write-Host ''
            Write-Host "[ci] FALHOU (exit code $exitCode) em $elapsed." -ForegroundColor Red
            exit $exitCode
        }

        $debugApkPath = [System.IO.Path]::Combine($repoRoot, 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk')
        if (-not (Test-Path -LiteralPath $debugApkPath)) {
            Write-Host ''
            Write-Host "[ci] FALHOU: APK debug esperado nao foi encontrado em $debugApkPath" -ForegroundColor Red
            exit 1
        }

        $releaseApkPath = [System.IO.Path]::Combine($repoRoot, 'app', 'build', 'outputs', 'apk', 'release', 'app-release-unsigned.apk')
        if (-not (Test-Path -LiteralPath $releaseApkPath)) {
            Write-Host ''
            Write-Host "[ci] FALHOU: APK release sem assinatura esperado nao foi encontrado em $releaseApkPath" -ForegroundColor Red
            exit 1
        }

        $debugApkSizeMb = [Math]::Round((Get-Item -LiteralPath $debugApkPath).Length / 1MB, 2)
        $releaseApkSizeMb = [Math]::Round((Get-Item -LiteralPath $releaseApkPath).Length / 1MB, 2)
        Write-Host ''
        Write-Host '============================================================' -ForegroundColor Green
        Write-Host "[ci] SUCESSO em $elapsed" -ForegroundColor Green
        Write-Host "[ci] APK debug gerado: $debugApkPath ($debugApkSizeMb MB)" -ForegroundColor Green
        Write-Host "[ci] APK release (sem assinatura) gerado: $releaseApkPath ($releaseApkSizeMb MB)" -ForegroundColor Green
        Write-Host '============================================================' -ForegroundColor Green
        exit 0
    }
    finally {
        Pop-Location
    }
}
finally {
    foreach ($entry in $savedEnv.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
    }
    if ($tempDrive) {
        & subst $tempDrive /D | Out-Null
    }
}
