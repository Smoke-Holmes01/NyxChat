"""Build the terminal's two offline ABIs using NDK r28c, without executing upstream build scripts."""
import concurrent.futures, hashlib, io, os, re, subprocess, tarfile, urllib.request
from pathlib import Path
from busybox_pages import page_aligned_guest

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / 'build/term'
NDK = Path(os.environ['ANDROID_HOME']) / 'ndk/28.2.13676358/toolchains/llvm/prebuilt'
BIN = next(NDK.glob('*/bin'))
EXE = '.exe' if os.name == 'nt' else ''
CC = str(BIN / ('clang' + EXE))
SRC = WORK / 'proot-master/src'
TALLOC = WORK / 'talloc-2.4.3'
WORK.mkdir(exist_ok=True, parents=True)
COMMIT = '313522956f1b189a231ae26e06b345c323eb8f44'

def verified(name, url, digest):
    target = WORK / name
    if not target.exists():
        with urllib.request.urlopen(url, timeout=90) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError('Checksum mismatch: '+name)
        target.write_bytes(data)
    if hashlib.sha256(target.read_bytes()).hexdigest() != digest:
        raise ValueError('Checksum mismatch: '+name)
    return target

def package(name, url, digest):
    return tarfile.open(verified(name, url, digest), 'r:gz', ignore_zeros=True)

with package('pinned.tar.gz','https://codeload.github.com/termux/proot/tar.gz/'+COMMIT,
             '06910966d9435c7ca8b4e12d17f7064adedb8128f693249a3e5cf83d7f28f130') as tar:
    for m in tar:
        if m.isfile() and m.name.startswith('proot-'+COMMIT+'/src/'):
            dest = SRC / m.name.split('/', 2)[2]
            if not dest.resolve().is_relative_to(SRC.resolve()):
                raise ValueError(m.name)
            dest.parent.mkdir(parents=True,exist_ok=True)
            dest.write_bytes(tar.extractfile(m).read())
with package('talloc.tar.gz','https://www.samba.org/ftp/talloc/talloc-2.4.3.tar.gz',
             'dc46c40b9f46bb34dd97fe41f548b0e8b247b77a918576733c528e83abd854dd') as tar:
    TALLOC.mkdir(exist_ok=True)
    for filename in ('talloc.c','talloc.h'):
        (TALLOC/filename).write_bytes(tar.extractfile(TALLOC.name+'/'+filename).read())

with package('aarch64.apk',
             'https://dl-cdn.alpinelinux.org/alpine/v3.23/main/aarch64/busybox-static-1.37.0-r31.apk',
             'b947f70c16c0d8da399b353920749289aa4ecaa565aa40c87109d053d9320188') as tar:
    (ROOT/'terminal/src/main/assets/linux/aarch64').write_bytes(tar.extractfile('bin/busybox.static').read())

with package('x86_64.apk',
             'https://dl-cdn.alpinelinux.org/alpine/v3.23/main/x86_64/busybox-static-1.37.0-r33.apk',
             'f853c33a50f117a2f60ea40eb5cb3c9b55b2e85e2cb415202deeec953bd26be2') as tar:
    (ROOT/'terminal/src/main/assets/linux/x86_64-4k').write_bytes(tar.extractfile('bin/busybox.static').read())

deb = verified('busybox9.deb',
               'https://deb.debian.org/debian/pool/main/b/busybox/busybox-static_1.37.0-6+b9_amd64.deb',
               '598a3fd92bdafc34cd81196b2952ad36e910e47a4ecf162f8ce5e8e262598e53').read_bytes()
# The checksum above pins this ar archive, whose last member is data.tar.xz.
with tarfile.open(fileobj=io.BytesIO(deb[deb.index(b'data.tar.xz') + 60:]), mode='r:xz') as tar:
    assets = ROOT/'terminal/src/main/assets/linux'
    (assets/'x86_64').write_bytes(page_aligned_guest(tar.extractfile('./usr/bin/busybox').read()))
    (assets/'busybox-debian-copyright.txt').write_bytes(
        tar.extractfile('./usr/share/doc/busybox-static/copyright').read())

FLAGS = ['-O2', '-ffile-prefix-map='+str(ROOT)+'=.', '-D_GNU_SOURCE', '-D_FILE_OFFSET_BITS=64', '-fPIE', '-I'+str(SRC), '-I'+str(TALLOC),
         '-DPROOT_UNBUNDLE_LOADER="/lib"', '-Wno-unused-command-line-argument', '-Wno-deprecated-declarations']
LINK = ['-Wl,-z,max-page-size=16384,-z,noexecstack,--build-id=none']
PROOT = re.findall(r'([\w/-]+)\.o', (SRC/'GNUmakefile').read_text().split('OBJECTS +=',1)[1].split('define define_from_arch')[0])
(TALLOC/'replace.h').write_text("""#pragma once
#include <stdio.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <errno.h>
#include <unistd.h>
#include <stdarg.h>
#include <assert.h>
#define HAVE_INTPTR_T 1
#define HAVE_SYS_AUXV_H 1
#define HAVE_GETAUXVAL 1
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 4
#define TALLOC_BUILD_VERSION_RELEASE 3
#define HAVE_VA_COPY 1
#define MIN(x,y) ((x)<(y)?(x):(y))
#define _PUBLIC_
""")
(SRC/'build.h').write_text("""#pragma once
#define VERSION "termux-31352295"
#define HAVE_PROCESS_VM 1
#define HAVE_SECCOMP_FILTER 1
""")

def build(arch, abi, address):
    out = ROOT / 'terminal/src/main/jniLibs' / abi
    out.mkdir(exist_ok=True, parents=True)
    obj = WORK / abi
    obj.mkdir(exist_ok=True)
    target = [CC, '--target=' + arch + '-linux-android26']
    subprocess.run(target + LINK + ['-O2', '-shared', '-fPIC', str(ROOT/'terminal/src/main/cpp/pty.c'),
                                   '-o', str(out/'libnyxpty.so')], check=True)
    loader = obj / 'loader'
    subprocess.run(target + FLAGS + LINK + ['-fPIC','-ffreestanding','-fno-stack-protector','-static','-nostdlib',
                   '-Wl,-Ttext=' + address,'loader/loader.c','loader/assembly.S','-o', str(loader)], cwd=SRC, check=True)
    files = [SRC / (s+'.c') for s in PROOT] + [TALLOC/'talloc.c']
    if arch == 'aarch64':
        symbols = subprocess.check_output([str(BIN/('llvm-nm'+EXE)), str(loader)], text=True)
        def symbol(s):
            return int(re.search(r'^(\w+) \w ' + s + '$', symbols, re.M).group(1),16)
        info = obj / 'loader-info.c'
        info.write_text('#include <unistd.h>\nconst ssize_t offset_to_pokedata_workaround=%d;\n' %
                        (symbol('pokedata_workaround')-symbol('_start')))
        files.append(info)
    def compile_one(pair):
        i, src = pair
        filename = obj / (str(i) + '.o')
        subprocess.run(target + FLAGS + ['-include', 'string.h', '-c', str(src), '-o', str(filename)],check=True)
        return str(filename)
    with concurrent.futures.ThreadPoolExecutor(5) as pool:
        objects = list(pool.map(compile_one, enumerate(files)))
    subprocess.run(target + LINK + objects + ['-pie','-o',str(obj/'proot')],check=True)
    for name in ('proot','loader'):
        subprocess.run([str(BIN/('llvm-strip'+EXE)), '-o', str(out/('lib'+name+'.so')),str(obj/name)],check=True)

build('x86_64','x86_64','0x600000000000')
build('aarch64','arm64-v8a','0x5400000000')

