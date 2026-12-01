'use strict';
// 앱 설정 (userData/settings.json). 값은 다음 녹화부터 적용된다.
const fs = require('fs');
const path = require('path');

const DEFAULTS = {
  resolution: 'source', // 'source' | 1080 | 720 (짧은 변 기준)
  fps: 30, // 30 | 60
  systemAudio: true,
  mic: false,
  micDeviceId: 'default',
  countdown: true,
  timeLimitMinutes: 0, // 0 = 제한 없음
  pauseOnLock: true,
  showPanel: true,
  autoUpdate: true,
  saveDir: '', // 비어 있으면 동영상/BaroRec
  lastSourceId: '',
  drawTool: 'pen', // pen | highlighter | line | arrow | rect | ellipse
  drawColor: '#FF3B5C',
  drawWidth: 4,
};

const TIME_LIMIT_CHOICES = [0, 5, 10, 30, 60];

class Settings {
  constructor(dir) {
    this.file = path.join(dir, 'settings.json');
    this.values = { ...DEFAULTS };
    try {
      const saved = JSON.parse(fs.readFileSync(this.file, 'utf8'));
      for (const key of Object.keys(DEFAULTS)) {
        if (key in saved && typeof saved[key] === typeof DEFAULTS[key]) this.values[key] = saved[key];
        else if (key === 'resolution' && (saved[key] === 1080 || saved[key] === 720)) this.values[key] = saved[key];
      }
    } catch (_) {
      // 처음 실행이거나 파일이 깨졌으면 기본값
    }
    this.sanitize();
  }

  sanitize() {
    const v = this.values;
    if (![30, 60].includes(v.fps)) v.fps = 30;
    if (!['source', 1080, 720].includes(v.resolution)) v.resolution = 'source';
    if (!TIME_LIMIT_CHOICES.includes(v.timeLimitMinutes)) v.timeLimitMinutes = 0;
    if (![2, 4, 8].includes(v.drawWidth)) v.drawWidth = 4;
    if (!['pen', 'highlighter', 'line', 'arrow', 'rect', 'ellipse'].includes(v.drawTool)) v.drawTool = 'pen';
  }

  get() {
    return { ...this.values };
  }

  set(patch) {
    for (const [key, value] of Object.entries(patch || {})) {
      if (!(key in DEFAULTS)) continue;
      if (key === 'resolution' ? ['source', 1080, 720].includes(value) : typeof value === typeof DEFAULTS[key]) {
        this.values[key] = value;
      }
    }
    this.sanitize();
    try {
      fs.mkdirSync(path.dirname(this.file), { recursive: true });
      fs.writeFileSync(this.file, JSON.stringify(this.values, null, 2));
    } catch (_) {}
    return this.get();
  }
}

module.exports = { Settings, DEFAULTS, TIME_LIMIT_CHOICES };
