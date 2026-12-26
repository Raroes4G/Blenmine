# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds blendermine-blender.exe: the Blender of the existing build, plus the Minecraft platform of GHOST.
#
# Nothing is written in Code_Source_Blender nor in the existing build. Only the files of ghost\ and source\, and
# those that patches\ changes, are compiled (with the exact command lines of the build), then the program is linked
# again from the static libraries of the build.
#
#   powershell -ExecutionPolicy Bypass -File build_blender.ps1 [-CompileOnly] [-Clean] [-RuntimeOnly]
param([switch]$CompileOnly, [switch]$Clean, [switch]$RuntimeOnly)
$ErrorActionPreference = 'Stop'

$here = $PSScriptRoot
$root = Split-Path $here
$source = Join-Path $root 'Code_Source_Blender'
$build = Join-Path $root 'build_windows_x64_vc18_Release'
$work = Join-Path $here 'build'
$obj = Join-Path $work 'obj'
$runtime = Join-Path $root 'runtime'
$exe = Join-Path $runtime 'blendermine-blender.exe'

if ($Clean -and (Test-Path $work)) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force $obj, (Join-Path $work 'src'), $runtime | Out-Null

if (-not $RuntimeOnly) {
# The compiler of the existing build.
$linkExe = ((Select-String -Path (Join-Path $build 'CMakeCache.txt') -Pattern '^CMAKE_LINKER:FILEPATH=(.*)$').Matches[0].Groups[1].Value).Replace('/', '\')
$vsRoot = $linkExe.Substring(0, $linkExe.IndexOf('\VC\Tools\'))
$toolset = [regex]::Match($linkExe, 'MSVC\\([0-9.]+)\\').Groups[1].Value
$vcvars = Join-Path $vsRoot 'VC\Auxiliary\Build\vcvars64.bat'
foreach ($line in (cmd /c "`"$vcvars`" -vcvars_ver=$toolset >nul 2>&1 && set")) {
    if ($line -match '^([^=]+)=(.*)$') { Set-Item -Path "env:$($Matches[1])" -Value $Matches[2] }
}

# What is compiled: the files of Blender that a patch changes, and ours, each with the exact command line of a file
# of the existing build (the module it belongs to).
$units = @(
    @{ Module = 'intern\ghost'; Like = 'intern\ghost\intern\GHOST_ISystem.cc'; Patched = @('intern\ghost\intern\GHOST_ISystem.cc')
       Files = @(Get-ChildItem (Join-Path $here 'ghost') -Filter '*.cc' | ForEach-Object FullName) },
    @{ Module = 'source\blender\blenkernel'; Like = 'source\blender\blenkernel\intern\layer.cc'
       Patched = @('source\blender\blenkernel\intern\layer.cc'); Files = @() },
    @{ Module = 'source\blender\editors\space_view3d'; Like = 'source\blender\editors\space_view3d\space_view3d.cc'
       Patched = @('source\blender\editors\space_view3d\space_view3d.cc', 'source\blender\editors\space_view3d\view3d_draw.cc'); Files = @(Join-Path $here 'source\minecraft_view.cc') },
    @{ Module = 'source\blender\draw'; Like = 'source\blender\draw\engines\eevee\eevee_shadow.cc'
       Patched = @('source\blender\draw\engines\eevee\eevee_shadow.cc'); Files = @() },
    @{ Module = 'source\blender\draw'; Like = 'source\blender\draw\engines\overlay\overlay_instance.cc'
       Patched = @('source\blender\draw\engines\overlay\overlay_instance.cc'); Files = @() }
)

# The patched files, outside of the source tree.
$tree = Join-Path $work 'tree'
foreach ($file in ($units | ForEach-Object { $_.Patched })) {
    New-Item -ItemType Directory -Force (Split-Path (Join-Path $tree $file)) | Out-Null
    $text = [IO.File]::ReadAllText((Join-Path $source $file)).Replace("`r`n", "`n")
    [IO.File]::WriteAllText((Join-Path $tree $file), $text)
}
Push-Location $tree
& git init -q .
$applied = 0
foreach ($patch in (Get-ChildItem (Join-Path $here 'patches') -Filter '*.patch')) {
    & git apply --ignore-whitespace $patch.FullName
    $applied += $LASTEXITCODE
}
Pop-Location
if ($applied -ne 0) { throw 'The patches do not apply to this version of Blender.' }

Get-ChildItem $obj -Filter '*.obj' | Remove-Item
foreach ($unit in $units) {
    $module = Join-Path $build $unit.Module
    $like = (Join-Path $source $unit.Like).ToUpperInvariant()
    $flags = $null
    foreach ($tlog in (Get-ChildItem $module -Recurse -Filter 'CL.command.1.tlog')) {
        $lines = [IO.File]::ReadAllLines($tlog.FullName, [Text.Encoding]::Unicode)
        for ($i = 0; $i -lt $lines.Length; $i++) {
            if ($lines[$i].StartsWith('^') -and $lines[$i].EndsWith($like)) { $flags = $lines[$i + 1]; break }
        }
    }
    if (-not $flags) { throw "$($unit.Like) was not built in the existing build." }
    $flags = $flags -replace '/Fo"[^"]*"', '' -replace '/Fd"[^"]*"', '' -replace '/Zi', '' -replace ([regex]::Escape($like) + '\s*$'), ''
    $flags += " /I`"$(Join-Path $here 'ghost')`" /I`"$(Split-Path (Join-Path $source $unit.Like))`" /Fo`"$obj\\`" /MP"
    $files = @($unit.Patched | ForEach-Object { Join-Path $tree $_ }) + $unit.Files
    $response = Join-Path $work 'compile.rsp'
    [IO.File]::WriteAllText($response, $flags + ' ' + (($files | ForEach-Object { "`"$_`"" }) -join ' '), [Text.Encoding]::Unicode)

    Write-Host "Compiling $($unit.Module) ($toolset)"
    Push-Location $module
    & cl.exe "@$response"
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { throw "cl.exe failed ($code)" }
}
if ($CompileOnly) { return }

# The link of blender.exe, with our objects first: they win over the library members of the same name.
$tlog = Join-Path $build 'source\creator\blender.dir\Release\blender.tlog\link.command.1.tlog'
$lines = [IO.File]::ReadAllLines($tlog, [Text.Encoding]::Unicode)
$link = $lines[1]
$link = $link -replace '/OUT:"[^"]*"', '' -replace '/PDB:"[^"]*"', '' -replace '/PDBSTRIPPED:"[^"]*"', '' -replace '/IMPLIB:"[^"]*"', ''
$link = $link -replace '/DEBUG\b', '' -replace '/NATVIS:\S+', ''
$objects = (Get-ChildItem $obj -Filter '*.obj' | ForEach-Object { "`"$($_.FullName)`"" }) -join ' '
$rest = ($lines[2..($lines.Length - 1)] | Where-Object { $_ -match '\.(OBJ|RES)$' }) -join ' '
$response = Join-Path $work 'link.rsp'
[IO.File]::WriteAllText($response, "$objects /OUT:`"$exe`" /IMPLIB:`"$(Join-Path $work 'blendermine-blender.lib')`" $link $rest", [Text.Encoding]::Unicode)
Write-Host 'Linking blendermine-blender.exe'
Push-Location (Join-Path $build 'source\creator')
& link.exe "@$response"
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { throw "link.exe failed ($code)" }
}

# The data of Blender (scripts, Python) stay in the existing build: a junction points at them. Windows does
# not look for side-by-side assemblies through junctions, so those folders are real, with hard links inside.
$bin = Join-Path $build 'bin\Release'
foreach ($folder in (Get-ChildItem $bin -Directory)) {
    $target = Join-Path $runtime $folder.Name
    if ($folder.Name -notin 'blender.shared', 'blender.crt') {
        if (-not (Test-Path $target)) { New-Item -ItemType Junction -Path $target -Target $folder.FullName | Out-Null }
        continue
    }
    if ((Test-Path $target) -and ((Get-Item $target).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        [IO.Directory]::Delete($target) # only the junction
    }
    New-Item -ItemType Directory -Force $target | Out-Null
    foreach ($file in (Get-ChildItem $folder.FullName -File)) {
        $link = Join-Path $target $file.Name
        if (-not (Test-Path $link)) { New-Item -ItemType HardLink -Path $link -Target $file.FullName | Out-Null }
    }
}
foreach ($file in (Get-ChildItem $bin -File -Filter '*.dll')) { Copy-Item $file.FullName $runtime -Force }
Write-Host "Done: $exe"

# Where the mod, installed in any Minecraft of this user, finds this Blender.
$pointer = Join-Path $env:USERPROFILE '.blendermine'
New-Item -ItemType Directory -Force $pointer | Out-Null
[IO.File]::WriteAllText((Join-Path $pointer 'runtime.txt'), $runtime, (New-Object Text.UTF8Encoding $false))
