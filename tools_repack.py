#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把新 classes.dex 塞回原 APK，重建成未签名包。
- 丢弃 META-INF/*（旧签名）与 classes*.dex
- resources.arsc 强制 STORED + 4 字节对齐（Android 读 arsc 的硬要求）
- 其余条目沿用原来的压缩方式
"""
import zipfile, struct, sys, zlib, os

def build_zip(src, dst, new_dex):
    zin = zipfile.ZipFile(src)
    out = open(dst, 'wb')
    central = []
    offset = 0

    def add(name, data, compress_type, align=1):
        nonlocal offset
        crc = zlib.crc32(data) & 0xffffffff
        if compress_type == zipfile.ZIP_STORED:
            payload = data
        else:
            co = zlib.compressobj(9, zlib.DEFLATED, -15)
            payload = co.compress(data) + co.flush()
            # 压缩后反而变大就用 stored
            if len(payload) >= len(data):
                compress_type = zipfile.ZIP_STORED
                payload = data

        nlen = len(name.encode('utf-8'))
        # 计算 extra padding，让文件数据起点对齐
        base = offset + 30 + nlen
        pad = 0
        if align > 1:
            pad = (align - (base % align)) % align
            # ZIP extra 必须是「id+len+data」结构，光填 0 会被解析器判为损坏，
            # 所以对齐用 0xffff 空字段（Android/zipalign 同款做法）
            if pad and pad < 4:
                pad += align
        extra = (struct.pack('<HH', 0xffff, pad - 4) + b'\x00' * (pad - 4)) if pad else b''

        local = struct.pack('<IHHHHHIIIHH', 0x04034b50, 20, 0, compress_type, 0, 0,
                            crc, len(payload), len(data), nlen, len(extra))
        out.write(local)
        out.write(name.encode('utf-8'))
        out.write(extra)
        data_off = offset + 30 + nlen + len(extra)
        out.write(payload)
        central.append((name, compress_type, crc, len(payload), len(data), offset, extra))
        offset = data_off + len(payload)

    # 先写 dex（Android 喜欢 dex 在最前面，非必须但省事）
    dex = open(new_dex, 'rb').read()
    add('classes.dex', dex, zipfile.ZIP_DEFLATED)

    skipped = []
    for info in zin.infolist():
        n = info.filename
        if n.endswith('/'):
            continue
        if n == 'classes.dex' or n.startswith('META-INF/'):
            skipped.append(n)
            continue
        data = zin.read(n)
        ct = info.compress_type
        align = 4 if n == 'resources.arsc' else 1
        if n == 'resources.arsc':
            ct = zipfile.ZIP_STORED
        add(n, data, ct, align)

    cd_start = offset
    cd_written = 0
    for (name, ct, crc, csize, usize, lho, extra) in central:
        nb = name.encode('utf-8')
        hdr = struct.pack('<IHHHHHHIIIHHHHHII', 0x02014b50, 20, 20, 0, ct, 0, 0,
                          crc, csize, usize, len(nb), len(extra), 0, 0, 0, 0, lho)
        out.write(hdr)
        out.write(nb)
        out.write(extra)
        cd_written += len(hdr) + len(nb) + len(extra)
    cd_size = cd_written
    out.write(struct.pack('<IHHHHIIH', 0x06054b50, 0, 0, len(central), len(central),
                          cd_size, cd_start, 0))
    out.close()
    on = open(dst, 'rb').read(4)
    assert on == b'PK\x03\x04', on
    print('entries:', len(central), 'skipped:', len(skipped), 'size:', os.path.getsize(dst))

if __name__ == '__main__':
    build_zip(sys.argv[1], sys.argv[2], sys.argv[3])
