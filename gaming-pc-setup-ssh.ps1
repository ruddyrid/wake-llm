# gaming-pc-setup-ssh.ps1
#
# One-time setup for the Wake LLM app's Power Off button.
# Run as Administrator on the gaming PC (Windows 10), signed in as the user the app will use.
# Installs OpenSSH Server, starts it, opens the firewall, and installs the
# Ed25519 public key the Wake LLM app shows (Copy button on its main screen)
# into $env:USERPROFILE\.ssh\authorized_keys so the app can shut the PC down
# over SSH with key auth only. No password is set or stored anywhere.
#
# Usage:
#   Right-click -> Run with PowerShell (as Administrator), then paste the
#   public key when prompted, OR pass it on the command line:
#     .\gaming-pc-setup-ssh.ps1 -PublicKey "ssh-ed25519 AAAA... wake-llm"
#
# Safe to re-run: every step checks first and skips work already done.
#Requires -RunAsAdministrator
param(
    [Parameter(Mandatory = $false)]
    [string]$PublicKey = ""
)

$ErrorActionPreference = "Stop"
$results = @()

function Step-Result($name, $ok, $detail) {
    $status = if ($ok) { "OK  " } else { "FAIL" }
    Write-Host "[$status] $name - $detail"
    $script:results += [PSCustomObject]@{ Step = $name; OK = $ok; Detail = $detail }
}

# ---------------------------------------------------------------- key ----
if (-not $PublicKey) {
    Write-Host ""
    Write-Host "Paste the Ed25519 public key shown in the Wake LLM app"
    Write-Host "(main screen, 'SSH public key', Copy button), then press Enter."
    Write-Host "It starts with ssh-ed25519 and is one long line."
    Write-Host ""
    $PublicKey = Read-Host "Public key"
}
$PublicKey = $PublicKey.Trim()
if ($PublicKey -notmatch "^ssh-ed25519 [A-Za-z0-9+/=]+( .+)?$") {
    Step-Result "Public key" $false "does not look like an ssh-ed25519 key (expected 'ssh-ed25519 AAAA...')"
    Write-Host ""
    Write-Host "SUMMARY: setup did NOT complete - fix the key and re-run."
    exit 1
}
Step-Result "Public key" $true "ssh-ed25519 key accepted"

# ------------------------------------------------- OpenSSH Server install -
$capability = Get-WindowsCapability -Online -Name "OpenSSH.Server~~~~0.0.1.0" -ErrorAction SilentlyContinue
if ($null -eq $capability) {
    Step-Result "OpenSSH Server" $false "capability OpenSSH.Server~~~~0.0.1.0 not found (Windows 10 1809+ required)"
} elseif ($capability.State -eq "Installed") {
    Step-Result "OpenSSH Server" $true "already installed"
} else {
    try {
        Add-WindowsCapability -Online -Name "OpenSSH.Server~~~~0.0.1.0" | Out-Null
        Step-Result "OpenSSH Server" $true "installed"
    } catch {
        Step-Result "OpenSSH Server" $false $_.Exception.Message
    }
}

# ------------------------------------------------------------ sshd service -
$sshd = Get-Service -Name sshd -ErrorAction SilentlyContinue
if ($null -eq $sshd) {
    Step-Result "sshd service" $false "service 'sshd' not found after install"
} else {
    try {
        Set-Service -Name sshd -StartupType Automatic
        if ($sshd.Status -ne "Running") { Start-Service -Name sshd }
        $sshd = Get-Service -Name sshd
        Step-Result "sshd service" ($sshd.Status -eq "Running") ("startup=Automatic, status=" + $sshd.Status)
    } catch {
        Step-Result "sshd service" $false $_.Exception.Message
    }
}

# ------------------------------------------------------------ firewall rule -
$rule = Get-NetFirewallRule -Name "OpenSSH-Server-In-TCP" -ErrorAction SilentlyContinue
if ($null -ne $rule -and $rule.Enabled -eq $true) {
    Step-Result "Firewall rule" $true "OpenSSH-Server-In-TCP already enabled"
} else {
    try {
        if ($null -eq $rule) {
            New-NetFirewallRule -Name "OpenSSH-Server-In-TCP" -DisplayName "OpenSSH Server (sshd)" `
                -Enabled True -Direction Inbound -Protocol TCP -Action Allow -LocalPort 22 | Out-Null
        } else {
            Enable-NetFirewallRule -Name "OpenSSH-Server-In-TCP"
        }
        Step-Result "Firewall rule" $true "OpenSSH-Server-In-TCP enabled (TCP 22 inbound)"
    } catch {
        Step-Result "Firewall rule" $false $_.Exception.Message
    }
}

# ------------------------------------------------------------ authorized_keys -
$sshDir = "$env:USERPROFILE\.ssh"
$authKeys = Join-Path $sshDir "authorized_keys"
try {
    if (-not (Test-Path $sshDir)) {
        New-Item -ItemType Directory -Path $sshDir -Force | Out-Null
    }
    # Tighten the folder ACL: only the current user + SYSTEM + Administrators.
    $acl = Get-Acl $sshDir
    $acl.SetAccessRuleProtection($true, $false)
    @($acl.Access) | ForEach-Object { $acl.RemoveAccessRule($_) | Out-Null }
    foreach ($who in @("NT AUTHORITY\SYSTEM", "BUILTIN\Administrators", "$env:COMPUTERNAME\$env:USERNAME")) {
        $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule(
            $who, "FullControl", "ContainerInherit,ObjectInherit", "None", "Allow")))
    }
    Set-Acl -Path $sshDir -AclObject $acl

    $existing = @()
    if (Test-Path $authKeys) {
        $existing = @(Get-Content $authKeys | Where-Object { $_.Trim() -ne "" })
    }
    if ($existing -contains $PublicKey) {
        Step-Result "authorized_keys" $true "key already present (no duplicate added)"
    } else {
        $existing += $PublicKey
        $existing | Set-Content -Path $authKeys -Encoding ascii
        Step-Result "authorized_keys" $true ("key added to " + $authKeys)
    }
} catch {
    Step-Result "authorized_keys" $false $_.Exception.Message
}

# ---------------------------------------------------------------- summary -
Write-Host ""
Write-Host "================ SUMMARY ================"
$failed = @($results | Where-Object { -not $_.OK })
if ($failed.Count -eq 0) {
    Write-Host "All steps OK. Power Off from the Wake LLM app should work."
    Write-Host "Test it: in the app, tap Power Off and accept the host-key"
    Write-Host "fingerprint the first time (compare it with the one shown by:"
    Write-Host "  ssh-keygen -lf C:\ProgramData\ssh\ssh_host_ed25519_key.pub"
    Write-Host "on this PC)."
} else {
    Write-Host ("FAILED STEPS: " + ($failed.Step -join ", "))
    Write-Host "Fix the failures above and re-run this script (it is safe to re-run)."
    exit 1
}
