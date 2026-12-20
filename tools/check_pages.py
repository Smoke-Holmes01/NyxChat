"""Check Android 64-bit native libraries and PRoot guest assets in the actual APKs."""
from pathlib import Path
from struct import unpack_from
import sys
import zipfile

PAGE = 16384
ABIS = {'arm64-v8a': 183, 'x86_64': 62}
GUESTS = {'assets/linux/aarch64': 183, 'assets/linux/x86_64': 62, 'assets/linux/x86_64-4k': 62}


def check_elf(data, machine, page):
    if data[:6] != b'\x7fELF\x02\x01' or unpack_from('<H', data, 18)[0] != machine:
        raise ValueError('expected a little-endian ELF64 for the named architecture')
    table, = unpack_from('<Q', data, 32)
    stride, count = unpack_from('<HH', data, 54)
    alignments = []
    for i in range(count):
        kind, _, offset, address, _, _, _, align = unpack_from('<II6Q', data, table + i * stride)
        if kind == 1:  # PT_LOAD
            alignments.append(align)
            if (address - offset) % page:
                raise ValueError('PT_LOAD virtual address and file offset disagree modulo page size')
    if not alignments:
        raise ValueError('no load segments')
    return min(alignments)


def check_apk(path):
    errors = 0
    with zipfile.ZipFile(path) as apk, path.open('rb') as raw:
        seen = set()
        if any(name.startswith('lib/') and name.endswith('/libproot.so') for name in apk.namelist()):
            required = set(GUESTS) | {f'lib/{abi}/lib{lib}.so' for abi in ABIS for lib in ('loader','nyxpty','proot')}
            for name in sorted(required.difference(apk.namelist())):
                print(name, 'FAIL missing entry')
                errors += 1
        for entry in apk.infolist():
            name = entry.filename
            parts = name.split('/')
            guest = name in GUESTS
            if not guest and not (len(parts) == 3 and parts[0] == 'lib' and parts[1] in ABIS and name.endswith('.so')):
                continue
            try:
                machine = GUESTS[name] if guest else ABIS[parts[1]]
                page = 4096 if name == 'assets/linux/x86_64-4k' else PAGE
                minimum = check_elf(apk.read(entry), machine, page)
                if not guest and entry.compress_type == zipfile.ZIP_STORED:
                    raw.seek(entry.header_offset + 26)
                    length, extra = unpack_from('<HH', raw.read(4))
                    if (raw.tell() + length + extra) % PAGE:
                        raise ValueError('unaligned uncompressed APK entry')
                if minimum < page:
                    raise ValueError(f'minimum PT_LOAD alignment is {minimum} bytes')
                print(name, 'OK', minimum)
                seen.add(machine)
            except ValueError as problem:
                print(name, 'FAIL', problem)
                errors += 1
        if seen != set(ABIS.values()):
            print('FAIL: missing usable 64-bit ABI')
            errors += 1
    return errors


if __name__ == '__main__':
    if len(sys.argv) < 2:
        sys.exit('usage: python tools/check_pages.py <app.apk> <terminal.apk>')
    sys.exit(int(sum(check_apk(Path(path)) for path in sys.argv[1:]) > 0))
