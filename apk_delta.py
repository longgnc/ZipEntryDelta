"""QNDELTA1: gzip-wrapped, bounded copy/literal stream over exact signed APK bytes."""
import gzip
import hashlib
from pathlib import Path
import struct
import zipfile

BLOCK = 65536
MAGIC = b'QNDELTA1'


def digest(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def chunks(path):
    # Reset at ZIP entry boundaries so an earlier changed entry does not shift all blocks.
    size = Path(path).stat().st_size
    boundaries = {0, size}
    with zipfile.ZipFile(path) as archive:
        boundaries.update(entry.header_offset for entry in archive.infolist())
        boundaries.add(archive.start_dir)
    points = sorted(boundaries)
    with Path(path).open('rb') as stream:
        for start, end in zip(points, points[1:]):
            stream.seek(start)
            for offset in range(start, end, BLOCK):
                yield offset, stream.read(min(BLOCK, end-offset))


def build(old, new, patch):
    index = {}
    for offset, block in chunks(old):
        index.setdefault((len(block), hashlib.sha256(block).digest()), offset)
    with Path(patch).open('xb') as raw, gzip.GzipFile(fileobj=raw, mode='wb', mtime=0, filename='') as output:
        output.write(MAGIC + struct.pack('<QQ', Path(old).stat().st_size, Path(new).stat().st_size))
        output.write(bytes.fromhex(digest(old)) + bytes.fromhex(digest(new)))
        for _, block in chunks(new):
            offset = index.get((len(block), hashlib.sha256(block).digest()))
            if offset is None:
                output.write(b'\x01' + struct.pack('<I', len(block)) + block)
            else:
                output.write(b'\x00' + struct.pack('<QI', offset, len(block)))
        output.write(b'\xff')


def apply(old, patch, output, expected_sha, expected_size):
    def read(stream, count):
        value = stream.read(count)
        if len(value) != count:
            raise ValueError('Truncated delta')
        return value
    with gzip.open(patch, 'rb') as delta, Path(old).open('rb') as source, Path(output).open('xb') as target:
        if read(delta, 8) != MAGIC:
            raise ValueError('Unknown delta format')
        old_size, size = struct.unpack('<QQ', read(delta, 16))
        old_hash, new_hash = read(delta, 32).hex(), read(delta, 32).hex()
        if old_size != Path(old).stat().st_size or old_hash != digest(old) or size != expected_size or new_hash != expected_sha:
            raise ValueError('Delta identity mismatch')
        written = 0
        while True:
            op = read(delta, 1)[0]
            if op == 255:
                break
            if op not in (0, 1):
                raise ValueError('Unknown delta operation')
            offset = struct.unpack('<Q', read(delta, 8))[0] if op == 0 else 0
            count = struct.unpack('<I', read(delta, 4))[0]
            if not 0 < count <= BLOCK or count > size-written:
                raise ValueError('Delta output bound exceeded')
            if op == 0:
                if offset > old_size-count:
                    raise ValueError('Delta source bound exceeded')
                source.seek(offset)
            target.write(read(source if op == 0 else delta, count))
            written += count
        if written != size or delta.read(1):
            raise ValueError('Delta length/trailing data mismatch')
    if digest(output) != expected_sha:
        raise ValueError('Reconstructed APK checksum mismatch')
