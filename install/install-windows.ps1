<#
.SYNOPSIS
  Installs the Lyntra 1.1 CLI, Windows File Explorer Crimson Hexagon L icons (.lyn, .lyntra),
  and VS Code / Notepad++ syntax highlighting for the current user (no admin required).
#>
$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$InstallDir = Join-Path $env:USERPROFILE ".lyntra"
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null

# 1. Install CLI JAR + wrapper + ICO
$jarSrc = Join-Path $RepoRoot "build\libs\lyntra-cli-1.1.0.jar"
if (Test-Path $jarSrc) { Copy-Item -Force $jarSrc (Join-Path $InstallDir "lyntra-cli-1.1.0.jar") }
Copy-Item -Force (Join-Path $RepoRoot "bin\lyntra.bat") (Join-Path $InstallDir "lyntra.bat")
$icoDst = Join-Path $InstallDir "lyntra-file.ico"
Copy-Item -Force (Join-Path $RepoRoot "assets\lyntra-file.ico") $icoDst

# 2. Add %USERPROFILE%\.lyntra to User PATH if missing
$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
if (-not ($userPath -split ";" | Where-Object { $_ -ieq $InstallDir })) {
    [Environment]::SetEnvironmentVariable("Path", ($userPath.TrimEnd(";") + ";" + $InstallDir), "User")
}

# 3. Register .lyn and .lyntra in Windows File Explorer (HKCU)
$codeExe = Join-Path $env:LOCALAPPDATA "Programs\Microsoft VS Code\Code.exe"
$openCmd = if (Test-Path $codeExe) { "`"$codeExe`" `"%1`"" } else { "notepad.exe `"%1`"" }

New-Item -Path "HKCU:\Software\Classes\LyntraSourceFile\DefaultIcon" -Force | Out-Null
New-Item -Path "HKCU:\Software\Classes\LyntraSourceFile\shell\open\command" -Force | Out-Null
Set-ItemProperty -Path "HKCU:\Software\Classes\LyntraSourceFile" -Name "(default)" -Value "Lyntra Source File"
Set-ItemProperty -Path "HKCU:\Software\Classes\LyntraSourceFile\DefaultIcon" -Name "(default)" -Value "`"$icoDst`",0"
Set-ItemProperty -Path "HKCU:\Software\Classes\LyntraSourceFile\shell\open" -Name "Icon" -Value "`"$icoDst`",0"
Set-ItemProperty -Path "HKCU:\Software\Classes\LyntraSourceFile\shell\open\command" -Name "(default)" -Value $openCmd

foreach ($ext in @(".lyn", ".lyntra")) {
    New-Item -Path "HKCU:\Software\Classes\$ext" -Force | Out-Null
    Set-ItemProperty -Path "HKCU:\Software\Classes\$ext" -Name "(default)" -Value "LyntraSourceFile"
    Set-ItemProperty -Path "HKCU:\Software\Classes\$ext" -Name "Content Type" -Value "text/plain"
    Set-ItemProperty -Path "HKCU:\Software\Classes\$ext" -Name "PerceivedType" -Value "text"
    foreach ($sub in @("UserChoiceLatest", "UserChoice")) {
        $uc = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\FileExts\$ext\$sub"
        if (Test-Path $uc) { Remove-Item -Path $uc -Recurse -Force -ErrorAction SilentlyContinue }
    }
}

# 4. Install VS Code extension if Microsoft VS Code is present
$codeCli = Join-Path $env:LOCALAPPDATA "Programs\Microsoft VS Code\bin\code.cmd"
$vsix = Join-Path $RepoRoot "editors\lyntra-lang-1.1.0.vsix"
if ((Test-Path $codeCli) -and (Test-Path $vsix)) {
    & $codeCli --install-extension $vsix --force
}

# 5. Install Notepad++ UDL if Notepad++ is present
$nppDir = Join-Path $env:APPDATA "Notepad++\userDefineLangs"
if (Test-Path (Split-Path $nppDir)) {
    New-Item -ItemType Directory -Force -Path $nppDir | Out-Null
    Copy-Item -Force (Join-Path $RepoRoot "editors\notepadpp\lyntra.xml") (Join-Path $nppDir "lyntra.xml")
}

Write-Host "[Lyntra] Installed successfully! Open a new terminal and run: lyntra version"
