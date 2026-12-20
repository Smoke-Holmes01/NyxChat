"""Archive complete upstream inputs next to a terminal build. Run build_terminal.py first."""
from pathlib import Path
import zipfile, re, hashlib, tarfile, urllib.request

root = Path(__file__).resolve().parents[1]
work = root/'build/term'
commits = ('1fe9ee6d2144c377da1028757fafc44e4746bff5','8c52e01869b07e2731a88b5744d52829974d0fe9')
def need(url, name):
    dest = work/name
    if not dest.exists():
        with urllib.request.urlopen(url, timeout=120) as resp:
            dest.write_bytes(resp.read())
    return dest

source = need('https://busybox.net/downloads/busybox-1.37.0.tar.bz2', 'busybox-1.37.0.tar.bz2')
out = root/'dist/NyxChat-Terminal-0.8.22-sources.zip'
out.parent.mkdir(exist_ok=True)
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as archive:
    for name in ('pinned.tar.gz','talloc.tar.gz','aarch64.apk','x86_64.apk','busybox9.deb',source.name):
        archive.write(work/name,'build/term/'+name)
    for folder, name, expected in [
        ('b/busybox', 'busybox_1.37.0-6.debian.tar.xz', '10b2cd64b41c26ae134e1cd6135b68575bbe79356c20985f35e32f32a1746c34'),
        ('g/glibc', 'glibc_2.41.orig.tar.xz', 'f24aa441021121a79266f0d75242706cab8843a47901fefe74527491807f1998'),
        ('g/glibc', 'glibc_2.41-12+deb13u4.debian.tar.xz', 'dda4153511bfd543502d18e5bc9323110996fe9c531f14ae3fad6eb17f027c7d')
    ]:
        path = need(f'https://deb.debian.org/debian/pool/main/{folder}/{name}', name)
        if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError(name)
        archive.write(path, 'build/term/'+name)
    for commit in commits:
        recipe = need('https://codeload.github.com/alpinelinux/aports/tar.gz/'+commit,commit+'.tar.gz')
        prefix = 'aports-'+commit+'/main/busybox/'
        with tarfile.open(recipe) as tar:
            tree = {m.name[len(prefix):]:tar.extractfile(m).read() for m in tar
                    if m.name.startswith(prefix) and m.isfile() and '..' not in m.name.split('/')}
            sums = re.findall(r'^([a-f0-9]{128})  (.+)$', tree['APKBUILD'].decode(), re.M)
            if not sums: raise ValueError('Missing hashes')
            for sha, name in sums:
                data = source.read_bytes() if name == source.name else tree[name]
                if hashlib.sha512(data).hexdigest() != sha:
                    raise ValueError(name)
            print(commit, len(sums), 'verified inputs')
            for name, data in tree.items():
                archive.writestr(prefix+name, data)
    for item in ['tools/build_terminal.py','tools/busybox_pages.py','tools/check_pages.py','tools/terminal_sources.py','terminal/build.gradle.kts','gradle.properties',
                 'gradlew', 'gradlew.bat','gradle/wrapper/gradle-wrapper.jar','gradle/wrapper/gradle-wrapper.properties']:
        archive.write(root/item,item)
    archive.writestr('settings.gradle.kts',(root/'settings.gradle.kts').read_text(encoding='utf-8-sig').replace('":app", ', ''))
    archive.write(root/'build.gradle.kts','build.gradle.kts')
    for file in (root/'terminal/src').rglob('*'):
        if file.is_file() and 'jniLibs' not in file.parts and file.name not in ['aarch64','x86_64','x86_64-4k']:
            archive.write(file, file.relative_to(root).as_posix())
    archive.writestr('README.txt','''NyxChat Terminal 0.8.22 - Android SDK 37.2, NDK 28.2.13676358, JDK 17, Python 3.13
Set ANDROID_HOME and run python tools/build_terminal.py then gradlew :terminal:assembleDebug.
The pinned Termux PRoot tarball and talloc sources are in build/term. The script generates
build configuration headers and links PRoot with talloc. It extracts ARM64 BusyBox
from Alpine 3.23 aarch64 r31 (8c52e018) and the 4 KiB x86_64 guest from r33
(1fe9ee6d). To rebuild the Alpine package, use the included
main/busybox recipe with Alpine abuild and busybox-1.37.0.tar.bz2 in the sources directory.
For 16 KiB x86_64, busybox9.deb is Debian busybox-static 1:1.37.0-6+b9, linked with glibc
2.41-12+deb13u4. The original BusyBox tarball is shared. For each Debian package,
unpack the upstream tarball, extract its matching debian.tar.xz at the source root
and use dpkg-buildpackage -b -us -uc in a Debian 13 amd64 build environment with
the declared dependencies. tools/busybox_pages.py adapts the verified Debian ELF
layout to 16 KiB pages. Review segment boundaries and refresh the two checksums if
relinking against another libc or rebuilding with different flags.
The host and terminal APKs need matching
signing certificates. This source archive contains no signing keys.
See terminal/src/main/assets/linux for third-party licenses.
''')
print(out, out.stat().st_size)
