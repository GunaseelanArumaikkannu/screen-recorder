// Checks a recording made by the app: track lengths, video size and frame rate,
// key frames, and gaps in the video.
//
//   node tools/mp4-check.mjs recording.mp4
//
// It can't tell silence from sound: Android's AAC encoder makes every frame the
// same size. For that, read the app's log line
// "the phone's sound: N s of sound kept, loudest P%" (adb logcat -s ScreenRecorder).

import { readFileSync } from "node:fs";

const file = process.argv[2];
if (!file) {
  console.error("usage: node tools/mp4-check.mjs <file.mp4>");
  process.exit(1);
}
const buf = readFileSync(file);
const CONTAINERS = new Set(["moov", "trak", "mdia", "minf", "stbl", "edts"]);

function boxes(start, end) {
  const out = [];
  let pos = start;
  while (pos + 8 <= end) {
    let size = buf.readUInt32BE(pos);
    const type = buf.toString("latin1", pos + 4, pos + 8);
    let header = 8;
    if (size === 1) {
      size = Number(buf.readBigUInt64BE(pos + 8));
      header = 16;
    } else if (size === 0) {
      size = end - pos;
    }
    out.push({ type, start: pos, body: pos + header, end: pos + size });
    pos += size;
  }
  return out;
}

const find = (list, type) => list.find((b) => b.type === type);
const children = (box) => boxes(box.body, box.end);

function timescaleAndDuration(box) {
  const v = buf[box.body];
  return v === 1
    ? { timescale: buf.readUInt32BE(box.body + 20), duration: Number(buf.readBigUInt64BE(box.body + 24)) }
    : { timescale: buf.readUInt32BE(box.body + 12), duration: buf.readUInt32BE(box.body + 16) };
}

const top = boxes(0, buf.length);
const moov = find(top, "moov");
if (!moov) {
  console.log("No moov box: the file was not finished properly.");
  process.exit(2);
}
const mvhd = timescaleAndDuration(find(children(moov), "mvhd"));
console.log(`File: ${file}  (${(buf.length / 1e6).toFixed(2)} MB)`);
console.log(`Length: ${(mvhd.duration / mvhd.timescale).toFixed(2)} s`);

for (const trak of children(moov).filter((b) => b.type === "trak")) {
  const mdia = find(children(trak), "mdia");
  const mdiaKids = children(mdia);
  const { timescale, duration } = timescaleAndDuration(find(mdiaKids, "mdhd"));
  const handler = buf.toString("latin1", find(mdiaKids, "hdlr").body + 8, find(mdiaKids, "hdlr").body + 12);
  const stbl = find(children(find(mdiaKids, "minf")), "stbl");
  const st = children(stbl);

  const stsd = find(st, "stsd");
  const entry = stsd.body + 8;
  const codec = buf.toString("latin1", entry + 4, entry + 8);

  const stsz = find(st, "stsz");
  const fixedSize = buf.readUInt32BE(stsz.body + 4);
  const count = buf.readUInt32BE(stsz.body + 8);
  const sizes = [];
  for (let i = 0; i < count; i++) sizes.push(fixedSize || buf.readUInt32BE(stsz.body + 12 + i * 4));

  const stts = find(st, "stts");
  const times = [];
  let t = 0;
  const sttsCount = buf.readUInt32BE(stts.body + 4);
  for (let i = 0; i < sttsCount; i++) {
    const n = buf.readUInt32BE(stts.body + 8 + i * 8);
    const delta = buf.readUInt32BE(stts.body + 12 + i * 8);
    for (let j = 0; j < n; j++) {
      times.push(t / timescale);
      t += delta;
    }
  }

  const seconds = duration / timescale;
  const bytes = sizes.reduce((a, b) => a + b, 0);
  console.log(`\n${handler === "vide" ? "Video" : handler === "soun" ? "Sound" : handler} track (${codec})`);
  console.log(`  length ${seconds.toFixed(2)} s, ${count} samples, ${((bytes * 8) / seconds / 1000).toFixed(0)} kbps`);

  const elst = find(children(trak).flatMap((b) => (b.type === "edts" ? children(b) : [])), "elst");
  if (elst) {
    const v = buf[elst.body];
    const mediaTime = v === 1 ? Number(buf.readBigInt64BE(elst.body + 16)) : buf.readInt32BE(elst.body + 12);
    if (mediaTime !== 0) console.log(`  starts at ${(mediaTime / timescale).toFixed(3)} s of its media (edit list)`);
  }

  if (handler === "vide") {
    const width = buf.readUInt16BE(entry + 32);
    const height = buf.readUInt16BE(entry + 34);
    console.log(`  ${width}x${height}, about ${(count / seconds).toFixed(1)} fps`);
    const stss = find(st, "stss");
    if (stss) {
      const keys = [];
      const n = buf.readUInt32BE(stss.body + 4);
      for (let i = 0; i < n; i++) keys.push(buf.readUInt32BE(stss.body + 8 + i * 4));
      console.log(`  ${n} key frames; first sample is ${keys[0] === 1 ? "a key frame" : "NOT a key frame"}`);
    }
    let biggest = 0;
    let at = 0;
    for (let i = 1; i < times.length; i++) {
      if (times[i] - times[i - 1] > biggest) {
        biggest = times[i] - times[i - 1];
        at = times[i - 1];
      }
    }
    console.log(`  biggest gap between frames: ${(biggest * 1000).toFixed(0)} ms at ${at.toFixed(2)} s`);
  } else if (handler === "soun") {
    const channels = buf.readUInt16BE(entry + 24);
    const rate = buf.readUInt32BE(entry + 32) >>> 16;
    console.log(`  ${rate} Hz, ${channels} channels`);
  }
}
