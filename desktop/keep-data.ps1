# The first Windows version kept saves beside the program, and removing that version deletes them.
# This makes the installer move them to the data folder before it removes the older version.
param([Parameter(Mandatory)][string]$Msi)
$ErrorActionPreference = "Stop"

function Call($object, $name, $kind, [object[]]$with) {
    [System.__ComObject].InvokeMember($name, $kind, $null, $object, $with)
}
$installer = New-Object -ComObject WindowsInstaller.Installer
$db = Call $installer "OpenDatabase" "InvokeMethod" @((Resolve-Path $Msi).Path, 1)

function Run($sql) {
    $view = Call $db "OpenView" "InvokeMethod" @($sql)
    Call $view "Execute" "InvokeMethod" $null | Out-Null
    Call $view "Close" "InvokeMethod" $null | Out-Null
}
$view = Call $db "OpenView" "InvokeMethod" @("SELECT ``Action``, ``Sequence`` FROM ``InstallExecuteSequence``")
Call $view "Execute" "InvokeMethod" $null | Out-Null
$steps = @{}
while ($row = Call $view "Fetch" "InvokeMethod" $null) {
    $steps[(Call $row "StringData" "GetProperty" @(1))] = [int](Call $row "IntegerData" "GetProperty" @(2))
}
Call $view "Close" "InvokeMethod" $null | Out-Null

$remove = $steps["RemoveExistingProducts"]
if (-not $remove) { throw "This installer doesn't remove older versions" }
$free = @(($remove - 1)..1 | Where-Object { $steps.Values -notcontains $_ })[0..1]
Write-Host "Older versions are removed at $remove; saves are moved at $($free[0])"

$old = '"[LocalAppDataFolder]RomM TV"'; $new = '"[LocalAppDataFolder]RomM TV Data"'
$move = "/c md $new & cd /d $old && for %i in (saves states games retroarch covers pending.json session.json library.json) do " +
    'if exist %i if not exist "..\RomM TV Data\%i" move %i "..\RomM TV Data\%i"'
# 51 sets a property; 50 runs the program it names, 64 carries on whatever it returns
Run "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('RommFindCmd', 51, 'ROMMCMD', '[%ComSpec]')"
Run "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('RommKeepData', 114, 'ROMMCMD', '$move')"
Run "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Sequence``) VALUES ('RommFindCmd', $($free[1]))"
Run "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Sequence``) VALUES ('RommKeepData', $($free[0]))"
Call $db "Commit" "InvokeMethod" $null | Out-Null
