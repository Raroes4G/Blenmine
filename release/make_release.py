# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Puts in publish/ what goes online. The large files are moved there from the build, not copied.

    1 - Sources/Blenmine                the repository of the mod: its sources
    1 - Sources/Release files           to attach to its release: the complete jar
    2 - Blender/Blenmine-Blender        the repository of the modified Blender: how to install it
    2 - Blender/Release files           to attach to its release: the program, and the sources of Blender that the GPL asks for
    3 - CurseForge                      the jar without any program, and its page

After `gradlew :fabric-26.3:build :fabric-26.3:curseforgeJar`:

    build_windows_x64_vc18_Release/bin/Release/5.4/python/bin/python.exe -X utf8 release/make_release.py [--no-blender]

It stops if the name of the user folder of this computer is in anything it would publish.
"""
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VERSION = re.search(r'^mod_version=(\S+)', (ROOT / 'mod/gradle.properties').read_text('utf-8'), re.M)[1]
OUT = ROOT / 'publish'
NAME = Path.home().name
PRIVATE = re.compile(b'(?i)' + re.escape(NAME.encode()) + b'|' + re.escape(NAME.encode('utf-16-le')))
# of the project, nothing but its sources: neither what is built, nor the worlds and settings of the tests
SOURCES = ['LICENSE', '.gitignore', '.gitattributes', '*.md', 'docs/**/*', 'blender/build_blender.ps1', 'blender/addon/**/*.py', 'blender/ghost/*', 'blender/patches/*', 'blender/source/*',
           'blender/tests/**/*', 'release/*', 'release/logo/*', 'release/blender/*', 'release/.github/**/*', 'mod/gradlew', 'mod/gradlew.bat', 'mod/gradle.properties', 'mod/settings.gradle',
           'mod/gradle/**/*', 'mod/common/**/*', 'mod/*/build.gradle', 'mod/*/gradle.properties', 'mod/*/src/**/*']


def clean(name, data):
    if PRIVATE.search(data):
        sys.exit(f'{name} contains the name of the user folder of this computer: nothing is published')
    return data


def look(name, stream):
    """Looks in a jar, and in the archives it contains."""
    with zipfile.ZipFile(stream) as jar:
        for entry in jar.infolist():
            if 'client/test/' in entry.filename:
                sys.exit(f'{name} contains the tests: build it again without -PbmTest')
            data = clean(f'{name}: {entry.filename}', jar.read(entry))
            if entry.filename.endswith(('.zip', '.jar')):
                look(entry.filename, io.BytesIO(data))


def pack(target, prefix, files):
    count = 0
    with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for file, name in files:
            archive.writestr(zipfile.ZipInfo(f'{prefix}/{name}', (2026, 1, 1, 0, 0, 0)), clean(name, file.read_bytes()), zipfile.ZIP_DEFLATED)
            count += 1
    print(f'{target.name}: {count} files, {target.stat().st_size >> 20} MB')


def own():
    files = {file for pattern in SOURCES for file in ROOT.glob(pattern) if file.is_file() and '__pycache__' not in file.parts}
    files.discard(ROOT / 'release/SUPPORT_MESSAGE.md')  # a letter
    return sorted((file, file.relative_to(ROOT).as_posix().replace('release/.github/', '.github/')) for file in files)


def inside(file):
    with zipfile.ZipFile(file) as archive:
        return [(entry.filename, entry.CRC, entry.file_size) for entry in archive.infolist()]


def take(name, folder):
    """The file of the build, moved: there is only one on the disk."""
    folder.mkdir(parents=True, exist_ok=True)
    built = jars / name
    if built.exists() and (folder / name).exists() and name.startswith('blenmine-blender-') and inside(built) == inside(folder / name):
        built.unlink()  # the same Blender: the archive that is online stays the one of its checksum
    if built.exists():
        os.replace(built, folder / name)
    if not (folder / name).exists():
        sys.exit(f'{name} is not there: build it first')
    return folder / name


def text(source, target, edition):
    page = source.read_text('utf-8')
    for mark, value in (('@FILE@', edition['file']), ('@MB@', str(edition['megabytes'])), ('@PAGE@', edition['page']), ('@LINK@', edition['link'])):
        if mark in page and not value:
            sys.exit('download_page in mod/gradle.properties is empty')
        page = page.replace(mark, value)
    target.write_text(page, 'utf-8', newline='\n')


def repository(folder, files):
    """Writes the files of a repository. What is there and should not be is only named: it may be the user's."""
    folder.mkdir(parents=True, exist_ok=True)
    for file, name in files:
        (folder / name).parent.mkdir(parents=True, exist_ok=True)
        (folder / name).write_bytes(clean(name, file.read_bytes()))
    names = {name for _, name in files}
    large = [name for file, name in files if file.stat().st_size > 50 << 20]
    if large:
        sys.exit(f'too large for a repository: {large}')
    more = [f for f in (f.relative_to(folder).as_posix() for f in folder.rglob('*') if f.is_file()) if f not in names and not f.startswith('.git/')]
    print(f'{folder.name}: {len(names)} files' + (f', and {more} that this script did not write' if more else ''))


def blender():
    tree = ROOT / 'Code_Source_Blender'
    git = lambda *a: subprocess.run(['git', '--no-optional-locks', '-C', str(tree), *a], capture_output=True, check=True).stdout.decode()
    commit = git('rev-parse', 'HEAD').strip()
    if commit != '1af71923b265946ea69f15f9f71701935d40e8a3' or git('status', '--porcelain', '--untracked-files=no').strip():
        sys.exit('Code_Source_Blender is not the unchanged commit that the documents give')
    # without the data of its automatic tests (900 MB), which build nothing
    names = [n for n in git('ls-files', '-z').split('\0') if n and not n.startswith('tests/files/') and (tree / n).is_file()]
    return commit, [(tree / n, n) for n in names]


def bare(name, stream):
    """What CurseForge refuses in a mod."""
    with zipfile.ZipFile(stream) as jar:
        for entry in jar.namelist():
            data = jar.read(entry)
            if entry.lower().endswith(('.exe', '.dll', '.pyd', '.so', '.dylib', '.bat', '.cmd', '.sh', '.ps1', '.zip', '.jar')) or data[:2] == b'MZ' or data[:4] == b'PK\x03\x04' \
                    or entry.split('/')[-1].split('.')[0].split('$')[0] in ('Unpacker', 'PythonBox', 'ModExport'):
                sys.exit(f'{name} contains {entry}: CurseForge would refuse it')


jars = ROOT / 'mod/fabric-26.3/build/libs'
base = f'blenmine-fabric-26.3-{VERSION}'
sources, program_files, curseforge = OUT / '1 - Sources', OUT / '2 - Blender', OUT / '3 - CurseForge'
light = take(f'{base}-curseforge.jar', curseforge)
with zipfile.ZipFile(light) as archive:
    edition = json.loads(archive.read('blendermine/edition.json'))
jar = take(f'{base}-complete.jar', sources / 'Release files')
program = take(edition['file'], program_files / 'Release files')
with zipfile.ZipFile(jar) as archive:
    if json.loads(archive.read('blendermine/runtime/index.json'))['id'] != edition['blender']:
        sys.exit('the two jars were not made with the same Blender')
look(jar.name, jar)
look(light.name, light)
look(program.name, program)
bare(light.name, light)

repository(sources / 'Blenmine', own())
logo = ROOT / 'release/logo/logo-400.png'
repository(program_files / 'Blenmine-Blender', [(ROOT / 'LICENSE', 'LICENSE'), (ROOT / 'THIRD_PARTY.md', 'THIRD_PARTY.md'), (ROOT / 'THIRD_PARTY.fr.md', 'THIRD_PARTY.fr.md'),
                                               (logo, 'logo-400.png'), (ROOT / 'release/blender/README.md', 'README.md'), (ROOT / 'release/blender/README.fr.md', 'README.fr.md')])
for name in ('README.md', 'README.fr.md'):
    text(ROOT / 'release/blender' / name, program_files / 'Blenmine-Blender' / name, edition)
if '--no-blender' not in sys.argv:
    commit, files = blender()
    pack(program_files / 'Release files' / f'blender-{commit[:11]}-source.zip', 'Code_Source_Blender', files)
for name in ('PAGE.md', 'PAGE.fr.md'):  # the text of the release
    shutil.copy2(ROOT / 'release' / name, sources / 'Release files')
shutil.copy2(logo, curseforge)
shutil.copy2(ROOT / 'release/SUPPORT_MESSAGE.md', curseforge)
text(ROOT / 'release/CURSEFORGE.md', curseforge / 'DESCRIPTION.md', edition)

for folder in (sources / 'Release files', program_files / 'Release files', curseforge):
    sums = []
    for file in sorted(folder.iterdir()):
        if file.suffix in ('.jar', '.zip'):
            with file.open('rb') as stream:
                sums.append(f'{hashlib.file_digest(stream, "sha256").hexdigest()}  {file.name}\n')
    (folder / 'SHA256SUMS.txt').write_text(''.join(sums), 'utf-8', newline='\n')
    print(folder.relative_to(OUT).as_posix() + '\n' + ''.join(sums), end='')
print('the button of the game downloads ' + edition['link'])
