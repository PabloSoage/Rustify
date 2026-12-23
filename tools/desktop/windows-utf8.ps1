param([Parameter(Mandatory)][string]$Launcher)
$ErrorActionPreference = 'Stop'
$file = Get-Item -LiteralPath $Launcher
$sdk = (Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows Kits\Installed Roots').KitsRoot10
if (!(Test-Path "$sdk\bin")) { $sdk = "${env:ProgramFiles(x86)}\Windows Kits\10" }
$mt = Get-ChildItem (Join-Path $sdk 'bin\*\x64\mt.exe') |
    Sort-Object { [version]$_.Directory.Parent.Name } -Descending | Select-Object -First 1
if (!$mt) { throw 'Windows SDK x64 mt.exe is required to package Rustify.' }

# Keep non-ASCII paths out of mt.exe arguments, including the build directory.
$work = New-Item -ItemType Directory -Path (Join-Path $file.DirectoryName ([guid]::NewGuid().ToString()))
Push-Location $work.FullName
try {
    Copy-Item -LiteralPath $file.FullName -Destination launcher.exe
    & $mt.FullName -nologo '-inputresource:launcher.exe;#1' -out:launcher.manifest
    if ($LASTEXITCODE) { throw 'Cannot read launcher manifest' }
    $doc = New-Object System.Xml.XmlDocument
    $doc.Load((Join-Path $work.FullName 'launcher.manifest'))
    $settings = $doc.GetElementsByTagName('windowsSettings','urn:schemas-microsoft-com:asm.v3').Item(0)
    if (!$settings) { throw 'Missing launcher windowsSettings' }
    $ns = 'http://schemas.microsoft.com/SMI/2019/WindowsSettings'
    $page = $settings.GetElementsByTagName('activeCodePage',$ns).Item(0)
    if (!$page) { $page = $settings.AppendChild($doc.CreateElement('activeCodePage',$ns)) }
    $page.InnerText = 'UTF-8'
    $doc.Save((Join-Path $work.FullName 'launcher.manifest'))
    & $mt.FullName -nologo -manifest launcher.manifest '-outputresource:launcher.exe;#1'
    if ($LASTEXITCODE) { throw 'Cannot set launcher UTF-8 code page' }
    Copy-Item launcher.exe -Destination $file.FullName -Force
} finally {
    Pop-Location
    Remove-Item -LiteralPath (Join-Path $work.FullName 'launcher.manifest'),(Join-Path $work.FullName 'launcher.exe') -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $work.FullName
}
