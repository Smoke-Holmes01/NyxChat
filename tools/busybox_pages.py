"""Prepare the pinned Debian x86_64 guest for 16 KiB PRoot page mappings."""
import hashlib
import struct


def page_aligned_guest(data):
    if hashlib.sha256(data).hexdigest() != '7ae95c260622412ceba6eb9f45d68f616cdc091a1d71d6c0a08b5875bb2c31dd':
        raise ValueError('review the BusyBox segment layout before updating')
    # The read-only and RW segments in this non-PIE overlap in the file,
    # but are one 4 KiB page apart in memory. Add that padding to the file
    # so every PT_LOAD has address == offset + 0x400000, even on 16 KiB.
    split = 0x1e4660
    result = bytearray(data[:split] + bytes(4096) + data[split:])
    def shift(field):
        offset, = struct.unpack_from('<Q', result, field)
        if offset >= split:
            struct.pack_into('<Q', result, field, offset + 4096)
    shift(40)  # e_shoff
    sections, = struct.unpack_from('<Q', result, 40)
    count, = struct.unpack_from('<H', result, 60)
    for i in range(count):
        shift(sections + 64 * i + 24)
    header = struct.Struct('<II6Q')
    for i in range(3, 11):
        shift(64 + i * header.size + 8)
    # Do not remap the last code page (text ends at 0x58c285) read-only.
    # Merge the header page with text and leave all code, TLS, RELRO and
    # runtime addresses unchanged. There are no writable executable pages.
    for i, (flags, start, end) in enumerate([(5, 0, 0x190000), (4, 0x190000, 0x1e4040)]):
        address = start + 0x400000
        header.pack_into(result, 64 + i * header.size, 1, flags, start, address, address,
                         end - start, end - start, 16384)
    header.pack_into(result, 64 + 2 * header.size, *([0] * 8))  # PT_NULL
    struct.pack_into('<Q', result, 64 + 3 * header.size + 48, 16384)
    return bytes(result)
