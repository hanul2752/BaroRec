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
  lastSourceId: '', // 전체 화면 모드에서 고른 화면
  lastWindowId: '', // 프로그램 모드에서 고른 창
  captureMode: 'screen', // screen | region | window
  // 영역 지정: 화면(display) id와 그 화면 안의 위치·크기 (DIP)
  regionDisplay: '',
  regionX: 0,
  regionY: 0,
  regionW: 0,
  regionH: 0,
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
    if (!['screen', 'region', 'window'].includes(v.captureMode)) v.captureMode = 'screen';
    for (const k of ['regionX', 'regionY', 'regionW', 'regionH']) v[k] = Math.max(0, Math.round(Number(v[k]) || 0));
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
