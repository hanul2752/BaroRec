'use strict';
// GitHub Releases(태그 desktop-vX.Y.Z)에서 새 버전을 확인하고 설치 파일을 받아 실행한다.
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawn } = require('child_process');

const REPOSITORY = 'hanul2752/BaroRec';
const TAG_PREFIX = 'desktop-v';
const AUTO_INTERVAL_MS = 6 * 60 * 60 * 1000;

function compareVersions(a, b) {
  const pa = String(a).split(/[.\-+]/).map((x) => parseInt(x, 10) || 0);
  const pb = String(b).split(/[.\-+]/).map((x) => parseInt(x, 10) || 0);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const d = (pa[i] || 0) - (pb[i] || 0);
    if (d !== 0) return d;
  }
  return 0;
}

/** 릴리스 목록에서 PC용(desktop-v) 최신 릴리스와 설치 파일(.exe)을 고른다. */
function pickLatest(releases) {
  let best = null;
  for (const r of releases || []) {
    if (r.draft || r.prerelease) continue;
    const tag = String(r.tag_name || '');
    if (!tag.startsWith(TAG_PREFIX)) continue;
    const asset = (r.assets || []).find((a) => /\.exe$/i.test(a.name || ''));
    if (!asset) continue;
    const version = tag.slice(TAG_PREFIX.length);
    if (!best || compareVersions(version, best.version) > 0) {
      best = { version, notes: String(r.body || '').trim(), url: asset.browser_download_url, size: asset.size || 0, page: r.html_url };
    }
  }
  return best;
}

class Updater {
  /** @param {{fetch: Function, version: string, store: string, onChange: Function}} opts */
  constructor({ fetch, version, store, onChange }) {
    this.fetch = fetch;
    this.version = version;
    this.stateFile = path.join(store, 'update.json');
    this.onChange = onChange || (() => {});
    this.state = { status: 'idle' }; // idle | checking | latest | available | downloading | ready | installing | failed
  }

  set(state) {
    this.state = state;
    this.onChange(state);
  }

  lastCheck() {
    try {
      return JSON.parse(fs.readFileSync(this.stateFile, 'utf8')).lastCheck || 0;
    } catch (_) {
      return 0;
    }
  }

  async autoCheck() {
    if (Date.now() - this.lastCheck() < AUTO_INTERVAL_MS) return;
    await this.check({ download: true });
  }

  async check({ download = false } = {}) {
    if (['checking', 'downloading', 'installing'].includes(this.state.status)) return;
    this.set({ status: 'checking' });
    try {
      const res = await this.fetch(`https://api.github.com/repos/${REPOSITORY}/releases?per_page=30`, {
        headers: { 'User-Agent': 'BaroRec-Desktop', Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) throw new Error('HTTP ' + res.status);
      const latest = pickLatest(await res.json());
      try {
        fs.writeFileSync(this.stateFile, JSON.stringify({ lastCheck: Date.now() }));
      } catch (_) {}
      if (!latest || compareVersions(latest.version, this.version) <= 0) {
        this.set({ status: 'latest' });
        return;
      }
      this.set({ status: 'available', release: latest });
      if (download) await this.download();
    } catch (e) {
      this.set({ status: 'failed', message: 'check' });
    }
  }

  async download() {
    const release = this.state.release;
    if (!release) return;
    const file = path.join(os.tmpdir(), `BaroRec-Setup-${release.version}.exe`);
    try {
      this.set({ status: 'downloading', release, progress: 0 });
      const res = await this.fetch(release.url, { headers: { 'User-Agent': 'BaroRec-Desktop' } });
      if (!res.ok || !res.body) throw new Error('HTTP ' + res.status);
      const total = Number(res.headers.get('content-length')) || release.size || 0;
      const out = fs.createWriteStream(file);
      const reader = res.body.getReader();
      let received = 0;
      let last = -1;
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        received += value.length;
        if (!out.write(Buffer.from(value))) await new Promise((r) => out.once('drain', r));
        if (total > 0) {
          const p = Math.floor((received * 100) / total);
          if (p !== last) {
            last = p;
            this.set({ status: 'downloading', release, progress: p });
          }
        }
      }
      await new Promise((resolve, reject) => out.end((err) => (err ? reject(err) : resolve())));
      if (total > 0 && received !== total) throw new Error('size mismatch');
      this.set({ status: 'ready', release, file });
    } catch (e) {
      try {
        fs.unlinkSync(file);
      } catch (_) {}
      this.set({ status: 'failed', message: 'download', release });
    }
  }

  /** 설치 파일을 조용히 실행하고(설치 후 앱 다시 실행) 앱을 끝낸다. */
  install(quit) {
    if (this.state.status !== 'ready') return false;
    const { file, release } = this.state;
    try {
      const child = spawn(file, ['/S', '--force-run'], { detached: true, stdio: 'ignore', windowsHide: false });
      child.unref();
      this.set({ status: 'installing', release });
      setTimeout(quit, 500);
      return true;
    } catch (e) {
      this.set({ status: 'failed', message: 'install', release });
      return false;
    }
  }
}

module.exports = { Updater, pickLatest, compareVersions, REPOSITORY, TAG_PREFIX };
