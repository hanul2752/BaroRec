'use strict';
// 바로녹화 PC 버전 — 메인 프로세스
const {
  app, BrowserWindow, ipcMain, desktopCapturer, screen, shell, dialog, Tray, Menu,
  globalShortcut, powerMonitor, Notification, nativeImage, net,
} = require('electron');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { Settings, TIME_LIMIT_CHOICES } = require('./settings');
const ff = require('./ffmpeg');
const { Updater } = require('./updater');

const IS_TEST = process.env.BAROREC_TEST === '1';
if (process.platform === 'linux') {
  // 개발·테스트용(리눅스 가상 화면). Windows 배포본에는 영향 없음.
  app.commandLine.appendSwitch('ozone-platform', 'x11');
  app.commandLine.appendSwitch('disable-features', 'WebRtcPipeWireCapturer');
}
if (process.env.BAROREC_USER_DATA) app.setPath('userData', process.env.BAROREC_USER_DATA);

if (!IS_TEST && !app.requestSingleInstanceLock()) {
  app.quit();
}

const RENDERER = path.join(__dirname, 'renderer');
const MIN_FREE_BYTES = 500 * 1024 * 1024;
const HOTKEYS = {
  toggle: 'Alt+F9',
  pause: 'Alt+F10',
  capture: 'Alt+F11',
  clearDrawing: 'Alt+F12',
};

let settings;
let updater;
let mainWin = null;
let recWin = null;
let panelWin = null;
let overlayWin = null;
let regionWin = null;
let tray = null;
let quitting = false;
let hook = null; // uiohook (Ctrl 감지)

// 녹화 상태
const rec = {
  phase: 'idle', // idle | countdown | recording | paused | saving
  countdown: 0,
  startedAt: 0,
  pausedAt: 0,
  pausedTotal: 0,
  tempFile: '',
  stream: null,
  sourceId: '',
  sourceName: '',
  displayId: 0,
  mode: 'screen', // screen | region | window
  crop: null, // 영역 지정: { x, y, w, h, displayW, displayH } (DIP, 화면 기준)
  autoPaused: false,
  secureNotified: false,
  timers: [],
  message: '',
};

// region 유틸

function elapsedMs() {
  if (rec.phase === 'recording') return Date.now() - rec.startedAt - rec.pausedTotal;
  if (rec.phase === 'paused' || rec.phase === 'saving') return (rec.pausedAt || Date.now()) - rec.startedAt - rec.pausedTotal;
  return 0;
}

function publicState() {
  return {
    phase: rec.phase,
    countdown: rec.countdown,
    elapsedMs: elapsedMs(),
    sourceName: rec.sourceName,
    mode: rec.mode,
    timeLimitMinutes: settings ? settings.get().timeLimitMinutes : 0,
  };
}

function broadcast(channel, payload) {
  for (const w of [mainWin, recWin, panelWin, overlayWin]) {
    if (w && !w.isDestroyed()) w.webContents.send(channel, payload);
  }
}

function pushState() {
  broadcast('state', publicState());
  updateTray();
}

function stamp() {
  const d = new Date();
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

function videoDir() {
  const dir = settings.get().saveDir || path.join(app.getPath('videos'), 'BaroRec');
  fs.mkdirSync(dir, { recursive: true });
  return dir;
}

function pictureDir() {
  const dir = path.join(app.getPath('pictures'), 'BaroRec');
  fs.mkdirSync(dir, { recursive: true });
  return dir;
}

function uniquePath(dir, base, ext) {
  let p = path.join(dir, base + ext);
  let i = 2;
  while (fs.existsSync(p)) p = path.join(dir, `${base}_${i++}${ext}`);
  return p;
}

function notify(title, body, onClick) {
  if (IS_TEST || !Notification.isSupported()) return;
  const n = new Notification({ title, body, silent: true });
  if (onClick) n.on('click', onClick);
  n.show();
}

function toast(message) {
  broadcast('toast', message);
}

async function freeBytes(dir) {
  try {
    const s = await fs.promises.statfs(dir);
    return s.bavail * s.bsize;
  } catch (_) {
    return Number.MAX_SAFE_INTEGER;
  }
}

/** 화면 목록. 시스템이 막 준비되는 중에는 빈 목록이 올 수 있어 몇 번 다시 묻는다. */
async function getSources(opts) {
  for (let i = 0; i < 10; i++) {
    const list = await desktopCapturer.getSources(opts);
    if (list.length > 0) return list;
    await new Promise((r) => setTimeout(r, 400));
  }
  return [];
}

function appIcon() {
  return nativeImage.createFromPath(path.join(__dirname, '..', 'build', 'icon.png'));
}

// endregion

// region 창

function createMainWindow() {
  mainWin = new BrowserWindow({
    width: 1080,
    height: 720,
    minWidth: 860,
    minHeight: 600,
    show: false,
    backgroundColor: '#0B0C10',
    title: '바로녹화',
    icon: appIcon(),
    autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: false },
  });
  mainWin.removeMenu();
  mainWin.loadFile(path.join(RENDERER, 'index.html'));
  mainWin.once('ready-to-show', () => {
    mainWin.show();
  });
  mainWin.on('close', (e) => {
    // 녹화 중에는 창만 숨기고 트레이에서 계속 녹화한다.
    if (!quitting && rec.phase !== 'idle') {
      e.preventDefault();
      mainWin.hide();
      notify('바로녹화', '녹화를 계속합니다. 트레이 아이콘이나 Alt+F9로 끝낼 수 있습니다.');
    }
  });
  mainWin.on('closed', () => {
    mainWin = null;
    if (!quitting && rec.phase === 'idle') app.quit();
  });
}

function createRecorderWindow() {
  recWin = new BrowserWindow({
    show: false,
    width: 320,
    height: 240,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: false, backgroundThrottling: false },
  });
  recWin.loadFile(path.join(RENDERER, 'recorder.html'));
  recWin.on('closed', () => (recWin = null));
}

function targetDisplay() {
  const displays = screen.getAllDisplays();
  if (rec.displayId) {
    const d = displays.find((x) => String(x.id) === String(rec.displayId));
    if (d) return d;
  }
  return screen.getDisplayNearestPoint(screen.getCursorScreenPoint());
}

function createPanel() {
  if (!settings.get().showPanel || (panelWin && !panelWin.isDestroyed())) return;
  const d = targetDisplay();
  // 영역 녹화면 영역 바깥(위 또는 아래)에 둔다.
  let px = Math.round(d.workArea.x + d.workArea.width / 2 - 210);
  let py = d.workArea.y + 16;
  if (rec.mode === 'region' && rec.crop) {
    const top = d.bounds.y + rec.crop.y;
    const bottom = top + rec.crop.h;
    px = Math.round(d.bounds.x + rec.crop.x + rec.crop.w / 2 - 210);
    px = Math.max(d.workArea.x + 8, Math.min(px, d.workArea.x + d.workArea.width - 428));
    if (top - 80 >= d.workArea.y) py = top - 80;
    else if (bottom + 80 <= d.workArea.y + d.workArea.height) py = bottom + 12;
  }
  panelWin = new BrowserWindow({
    width: 420,
    height: 64,
    x: px,
    y: py,
    frame: false,
    transparent: true,
    resizable: false,
    alwaysOnTop: true,
    skipTaskbar: true,
    focusable: true,
    hasShadow: false,
    show: false,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: false },
  });
  panelWin.setAlwaysOnTop(true, 'screen-saver');
  // 제어 패널은 녹화 영상에 찍히지 않게 한다 (Windows 10 2004 이상).
  panelWin.setContentProtection(true);
  panelWin.loadFile(path.join(RENDERER, 'panel.html'));
  panelWin.once('ready-to-show', () => panelWin && panelWin.showInactive());
  panelWin.on('closed', () => (panelWin = null));
}

function createOverlay() {
  if (overlayWin && !overlayWin.isDestroyed()) return;
  const d = targetDisplay();
  overlayWin = new BrowserWindow({
    x: d.bounds.x,
    y: d.bounds.y,
    width: d.bounds.width,
    height: d.bounds.height,
    frame: false,
    transparent: true,
    resizable: false,
    movable: false,
    alwaysOnTop: true,
    skipTaskbar: true,
    focusable: false,
    hasShadow: false,
    enableLargerThanScreen: true,
    show: false,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: false, backgroundThrottling: false },
  });
  overlayWin.setAlwaysOnTop(true, 'screen-saver');
  overlayWin.setIgnoreMouseEvents(true, { forward: true });
  overlayWin.loadFile(path.join(RENDERER, 'overlay.html'));
  overlayWin.once('ready-to-show', () => {
    if (!overlayWin) return;
    overlayWin.setBounds(d.bounds);
    overlayWin.showInactive();
    // 영역 녹화: 영역 바깥을 살짝 어둡게 하고 테두리를 그린다 (영역 바깥이라 녹화되지 않음).
    overlayWin.webContents.send('overlay:region', rec.mode === 'region' ? rec.crop : null);
  });
  overlayWin.on('closed', () => (overlayWin = null));
}

function closeRecordingWindows() {
  stopHook();
  if (panelWin && !panelWin.isDestroyed()) panelWin.destroy();
  if (overlayWin && !overlayWin.isDestroyed()) overlayWin.destroy();
  panelWin = null;
  overlayWin = null;
}

// endregion

// region Ctrl 감지 (그리기)

let overlayInteractive = false;

function setOverlayInteractive(on) {
  // 프로그램(창) 녹화는 그 창만 찍히므로 그리기가 녹화되지 않는다 → 그리기를 받지 않는다.
  if (on && rec.mode === 'window') return;
  if (!overlayWin || overlayWin.isDestroyed() || overlayInteractive === on) return;
  overlayInteractive = on;
  if (on) overlayWin.setIgnoreMouseEvents(false);
  else overlayWin.setIgnoreMouseEvents(true, { forward: true });
  overlayWin.webContents.send('overlay:interactive', on);
}

function startHook() {
  if (hook || IS_TEST) return;
  try {
    const { uIOhook, UiohookKey } = require('uiohook-napi');
    const ctrlKeys = new Set([UiohookKey.Ctrl, UiohookKey.CtrlRight]);
    uIOhook.on('keydown', (e) => {
      if (ctrlKeys.has(e.keycode)) setOverlayInteractive(true);
    });
    uIOhook.on('keyup', (e) => {
      if (ctrlKeys.has(e.keycode)) setOverlayInteractive(false);
    });
    uIOhook.start();
    hook = uIOhook;
  } catch (e) {
    // 전역 키 감지를 못 쓰면 오버레이가 마우스 이동의 Ctrl 상태로 판단한다.
    hook = null;
  }
}

function stopHook() {
  if (!hook) return;
  try {
    hook.removeAllListeners('keydown');
    hook.removeAllListeners('keyup');
    hook.stop();
  } catch (_) {}
  hook = null;
  overlayInteractive = false;
}

// endregion

// region 녹화 흐름

function clearTimers() {
  rec.timers.forEach((t) => clearInterval(t));
  rec.timers = [];
}

/** 녹화 방식(전체 화면 / 영역 / 프로그램)에 맞는 캡처 대상을 정한다. */
async function resolveTarget(requestedId) {
  let s = settings.get();
  const mode = s.captureMode;
  const sources = await getSources({ types: ['screen', 'window'], thumbnailSize: { width: 0, height: 0 } });
  const screens = sources.filter((x) => x.id.startsWith('screen:'));
  if (mode === 'window') {
    const want = requestedId && !requestedId.startsWith('screen:') ? requestedId : s.lastWindowId;
    const source = sources.find((x) => x.id === want && !x.id.startsWith('screen:'));
    if (!source) {
      toast('녹화할 프로그램 창을 찾을 수 없습니다. 녹화 탭에서 프로그램을 골라 주세요.');
      showMain();
      return null;
    }
    settings.set({ lastWindowId: source.id });
    return { source, mode, crop: null, displayId: '' };
  }
  if (mode === 'region') {
    if (!s.regionW || !s.regionH) {
      const picked = await selectRegion(s.regionDisplay || String(screen.getPrimaryDisplay().id));
      if (!picked) return null;
      s = settings.get();
    }
    const displays = screen.getAllDisplays();
    const display = displays.find((d) => String(d.id) === String(s.regionDisplay)) || screen.getPrimaryDisplay();
    const source = screens.find((x) => String(x.display_id) === String(display.id)) || screens[0];
    if (!source) {
      toast('녹화할 화면을 찾을 수 없습니다.');
      return null;
    }
    const b = display.bounds;
    const x = Math.min(s.regionX, b.width - 16);
    const y = Math.min(s.regionY, b.height - 16);
    const crop = { x, y, w: Math.min(s.regionW, b.width - x), h: Math.min(s.regionH, b.height - y), displayW: b.width, displayH: b.height };
    return { source, mode, crop, displayId: display.id };
  }
  const source = screens.find((x) => x.id === requestedId) || screens.find((x) => x.id === s.lastSourceId) || screens[0];
  if (!source) {
    toast('녹화할 화면을 찾을 수 없습니다.');
    return null;
  }
  settings.set({ lastSourceId: source.id });
  return { source, mode: 'screen', crop: null, displayId: source.display_id || '' };
}

/** 화면 위에서 드래그로 녹화 영역을 고른다. 고르면 설정에 저장하고 영역을, 취소하면 null을 돌려준다. */
function selectRegion(displayId) {
  if (regionWin && !regionWin.isDestroyed()) {
    regionWin.focus();
    return Promise.resolve(null);
  }
  const displays = screen.getAllDisplays();
  const d = displays.find((x) => String(x.id) === String(displayId)) || screen.getPrimaryDisplay();
  const s = settings.get();
  const initial = String(s.regionDisplay) === String(d.id) && s.regionW > 0 ? { x: s.regionX, y: s.regionY, w: s.regionW, h: s.regionH } : null;
  const mainVisible = mainWin && !mainWin.isDestroyed() && mainWin.isVisible();
  if (mainVisible) mainWin.hide();
  return new Promise((resolve) => {
    regionWin = new BrowserWindow({
      x: d.bounds.x, y: d.bounds.y, width: d.bounds.width, height: d.bounds.height,
      frame: false, transparent: true, resizable: false, movable: false, alwaysOnTop: true,
      skipTaskbar: true, hasShadow: false, enableLargerThanScreen: true, show: false,
      webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: false },
    });
    regionWin.setAlwaysOnTop(true, 'screen-saver');
    regionWin.setContentProtection(true);
    regionWin.loadFile(path.join(RENDERER, 'region.html'));
    regionWin.once('ready-to-show', () => {
      if (!regionWin) return;
      regionWin.setBounds(d.bounds);
      regionWin.show();
      regionWin.focus();
      regionWin.webContents.send('region:init', { initial, width: d.bounds.width, height: d.bounds.height });
    });
    let done = false;
    const finish = (rect) => {
      if (done) return;
      done = true;
      ipcMain.removeListener('region:done', onDone);
      if (rect) {
        settings.set({ regionDisplay: String(d.id), regionX: rect.x, regionY: rect.y, regionW: rect.w, regionH: rect.h, captureMode: 'region' });
        broadcast('settings', settings.get());
      }
      if (regionWin && !regionWin.isDestroyed()) regionWin.destroy();
      regionWin = null;
      if (mainVisible && mainWin && !mainWin.isDestroyed()) mainWin.show();
      resolve(rect || null);
    };
    const onDone = (e, rect) => {
      if (!regionWin || e.sender !== regionWin.webContents) return;
      const ok = rect && rect.w >= 32 && rect.h >= 32;
      finish(ok ? { x: Math.round(rect.x), y: Math.round(rect.y), w: Math.round(rect.w), h: Math.round(rect.h) } : null);
    };
    ipcMain.on('region:done', onDone);
    regionWin.on('closed', () => finish(null));
  });
}

async function startRecording(sourceId) {
  if (rec.phase !== 'idle') return { ok: false, reason: 'busy' };
  const s = settings.get();
  const dir = videoDir();
  if ((await freeBytes(dir)) < MIN_FREE_BYTES) {
    toast('저장 공간을 500MB 이상 확보해 주세요.');
    return { ok: false, reason: 'space' };
  }
  const target = await resolveTarget(sourceId);
  if (!target) return { ok: false, reason: 'source' };
  const { source, mode, crop, displayId } = target;
  rec.sourceId = source.id;
  rec.sourceName = mode === 'region' ? `영역 ${crop.w}×${crop.h}` : source.name;
  rec.mode = mode;
  rec.crop = crop;
  rec.displayId = displayId;
  rec.secureNotified = false;
  rec.autoPaused = false;
  rec.tempFile = path.join(os.tmpdir(), `barorec_${process.pid}_${Date.now()}.webm`);
  rec.stream = fs.createWriteStream(rec.tempFile);

  createOverlay();
  createPanel();
  startHook();

  if (s.countdown && !IS_TEST) {
    rec.phase = 'countdown';
    rec.countdown = 3;
    pushState();
    const t = setInterval(() => {
      if (rec.phase !== 'countdown') return clearInterval(t);
      rec.countdown -= 1;
      if (rec.countdown <= 0) {
        clearInterval(t);
        rec.countdown = 0;
        beginCapture();
      } else {
        pushState();
      }
    }, 1000);
    rec.timers.push(t);
  } else {
    beginCapture();
  }
  return { ok: true };
}

function beginCapture() {
  const s = settings.get();
  rec.phase = 'recording';
  rec.startedAt = Date.now();
  rec.pausedAt = 0;
  rec.pausedTotal = 0;
  pushState();
  recWin.webContents.send('rec:begin', {
    sourceId: rec.sourceId,
    isScreen: rec.sourceId.startsWith('screen:'),
    resolution: s.resolution,
    fps: s.fps,
    systemAudio: s.systemAudio,
    mic: s.mic,
    micDeviceId: s.micDeviceId,
    crop: rec.crop,
  });
  // 1초마다: 시간 제한, 저장 공간
  const t = setInterval(async () => {
    if (rec.phase !== 'recording' && rec.phase !== 'paused') return;
    const limit = settings.get().timeLimitMinutes;
    if (limit > 0 && elapsedMs() >= limit * 60000) {
      stopRecording(`설정한 녹화 시간(${limit}분)이 지나 저장했습니다.`);
      return;
    }
    if ((await freeBytes(videoDir())) < MIN_FREE_BYTES / 2) stopRecording('저장 공간이 부족하여 녹화를 종료했습니다.');
  }, 1000);
  rec.timers.push(t);
}

function cancelRecording() {
  if (rec.phase !== 'countdown') return;
  clearTimers();
  rec.phase = 'idle';
  try {
    rec.stream && rec.stream.destroy();
    fs.unlinkSync(rec.tempFile);
  } catch (_) {}
  rec.stream = null;
  closeRecordingWindows();
  pushState();
  toast('녹화를 취소했습니다.');
}

function togglePause(auto = false) {
  if (rec.phase === 'recording') {
    rec.phase = 'paused';
    rec.pausedAt = Date.now();
    rec.autoPaused = auto;
    recWin.webContents.send('rec:pause');
  } else if (rec.phase === 'paused') {
    rec.pausedTotal += Date.now() - rec.pausedAt;
    rec.pausedAt = 0;
    rec.phase = 'recording';
    rec.autoPaused = false;
    recWin.webContents.send('rec:resume');
  } else {
    return;
  }
  pushState();
}

function stopRecording(message) {
  if (rec.phase === 'countdown') return cancelRecording();
  if (rec.phase !== 'recording' && rec.phase !== 'paused') return;
  if (rec.phase === 'recording') rec.pausedAt = Date.now();
  rec.phase = 'saving';
  rec.message = message || '';
  clearTimers();
  closeRecordingWindows();
  pushState();
  recWin.webContents.send('rec:stop');
}

/** 녹화 창이 마지막 데이터까지 보낸 뒤 호출: MP4로 바꿔 저장한다. */
async function finishRecording({ mimeType, error } = {}) {
  const temp = rec.tempFile;
  await new Promise((r) => (rec.stream ? rec.stream.end(r) : r()));
  rec.stream = null;
  let saved = '';
  try {
    const size = fs.existsSync(temp) ? fs.statSync(temp).size : 0;
    if (error || size < 1024) throw new Error(error || 'empty');
    const base = `BaroRec_${stamp()}`;
    const out = uniquePath(videoDir(), base, '.mp4');
    try {
      await ff.toMp4(temp, out, { videoCodec: /h264|avc1/i.test(mimeType || '') ? 'h264' : 'other' });
      saved = out;
      fs.unlinkSync(temp);
    } catch (e) {
      // 변환에 실패하면 원래 녹화(WebM)라도 남긴다.
      const keep = uniquePath(videoDir(), base, '.webm');
      fs.copyFileSync(temp, keep);
      fs.unlinkSync(temp);
      saved = keep;
    }
  } catch (e) {
    try {
      fs.unlinkSync(temp);
    } catch (_) {}
  }
  rec.phase = 'idle';
  rec.countdown = 0;
  pushState();
  if (saved) {
    const msg = rec.message || '녹화를 저장했습니다.';
    toast(msg);
    broadcast('saved', { path: saved });
    notify('바로녹화', `${msg}\n${path.basename(saved)}`, () => shell.showItemInFolder(saved));
  } else {
    toast(error ? `녹화를 시작하지 못했습니다: ${error}` : '녹화가 종료되었습니다. 저장 가능한 영상이 없습니다.');
  }
  rec.message = '';
  if (!mainWin && !quitting) app.quit();
}

async function saveCapture(dataUrl) {
  try {
    const b64 = String(dataUrl).replace(/^data:image\/png;base64,/, '');
    const out = uniquePath(pictureDir(), `BaroRec_${stamp()}`, '.png');
    await fs.promises.writeFile(out, Buffer.from(b64, 'base64'));
    toast('캡처를 저장했습니다.');
    notify('바로녹화', `캡처를 저장했습니다.\n${path.basename(out)}`, () => shell.showItemInFolder(out));
    return out;
  } catch (e) {
    toast('캡처하지 못했습니다.');
    return '';
  }
}

// endregion

// region 트레이·단축키·전원

function updateTray() {
  if (!tray) return;
  const active = rec.phase !== 'idle';
  tray.setToolTip(active ? `바로녹화 · ${rec.phase === 'paused' ? '일시정지' : '녹화 중'}` : '바로녹화');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: active ? '녹화 종료·저장 (Alt+F9)' : '녹화 시작 (Alt+F9)', click: () => (active ? stopRecording() : startRecording('')) },
    { label: rec.phase === 'paused' ? '다시 시작 (Alt+F10)' : '일시정지 (Alt+F10)', enabled: rec.phase === 'recording' || rec.phase === 'paused', click: () => togglePause() },
    { label: '캡처 (Alt+F11)', enabled: rec.phase === 'recording' || rec.phase === 'paused', click: () => recWin && recWin.webContents.send('rec:capture') },
    { type: 'separator' },
    { label: '창 열기', click: showMain },
    { label: '끝내기', click: () => { quitting = true; if (rec.phase !== 'idle') stopRecording(); else app.quit(); } },
  ]));
}

function showMain() {
  if (!mainWin) createMainWindow();
  mainWin.show();
  mainWin.focus();
}

function registerShortcuts() {
  const reg = (accel, fn) => {
    try {
      globalShortcut.register(accel, fn);
    } catch (_) {}
  };
  reg(HOTKEYS.toggle, () => (rec.phase === 'idle' ? startRecording('') : stopRecording()));
  reg(HOTKEYS.pause, () => togglePause());
  reg(HOTKEYS.capture, () => recWin && (rec.phase === 'recording' || rec.phase === 'paused') && recWin.webContents.send('rec:capture'));
  reg(HOTKEYS.clearDrawing, () => overlayWin && overlayWin.webContents.send('overlay:clear'));
}

function watchPower() {
  const pause = () => {
    if (rec.phase === 'recording' && settings.get().pauseOnLock) togglePause(true);
  };
  const resume = () => {
    if (rec.phase === 'paused' && rec.autoPaused) {
      togglePause();
      toast('녹화를 다시 시작했습니다.');
    }
  };
  powerMonitor.on('lock-screen', pause);
  powerMonitor.on('suspend', pause);
  powerMonitor.on('unlock-screen', resume);
}

// endregion

// region 내 영상

const VIDEO_EXT = new Set(['.mp4', '.webm', '.mkv', '.mov']);

async function listVideos() {
  const dir = videoDir();
  let names = [];
  try {
    names = await fs.promises.readdir(dir);
  } catch (_) {}
  const items = [];
  for (const name of names) {
    if (!VIDEO_EXT.has(path.extname(name).toLowerCase())) continue;
    const full = path.join(dir, name);
    try {
      const st = await fs.promises.stat(full);
      if (st.isFile()) items.push({ path: full, name, size: st.size, mtime: st.mtimeMs });
    } catch (_) {}
  }
  items.sort((a, b) => b.mtime - a.mtime);
  return items;
}

const infoCache = new Map();
async function videoInfo(file) {
  const st = await fs.promises.stat(file);
  const key = file + ':' + st.mtimeMs;
  if (infoCache.has(key)) return infoCache.get(key);
  const info = await ff.probe(file);
  infoCache.set(key, info);
  return info;
}

async function thumbnailFor(file) {
  const st = await fs.promises.stat(file);
  const dir = path.join(app.getPath('userData'), 'thumbs');
  fs.mkdirSync(dir, { recursive: true });
  const name = crypto.createHash('sha1').update(file + ':' + st.mtimeMs).digest('hex') + '.jpg';
  const out = path.join(dir, name);
  if (!fs.existsSync(out)) {
    const info = await videoInfo(file);
    await ff.thumbnail(file, out, Math.min(1, (info.duration || 1) / 2));
  }
  return 'data:image/jpeg;base64,' + (await fs.promises.readFile(out)).toString('base64');
}

// 오래 걸리는 작업(용량 줄이기, GIF)은 하나씩, 취소할 수 있게
const jobs = new Map();
async function runJob(id, fn) {
  const controller = new AbortController();
  jobs.set(id, controller);
  try {
    return await fn(controller.signal, (p) => mainWin && mainWin.webContents.send('job:progress', { id, progress: p }));
  } finally {
    jobs.delete(id);
  }
}

// endregion

// region IPC

function registerIpc() {
  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    platform: process.platform,
    hotkeys: HOTKEYS,
    timeLimitChoices: TIME_LIMIT_CHOICES,
    videoDir: videoDir(),
    pictureDir: pictureDir(),
  }));
  ipcMain.handle('settings:get', () => settings.get());
  ipcMain.handle('settings:set', (_e, patch) => {
    const v = settings.set(patch);
    broadcast('settings', v);
    return v;
  });
  ipcMain.handle('settings:chooseFolder', async () => {
    const r = await dialog.showOpenDialog(mainWin, { properties: ['openDirectory', 'createDirectory'], defaultPath: videoDir() });
    if (r.canceled || !r.filePaths[0]) return settings.get();
    return settings.set({ saveDir: r.filePaths[0] });
  });

  ipcMain.handle('sources:list', async () => {
    const sources = await getSources({ types: ['screen', 'window'], thumbnailSize: { width: 320, height: 180 }, fetchWindowIcons: false });
    const own = new Set([mainWin, panelWin, overlayWin, recWin].filter(Boolean).map((w) => w.getMediaSourceId()));
    return sources
      .filter((s) => !own.has(s.id) && s.name !== '바로녹화')
      .map((s) => ({ id: s.id, name: s.name, isScreen: s.id.startsWith('screen:'), displayId: String(s.display_id || ''),
        thumbnail: s.thumbnail.isEmpty() ? '' : s.thumbnail.toDataURL() }));
  });
  ipcMain.handle('region:select', (_e, displayId) => selectRegion(displayId || settings.get().regionDisplay || String(screen.getPrimaryDisplay().id)));
  ipcMain.handle('displays:primary', () => String(screen.getPrimaryDisplay().id));
  ipcMain.handle('overlay:region', () => (rec.mode === 'region' && rec.phase !== 'idle' ? rec.crop : null));

  ipcMain.handle('rec:start', (_e, sourceId) => startRecording(sourceId));
  ipcMain.handle('rec:stop', () => stopRecording());
  ipcMain.handle('rec:togglePause', () => togglePause());
  ipcMain.handle('rec:capture', () => recWin && recWin.webContents.send('rec:capture'));
  ipcMain.handle('rec:state', () => publicState());

  // 녹화 창 → 메인
  ipcMain.on('rec:chunk', (_e, buf) => {
    if (rec.stream) rec.stream.write(Buffer.from(buf));
  });
  ipcMain.on('rec:stopped', (_e, info) => finishRecording(info));
  ipcMain.on('rec:failed', (_e, message) => {
    if (rec.phase === 'recording' || rec.phase === 'paused') {
      rec.phase = 'saving';
      clearTimers();
      closeRecordingWindows();
      pushState();
    }
    finishRecording({ error: message });
  });
  ipcMain.on('rec:ended', () => stopRecording('녹화 대상 화면이 닫혀서 저장했습니다.'));
  ipcMain.on('rec:captured', (_e, dataUrl) => saveCapture(dataUrl));
  ipcMain.on('rec:secure', () => {
    if (rec.secureNotified) return;
    rec.secureNotified = true;
    const msg = '화면이 검게 녹화되고 있습니다. 녹화 방지(보호된) 콘텐츠는 Windows 정책상 녹화할 수 없습니다.';
    toast(msg);
    notify('바로녹화', msg);
  });
  ipcMain.on('rec:secureCleared', () => (rec.secureNotified = false));

  // 패널
  ipcMain.on('panel:resize', (_e, { width, height }) => {
    if (panelWin && !panelWin.isDestroyed()) {
      const b = panelWin.getBounds();
      panelWin.setBounds({ x: b.x, y: b.y, width: Math.round(width), height: Math.round(height) });
    }
  });
  ipcMain.on('panel:move', (_e, { dx, dy }) => {
    if (panelWin && !panelWin.isDestroyed()) {
      const b = panelWin.getBounds();
      panelWin.setBounds({ x: b.x + Math.round(dx), y: b.y + Math.round(dy), width: b.width, height: b.height });
    }
  });
  ipcMain.on('draw:command', (_e, cmd) => overlayWin && overlayWin.webContents.send('overlay:command', cmd));
  ipcMain.on('overlay:ctrl', (_e, down) => {
    // uiohook을 못 쓸 때의 대체 경로
    if (!hook) setOverlayInteractive(Boolean(down));
  });

  // 내 영상
  ipcMain.handle('lib:list', () => listVideos());
  ipcMain.handle('lib:info', (_e, file) => videoInfo(file));
  ipcMain.handle('lib:thumb', (_e, file) => thumbnailFor(file).catch(() => ''));
  ipcMain.handle('lib:open', (_e, file) => shell.openPath(file));
  ipcMain.handle('lib:reveal', (_e, file) => shell.showItemInFolder(file));
  ipcMain.handle('lib:openFolder', () => shell.openPath(videoDir()));
  ipcMain.handle('lib:delete', async (_e, file) => {
    try {
      await shell.trashItem(file);
      return true;
    } catch (_) {
      return false;
    }
  });
  ipcMain.handle('lib:import', async () => {
    const r = await dialog.showOpenDialog(mainWin, { properties: ['openFile'], filters: [{ name: '동영상', extensions: ['mp4', 'webm', 'mkv', 'mov'] }] });
    return r.canceled ? '' : r.filePaths[0];
  });
  ipcMain.handle('lib:trim', (_e, { id, file, start, end, overwrite }) => runJob(id || 'trim' + Date.now(), async (signal, onProgress) => {
    const ext = path.extname(file);
    const base = path.basename(file, ext);
    // 결과는 항상 MP4(H.264)
    const out = overwrite ? path.join(path.dirname(file), `.${base}.trim.mp4`) : uniquePath(path.dirname(file), base + '_edit', '.mp4');
    try {
      await ff.trim(file, out, start, end, { onProgress, signal });
    } catch (e) {
      try { fs.unlinkSync(out); } catch (_) {}
      throw e;
    }
    if (!overwrite) return out;
    const target = path.join(path.dirname(file), base + '.mp4');
    if (target !== file) {
      try { await shell.trashItem(file); } catch (_) { try { fs.unlinkSync(file); } catch (__) {} }
    }
    await fs.promises.rename(out, target);
    return target;
  }));
  ipcMain.handle('lib:compress', (_e, { id, file, preset }) => runJob(id, async (signal, onProgress) => {
    const info = await videoInfo(file);
    const ext = path.extname(file);
    const out = uniquePath(path.dirname(file), path.basename(file, ext) + '_small', '.mp4');
    try {
      await ff.compress(file, out, preset, { duration: info.duration, width: info.width, height: info.height, onProgress, signal });
    } catch (e) {
      try { fs.unlinkSync(out); } catch (_) {}
      throw e;
    }
    return { path: out, before: (await fs.promises.stat(file)).size, after: (await fs.promises.stat(out)).size };
  }));
  ipcMain.handle('lib:gif', (_e, { id, file, start, end }) => runJob(id, async (signal, onProgress) => {
    const info = await videoInfo(file);
    const out = uniquePath(pictureDir(), `BaroRec_${stamp()}`, '.gif');
    try {
      await ff.gif(file, out, start, end, { width: info.width, height: info.height, onProgress, signal });
    } catch (e) {
      try { fs.unlinkSync(out); } catch (_) {}
      throw e;
    }
    return { path: out, size: (await fs.promises.stat(out)).size };
  }));
  ipcMain.handle('job:cancel', (_e, id) => {
    const c = jobs.get(id);
    if (c) c.abort();
  });

  // 업데이트
  ipcMain.handle('update:state', () => updater.state);
  ipcMain.handle('update:check', () => updater.check({ download: true }));
  ipcMain.handle('update:download', () => updater.download());
  ipcMain.handle('update:install', () => {
    if (rec.phase !== 'idle') {
      toast('녹화 중에는 설치할 수 없습니다. 녹화를 마친 뒤 설치해 주세요.');
      return false;
    }
    return updater.install(() => {
      quitting = true;
      app.quit();
    });
  });
  ipcMain.handle('shell:openExternal', (_e, url) => {
    if (/^https:\/\/github\.com\//.test(url)) shell.openExternal(url);
  });
}

// endregion

app.on('second-instance', showMain);

app.whenReady().then(() => {
  settings = new Settings(app.getPath('userData'));
  updater = new Updater({
    fetch: (url, opts) => net.fetch(url, opts),
    version: app.getVersion(),
    store: app.getPath('userData'),
    onChange: (state) => broadcast('update', state),
  });
  registerIpc();
  createRecorderWindow();
  createMainWindow();
  if (!IS_TEST) {
    tray = new Tray(appIcon().resize({ width: 16, height: 16 }));
    tray.on('click', showMain);
    updateTray();
    registerShortcuts();
    watchPower();
    if (settings.get().autoUpdate) setTimeout(() => updater.autoCheck(), 5000);
  }
});

app.on('before-quit', () => {
  quitting = true;
});

app.on('will-quit', () => {
  globalShortcut.unregisterAll();
  stopHook();
});

app.on('window-all-closed', () => {
  if (rec.phase === 'idle') app.quit();
});

// 테스트용 내부 접근
module.exports = { rec, startRecording, stopRecording, togglePause };
