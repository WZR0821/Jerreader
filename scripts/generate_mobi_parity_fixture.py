#!/usr/bin/env python3
"""Writes shared/parity/mobi_comic.json: tiny synthetic MOBI/AZW3 files and
what MobiComicExtractor (Swift and Kotlin) must read out of them.

The files are built here byte by byte (PalmDB + PalmDOC + MOBI + EXTH, as the
MobileRead wiki describes them); none comes from a real book. Run it again
after changing a case, then run both platforms' parity tests.
"""
import base64
import json
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "shared/parity/mobi_comic.json"


def png(r, g, b):
    """A 2x2 PNG of one colour."""
    raw = b"".join(b"\x00" + bytes([r, g, b]) * 2 for _ in range(2))

    def chunk(kind, data):
        body = kind + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 2, 2, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def jpeg_like(seed):
    """Starts like a JPEG; the extractor only reads the magic bytes."""
    return b"\xff\xd8\xff\xe0" + bytes([seed]) * 60 + b"\xff\xd9"


def palmdoc_literal(text):
    """PalmDOC with literals only, plus one back-reference after 'abc'."""
    out = bytearray()
    data = text
    i = 0
    while i < len(data):
        if data[i:i + 9] == b"abcabcabc":
            out += b"abc" + bytes([0x80, (3 << 3) | (6 - 3)])
            i += 9
            continue
        c = data[i]
        if c == 0 or 0x09 <= c <= 0x7F:
            out.append(c)
            i += 1
        else:
            run = data[i:i + 8]
            out.append(len(run))
            out += run
            i += len(run)
    return bytes(out)


def exth(entries):
    body = b""
    for kind, value in entries:
        if isinstance(value, int):
            value = struct.pack(">I", value)
        elif isinstance(value, str):
            value = value.encode("utf-8")
        body += struct.pack(">II", kind, len(value) + 8) + value
    block = b"EXTH" + struct.pack(">II", len(body) + 12, len(entries)) + body
    return block + b"\x00" * ((4 - len(block) % 4) % 4)


def record0(compression, text_length, text_records, encryption, first_image, file_version,
            exth_entries, extra_flags=0, full_name="Fallback Name", drm_offset=0xFFFFFFFF, drm_count=0):
    header_length = 0xE8
    mobi = bytearray(header_length)
    mobi[0:4] = b"MOBI"
    struct.pack_into(">I", mobi, 4, header_length)
    struct.pack_into(">I", mobi, 8, 2)  # mobi type: book
    struct.pack_into(">I", mobi, 0x1C - 16, 65001)
    struct.pack_into(">I", mobi, 0x24 - 16, file_version)
    struct.pack_into(">I", mobi, 0x6C - 16, first_image)
    struct.pack_into(">I", mobi, 0x80 - 16, 0x40 if exth_entries else 0)
    struct.pack_into(">I", mobi, 0xA8 - 16, drm_offset)
    struct.pack_into(">I", mobi, 0xAC - 16, drm_count)
    struct.pack_into(">H", mobi, 0xF2 - 16, extra_flags)
    exth_block = exth(exth_entries) if exth_entries else b""
    name = full_name.encode("utf-8")
    name_offset = 16 + header_length + len(exth_block)
    struct.pack_into(">I", mobi, 0x54 - 16, name_offset)
    struct.pack_into(">I", mobi, 0x58 - 16, len(name))
    palmdoc = struct.pack(">HHIHHHH", compression, 0, text_length, text_records, 4096, encryption, 0)
    return palmdoc + bytes(mobi) + exth_block + name + b"\x00\x00"


def pdb(records, name=b"synthetic"):
    count = len(records)
    header = bytearray(78)
    header[0:len(name)] = name
    header[60:68] = b"BOOKMOBI"
    struct.pack_into(">H", header, 76, count)
    offset = 78 + count * 8 + 2
    listing = b""
    for index, record in enumerate(records):
        listing += struct.pack(">IBBH", offset, 0, 0, index)
        offset += len(record)
    return bytes(header) + listing + b"\x00\x00" + b"".join(records)


def with_trailing(record, flags):
    """Text, then the multibyte bytes (flags bit 0), then one size entry
    (bit 1) at the very end, which is where a reader starts."""
    if flags & 1:
        record += b"\xAA\x01"  # the last byte: 1 more byte + itself
    if flags & 2:
        record += b"XYZ" + bytes([0x80 | 4])  # 4 bytes, this size byte included
    return record


TAIL = [b"FLIS" + b"\x00" * 32, b"FCIS" + b"\x00" * 40, b"\xe9\x8e\x0d\x0a"]


def kf7_comic():
    html = (b"<html><body><p>abcabcabc</p>"
            b"<img recindex=\"00001\"/><img recindex=\"00003\"/><img recindex='00002'/>"
            b"</body></html>")
    text = with_trailing(palmdoc_literal(html), 3)
    images = [png(255, 0, 0), png(0, 255, 0), png(0, 0, 255), png(9, 9, 9)]
    r0 = record0(2, len(html), 1, 0, first_image=2, file_version=6, extra_flags=3, exth_entries=[
        (100, "作者"), (503, "テスト漫画"), (122, "true"), (524, "ja"), (525, "vertical-rl"),
        (201, 0), (202, 3)])
    return pdb([r0, text] + images + TAIL)


def azw3_comic():
    html = (b"<html><body><img src=\"kindle:embed:0002?mime=image/jpeg\"/>"
            b"<img src=\"kindle:embed:0001?mime=image/jpeg\"/>"
            b"<img src=\"kindle:embed:0002?mime=image/jpeg\"/></body></html>")
    images = [jpeg_like(1), jpeg_like(2)]
    r0 = record0(1, len(html), 1, 0, first_image=2, file_version=8, exth_entries=[
        (123, "comic"), (527, "ltr"), (100, "Author One"), (100, "Author Two")], full_name="KF8 Name")
    return pdb([r0, html] + images + TAIL)


def huff_fallback():
    images = [jpeg_like(10 + i) for i in range(4)]
    r0 = record0(17480, 1000, 1, 0, first_image=2, file_version=6, exth_entries=[
        (122, "true"), (201, 2)], full_name="Huff Book")
    return pdb([r0, b"\x00" * 64] + images + TAIL)


def drm_book():
    images = [png(1, 2, 3)]
    r0 = record0(2, 10, 1, 2, first_image=2, file_version=6, exth_entries=[(122, "true")])
    return pdb([r0, b"0123456789"] + images + TAIL)


def drm_header_book():
    images = [png(1, 2, 4)]
    r0 = record0(2, 10, 1, 0, first_image=2, file_version=6, exth_entries=[(122, "true")],
                 drm_offset=0x200, drm_count=1)
    return pdb([r0, b"0123456789"] + images + TAIL)


def novel():
    html = b"<p>" + b"text " * 200 + b"</p>"
    images = [png(5, 5, 5), png(6, 6, 6)]
    r0 = record0(1, 500000, 1, 0, first_image=2, file_version=6, exth_entries=[(100, "Novelist")])
    return pdb([r0, html] + images + TAIL)


def b64(data):
    return base64.b64encode(data).decode("ascii")


def main():
    files = [
        {"name": "kf7-comic-ordered-by-recindex", "data": kf7_comic(), "expected": {
            "pages": [2, 4, 3], "types": ["png", "png", "png"], "orderFromText": True,
            "rightToLeft": True, "title": "テスト漫画", "author": "作者", "language": "ja"}},
        {"name": "azw3-ordered-by-kindle-embed", "data": azw3_comic(), "expected": {
            "pages": [3, 2], "types": ["jpeg", "jpeg"], "orderFromText": True,
            "rightToLeft": False, "title": "KF8 Name", "author": "Author One", "language": None}},
        {"name": "huff-text-falls-back-to-record-order-cover-first", "data": huff_fallback(), "expected": {
            "pages": [4, 2, 3, 5], "types": ["jpeg"] * 4, "orderFromText": False,
            "rightToLeft": None, "title": "Huff Book", "author": None, "language": None}},
        {"name": "palmdoc-encryption-is-refused", "data": drm_book(), "expected": {"error": "drmProtected"}},
        {"name": "drm-header-is-refused", "data": drm_header_book(), "expected": {"error": "drmProtected"}},
        {"name": "text-book-is-not-a-comic", "data": novel(), "expected": {"error": "notComic"}},
        {"name": "not-a-mobi", "data": b"PK\x03\x04" + b"\x00" * 100, "expected": {"error": "notMobi"}},
    ]
    palmdoc = [
        {"input": b64(palmdoc_literal(b"abcabcabc and \xe3\x81\x82")),
         "output": b64(b"abcabcabc and \xe3\x81\x82")},
        {"input": b64(bytes([0x41, 0xC1, 0x42])), "output": b64(b"A AB")},
    ]
    trailing = [
        {"record": b64(with_trailing(b"hello", 3)), "flags": 3, "size": 6},
        {"record": b64(with_trailing(b"hello", 2)), "flags": 2, "size": 4},
        {"record": b64(with_trailing(b"hello", 1)), "flags": 1, "size": 2},
        {"record": b64(b"hello"), "flags": 0, "size": 0},
    ]
    fixture = {
        "note": "Synthetic files written by scripts/generate_mobi_parity_fixture.py; not from any real book.",
        "files": [{"name": f["name"], "base64": b64(f["data"]), "expected": f["expected"]} for f in files],
        "palmdoc": palmdoc,
        "trailing": trailing,
    }
    OUT.write_text(json.dumps(fixture, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("wrote", OUT.relative_to(ROOT))


if __name__ == "__main__":
    main()
