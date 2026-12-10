/**
 * Minimal zero-dependency streaming ZIP writer (STORE method 0, standard PKZIP 2.0).
 * Ideal for E2E-encrypted vault exports because ciphertext is already incompressible.
 */

const encoder = new TextEncoder();

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let j = 0; j < 8; j++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();

export function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) {
    crc = CRC32_TABLE[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

export interface ZipEntryInput {
  name: string;
  data: Uint8Array;
  mtime?: Date;
}

interface CentralDirRecord {
  nameBytes: Uint8Array;
  crc: number;
  size: number;
  dosTime: number;
  dosDate: number;
  localHeaderOffset: number;
}

function toDosTimeDate(date: Date): { dosTime: number; dosDate: number } {
  const year = Math.max(1980, Math.min(2107, date.getUTCFullYear()));
  const month = date.getUTCMonth() + 1;
  const day = date.getUTCDate();
  const hours = date.getUTCHours();
  const minutes = date.getUTCMinutes();
  const seconds = Math.floor(date.getUTCSeconds() / 2);
  const dosTime = (hours << 11) | (minutes << 5) | seconds;
  const dosDate = ((year - 1980) << 9) | (month << 5) | day;
  return { dosTime, dosDate };
}

function buildLocalHeader(
  nameBytes: Uint8Array,
  crc: number,
  size: number,
  dosTime: number,
  dosDate: number
): Uint8Array {
  const buf = new Uint8Array(30 + nameBytes.length);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 0x04034b50, true); // Local file header signature
  view.setUint16(4, 20, true); // Version needed to extract (2.0)
  view.setUint16(6, 0x0800, true); // General purpose bit flag (UTF-8 filename)
  view.setUint16(8, 0, true); // Compression method: 0 = STORE
  view.setUint16(10, dosTime, true);
  view.setUint16(12, dosDate, true);
  view.setUint32(14, crc, true);
  view.setUint32(18, size, true); // Compressed size
  view.setUint32(22, size, true); // Uncompressed size
  view.setUint16(26, nameBytes.length, true);
  view.setUint16(28, 0, true); // Extra field length
  buf.set(nameBytes, 30);
  return buf;
}

function buildCentralDirHeader(rec: CentralDirRecord): Uint8Array {
  const buf = new Uint8Array(46 + rec.nameBytes.length);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 0x02014b50, true); // Central directory file header signature
  view.setUint16(4, 20, true); // Version made by
  view.setUint16(6, 20, true); // Version needed
  view.setUint16(8, 0x0800, true); // UTF-8 filename flag
  view.setUint16(10, 0, true); // Compression method: STORE
  view.setUint16(12, rec.dosTime, true);
  view.setUint16(14, rec.dosDate, true);
  view.setUint32(16, rec.crc, true);
  view.setUint32(20, rec.size, true);
  view.setUint32(24, rec.size, true);
  view.setUint16(28, rec.nameBytes.length, true);
  view.setUint16(30, 0, true); // Extra length
  view.setUint16(32, 0, true); // Comment length
  view.setUint16(34, 0, true); // Disk number start
  view.setUint16(36, 0, true); // Internal file attributes
  view.setUint32(38, 0, true); // External file attributes
  view.setUint32(42, rec.localHeaderOffset, true);
  buf.set(rec.nameBytes, 46);
  return buf;
}

function buildEndOfCentralDir(entryCount: number, centralDirSize: number, centralDirOffset: number): Uint8Array {
  const buf = new Uint8Array(22);
  const view = new DataView(buf.buffer);
  view.setUint32(0, 0x06054b50, true); // End of central directory signature
  view.setUint16(4, 0, true); // Disk number
  view.setUint16(6, 0, true); // Start disk
  view.setUint16(8, entryCount, true);
  view.setUint16(10, entryCount, true);
  view.setUint32(12, centralDirSize, true);
  view.setUint32(16, centralDirOffset, true);
  view.setUint16(20, 0, true); // Comment length
  return buf;
}

export function createZipStream(entries: AsyncIterable<ZipEntryInput>): ReadableStream<Uint8Array> {
  const iterator = entries[Symbol.asyncIterator]();
  const centralDir: CentralDirRecord[] = [];
  let offset = 0;
  let finished = false;

  return new ReadableStream<Uint8Array>({
    async pull(controller) {
      if (finished) {
        controller.close();
        return;
      }

      const next = await iterator.next();
      if (!next.done) {
        const entry = next.value;
        const nameBytes = encoder.encode(entry.name);
        const crc = crc32(entry.data);
        const { dosTime, dosDate } = toDosTimeDate(entry.mtime ?? new Date());
        const localHeader = buildLocalHeader(nameBytes, crc, entry.data.byteLength, dosTime, dosDate);

        centralDir.push({
          nameBytes,
          crc,
          size: entry.data.byteLength,
          dosTime,
          dosDate,
          localHeaderOffset: offset,
        });

        controller.enqueue(localHeader);
        offset += localHeader.byteLength;
        if (entry.data.byteLength > 0) {
          controller.enqueue(entry.data);
          offset += entry.data.byteLength;
        }
        return;
      }

      finished = true;
      const centralDirOffset = offset;
      let centralDirSize = 0;
      for (const rec of centralDir) {
        const cdHeader = buildCentralDirHeader(rec);
        controller.enqueue(cdHeader);
        centralDirSize += cdHeader.byteLength;
      }
      const eocd = buildEndOfCentralDir(centralDir.length, centralDirSize, centralDirOffset);
      controller.enqueue(eocd);
      controller.close();
    },
    async cancel() {
      if (iterator.return) {
        await iterator.return();
      }
    },
  });
}
