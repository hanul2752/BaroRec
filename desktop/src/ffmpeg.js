'use strict';
// FFmpeg 작업: 정보 읽기, 썸네일, MP4 변환, 자르기, 용량 줄이기, GIF
const { spawn } = require('child_process');
const fs = require('fs');

function ffmpegPath() {
  let p = require('ffmpeg-static');
  // 설치본에서는 app.asar 밖(app.asar.unpacked)에 있다.
  if (p && p.includes('app.asar') && !p.includes('app.asar.unpacked')) p = p.replace('app.asar', 'app.asar.unpacked');
  return p;
}

/** ffmpeg 실행. progress(0~100)는 -progress 출력과 duration(초)으로 계산한다. */
function run(args, { duration = 0, onProgress, signal } = {}) {
  return new Promise((resolve, reject) => {
    const full = ['-hide_banner', '-y', ...(onProgress ? ['-progress', 'pipe:1', '-nostats'] : []), ...args];
    const proc = spawn(ffmpegPath(), full, { windowsHide: true });
    let stderr = '';
    let buf = '';
    proc.stderr.on('data', (d) => {
      stderr += d.toString();
      if (stderr.length > 200000) stderr = stderr.slice(-100000);
    });
    proc.stdout.on('data', (d) => {
      if (!onProgress) return;
      buf += d.toString();
      let idx;
      while ((idx = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, idx).trim();
        buf = buf.slice(idx + 1);
        const m = /^out_time_(?:ms|us)=(\d+)/.exec(line);
        if (m && duration > 0) onProgress(Math.max(0, Math.min(99, Math.floor((Number(m[1]) / 1e6 / duration) * 100))));
      }
    });
    if (signal) {
      if (signal.aborted) proc.kill();
      signal.addEventListener('abort', () => proc.kill(), { once: true });
    }
    proc.on('error', reject);
    proc.on('close', (code) => {
      if (signal && signal.aborted) return reject(new Error('cancelled'));
      if (code === 0) {
        if (onProgress) onProgress(100);
        resolve(stderr);
      } else {
        reject(new Error(`ffmpeg exited ${code}: ${stderr.split('\n').slice(-6).join(' ')}`));
      }
    });
  });
}

/** 길이(초), 크기, 코덱. ffmpeg -i 의 출력을 읽는다. */
async function probe(file) {
  const out = await new Promise((resolve) => {
    const proc = spawn(ffmpegPath(), ['-hide_banner', '-i', file], { windowsHide: true });
    let s = '';
    proc.stderr.on('data', (d) => (s += d.toString()));
    proc.on('close', () => resolve(s));
    proc.on('error', () => resolve(''));
  });
  return parseProbe(out);
}

function parseProbe(text) {
  const info = { duration: 0, width: 0, height: 0, videoCodec: '', audioCodec: '', rotation: 0 };
  const d = /Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)/.exec(text);
  if (d) info.duration = Number(d[1]) * 3600 + Number(d[2]) * 60 + Number(d[3]);
  const v = /Stream #\S+.*?Video:\s*([a-z0-9_]+)[^\n]*?,\s*(\d{2,5})x(\d{2,5})/.exec(text);
  if (v) {
    info.videoCodec = v[1];
    info.width = Number(v[2]);
    info.height = Number(v[3]);
  }
  const a = /Stream #\S+.*?Audio:\s*([a-z0-9_]+)/.exec(text);
  if (a) info.audioCodec = a[1];
  const r = /rotate\s*:\s*(-?\d+)|rotation of (-?\d+(?:\.\d+)?) degrees/.exec(text);
  if (r) info.rotation = Math.abs(Math.round(Number(r[1] || r[2]))) % 360;
  return info;
}

/** 녹화한 WebM을 MP4로. H.264면 영상은 그대로 복사, 소리는 AAC로. */
async function toMp4(input, output, { videoCodec } = {}) {
  const copyVideo = videoCodec === 'h264';
  const args = ['-fflags', '+genpts', '-i', input, '-map', '0:v:0', '-map', '0:a?'];
  if (copyVideo) args.push('-c:v', 'copy');
  else args.push('-c:v', 'libx264', '-preset', 'veryfast', '-crf', '23', '-pix_fmt', 'yuv420p');
  args.push('-c:a', 'aac', '-b:a', '160k', '-movflags', '+faststart', output);
  await run(args);
}

async function thumbnail(input, output, at = 0.5) {
  await run(['-ss', String(at), '-i', input, '-frames:v', '1', '-vf', 'scale=480:-2', '-q:v', '4', output]);
}

/**
 * 앞뒤 자르기. 고른 시작점에서 정확히 자르도록 다시 인코딩한다
 * (녹화 파일은 키프레임이 드물어, 다시 인코딩하지 않으면 앞부분이 남는다).
 */
async function trim(input, output, start, end, { onProgress, signal } = {}) {
  const length = Math.max(0.1, end - start);
  await run(['-ss', start.toFixed(3), '-i', input, '-t', length.toFixed(3), '-map', '0:v:0', '-map', '0:a?',
    '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '20', '-pix_fmt', 'yuv420p',
    '-c:a', 'aac', '-b:a', '160k', '-movflags', '+faststart', output], { duration: length, onProgress, signal });
}

/** 짧은 변을 target 이하로 줄이고 짝수로 맞춘 크기 */
function scaledSize(width, height, target) {
  const shortEdge = Math.min(width, height);
  const scale = shortEdge > target ? target / shortEdge : 1;
  const even = (v) => Math.max(2, Math.floor((v * scale) / 2) * 2);
  return [even(width), even(height)];
}

/** 용량 줄이기 품질. keep: 해상도 그대로, 화질 변화가 거의 없게 / 1080: 1080p로 줄이되 화질 우선 */
const COMPRESS_PRESETS = {
  keep: { target: 0, crf: 20 },
  1080: { target: 1080, crf: 21 },
};

async function compress(input, output, preset, { duration, onProgress, signal, width, height }) {
  const p = COMPRESS_PRESETS[preset] || COMPRESS_PRESETS.keep;
  const args = ['-i', input];
  if (p.target > 0 && width > 0 && height > 0) {
    const [w, h] = scaledSize(width, height, p.target);
    if (w !== width || h !== height) args.push('-vf', `scale=${w}:${h}:flags=lanczos`);
  }
  args.push('-c:v', 'libx264', '-preset', 'medium', '-crf', String(p.crf), '-pix_fmt', 'yuv420p',
    '-c:a', 'aac', '-b:a', '160k', '-movflags', '+faststart', output);
  await run(args, { duration, onProgress, signal });
}

async function gif(input, output, start, end, { width, height, onProgress, signal }) {
  const [w, h] = scaledSize(width, height, 480);
  const length = Math.max(0.1, end - start);
  await run(['-ss', start.toFixed(3), '-t', length.toFixed(3), '-i', input,
    '-vf', `fps=10,scale=${w}:${h}:flags=lanczos,split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=5`,
    '-loop', '0', output], { duration: length, onProgress, signal });
}

function exists(p) {
  try {
    fs.accessSync(p);
    return true;
  } catch (_) {
    return false;
  }
}

module.exports = { ffmpegPath, run, probe, parseProbe, toMp4, thumbnail, trim, compress, COMPRESS_PRESETS, gif, scaledSize, exists };
