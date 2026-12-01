'use strict';
// 순수 로직 단위 테스트: node --test test/
const test = require('node:test');
const assert = require('node:assert');
const { pickLatest, compareVersions } = require('../src/updater');
const { parseProbe, scaledSize } = require('../src/ffmpeg');
const Draw = require('../src/renderer/draw');
const fmt = require('../src/renderer/format');

test('버전 비교', () => {
  assert.ok(compareVersions('1.0.1', '1.0.0') > 0);
  assert.ok(compareVersions('1.10.0', '1.9.9') > 0);
  assert.strictEqual(compareVersions('1.2.0', '1.2.0'), 0);
  assert.ok(compareVersions('2.0.0', '10.0.0') < 0);
});

test('릴리스 목록에서 PC용 최신 버전 고르기 (안드로이드 릴리스는 무시)', () => {
  const releases = [
    { tag_name: 'v1.25.0', assets: [{ name: 'BaroRec-v1.25.0.apk', browser_download_url: 'a' }] },
    { tag_name: 'desktop-v1.0.0', body: '첫 버전', assets: [{ name: 'BaroRec-Setup-1.0.0.exe', browser_download_url: 'x100', size: 10 }] },
    { tag_name: 'desktop-v1.2.0', body: '최신', assets: [{ name: 'BaroRec-Setup-1.2.0.exe', browser_download_url: 'x120', size: 20 }] },
    { tag_name: 'desktop-v1.1.0', assets: [{ name: 'BaroRec-Setup-1.1.0.exe', browser_download_url: 'x110' }] },
    { tag_name: 'desktop-v9.0.0', draft: true, assets: [{ name: 'x.exe', browser_download_url: 'd' }] },
    { tag_name: 'desktop-v3.0.0', assets: [{ name: 'notes.txt', browser_download_url: 'n' }] },
  ];
  const r = pickLatest(releases);
  assert.deepStrictEqual(r && [r.version, r.url, r.notes, r.size], ['1.2.0', 'x120', '최신', 20]);
  assert.strictEqual(pickLatest([{ tag_name: 'v1.0.0', assets: [] }]), null);
});

test('ffmpeg 정보 읽기', () => {
  const text = `Input #0, mov,mp4,m4a,3gp,3g2,mj2, from 'a.mp4':
  Duration: 00:01:05.43, start: 0.000000, bitrate: 2000 kb/s
  Stream #0:0[0x1](und): Video: h264 (High) (avc1 / 0x31637661), yuv420p(tv, progressive), 1920x1080, 1800 kb/s, 30 fps
  Stream #0:1[0x2](und): Audio: aac (LC) (mp4a / 0x6134706D), 48000 Hz, stereo, fltp, 160 kb/s`;
  assert.deepStrictEqual(parseProbe(text), { duration: 65.43, width: 1920, height: 1080, videoCodec: 'h264', audioCodec: 'aac', rotation: 0 });
});

test('축소 크기 (짧은 변 기준, 짝수)', () => {
  assert.deepStrictEqual(scaledSize(1920, 1080, 720), [1280, 720]);
  assert.deepStrictEqual(scaledSize(1080, 1920, 480), [480, 852]);
  assert.deepStrictEqual(scaledSize(640, 360, 720), [640, 360]);
});

test('도형: Shift로 반듯하게', () => {
  const a = { x: 0, y: 0 };
  const sq = Draw.constrain('rect', a, { x: 100, y: 40 }, true);
  assert.deepStrictEqual(sq, { x: 100, y: 100 });
  const l = Draw.constrain('line', a, { x: 100, y: 10 }, true);
  assert.ok(Math.abs(l.y) < 1e-9 && Math.abs(l.x - Math.hypot(100, 10)) < 1e-9);
  const d = Draw.constrain('arrow', a, { x: 100, y: 90 }, true);
  assert.ok(Math.abs(d.x - d.y) < 1e-9);
  assert.deepStrictEqual(Draw.constrain('rect', a, { x: 100, y: 40 }, false), { x: 100, y: 40 });
  const [h1, h2] = Draw.arrowHead(a, { x: 100, y: 0 }, 4);
  assert.ok(h1.x < 100 && h2.x < 100 && Math.abs(h1.y + h2.y) < 1e-9);
});

test('시간·크기 표시', () => {
  assert.strictEqual(fmt.clock(65_000), '01:05');
  assert.strictEqual(fmt.clock(3_725_000), '1:02:05');
  assert.strictEqual(fmt.precise(6.24), '00:06.2');
  assert.strictEqual(fmt.size(5 * 1024 * 1024), '5.0MB');
});
