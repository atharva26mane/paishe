# Paishe: make YOUR fixed signing key, once, on a Windows laptop (PowerShell).
# Needs: Java (keytool on PATH) and GitHub CLI (gh), logged in: gh auth login
# Run:   powershell -ExecutionPolicy Bypass -File scripts\setup-signing-key.ps1
$ErrorActionPreference = "Stop"
$Repo = "atharva26mane/paishe"
$Out = Join-Path $HOME "paishe-signing-key"
New-Item -ItemType Directory -Force $Out | Out-Null
Set-Location $Out
if (Test-Path "paishe-release.jks") { throw "A key already exists in $Out. Never make a second one." }

function Read-Plain($prompt) {
  $s = Read-Host $prompt -AsSecureString
  [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))
}
$Pass = Read-Plain "Choose a password for the key (12+ characters, write it down)"
$Pass2 = Read-Plain "Type it again"
if ($Pass -ne $Pass2) { throw "Passwords don't match." }
if ($Pass.Length -lt 12) { throw "Use at least 12 characters." }

keytool -genkeypair -keystore paishe-release.jks -storetype PKCS12 -alias paishe `
  -keyalg RSA -keysize 4096 -validity 36500 `
  -storepass $Pass -keypass $Pass -dname "CN=Paishe, O=Personal, C=IN"

$B64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Join-Path $Out "paishe-release.jks")))
gh secret set PAISHE_KEYSTORE_BASE64 -R $Repo --body $B64
gh secret set PAISHE_KEYSTORE_PASSWORD -R $Repo --body $Pass
gh secret set PAISHE_KEY_PASSWORD -R $Repo --body $Pass
gh secret set PAISHE_KEY_ALIAS -R $Repo --body "paishe"

Write-Host ""
Write-Host "Done. Your key: $Out\paishe-release.jks (alias: paishe)."
Write-Host "Back up that file + your password somewhere safe."
Write-Host "Fingerprint (public, fine to share):"
keytool -list -v -keystore paishe-release.jks -storepass $Pass -alias paishe | Select-String "SHA256:"
