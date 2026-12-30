$ErrorActionPreference = 'Stop'
$package = @{
  packageName    = $env:ChocolateyPackageName
  fileType       = 'msi'
  url64bit       = '{{url windows-x86_64.msi}}'
  checksum64     = '{{sha256 windows-x86_64.msi}}'
  checksumType64 = 'sha256'
  softwareName   = 'Rustify'
  silentArgs     = '/qn /norestart'
  validExitCodes = @(0, 3010, 1641)
}
Install-ChocolateyPackage @package
