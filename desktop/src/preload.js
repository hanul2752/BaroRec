'use strict';
// 화면(렌더러)과 메인 프로세스 사이의 안전한 연결
const { contextBridge, ipcRenderer } = require('electron');

const on = (channel) => (cb) => {
  const handler = (_e, payload) => cb(payload);
  ipcRenderer.on(channel, handler);
  return () => ipcRenderer.removeListener(channel, handler);
};

contextBridge.exposeInMainWorld('baro', {
  info: () => ipcRenderer.invoke('app:info'),
  settings: {
    get: () => ipcRenderer.invoke('settings:get'),
    set: (patch) => ipcRenderer.invoke('settings:set', patch),
    chooseFolder: () => ipcRenderer.invoke('settings:chooseFolder'),
    onChange: on('settings'),
  },
  sources: () => ipcRenderer.invoke('sources:list'),
  region: {
    select: (displayId) => ipcRenderer.invoke('region:select', displayId),
    primaryDisplay: () => ipcRenderer.invoke('displays:primary'),
    onInit: on('region:init'),
    done: (rect) => ipcRenderer.send('region:done', rect),
  },
  rec: {
    start: (sourceId) => ipcRenderer.invoke('rec:start', sourceId),
    stop: () => ipcRenderer.invoke('rec:stop'),
    togglePause: () => ipcRenderer.invoke('rec:togglePause'),
    capture: () => ipcRenderer.invoke('rec:capture'),
    state: () => ipcRenderer.invoke('rec:state'),
    onState: on('state'),
    onSaved: on('saved'),
  },
  onToast: on('toast'),
  lib: {
    list: () => ipcRenderer.invoke('lib:list'),
    info: (file) => ipcRenderer.invoke('lib:info', file),
    thumb: (file) => ipcRenderer.invoke('lib:thumb', file),
    open: (file) => ipcRenderer.invoke('lib:open', file),
    reveal: (file) => ipcRenderer.invoke('lib:reveal', file),
    openFolder: () => ipcRenderer.invoke('lib:openFolder'),
    remove: (file) => ipcRenderer.invoke('lib:delete', file),
    importFile: () => ipcRenderer.invoke('lib:import'),
    trim: (args) => ipcRenderer.invoke('lib:trim', args),
    compress: (args) => ipcRenderer.invoke('lib:compress', args),
    gif: (args) => ipcRenderer.invoke('lib:gif', args),
    cancel: (id) => ipcRenderer.invoke('job:cancel', id),
    onProgress: on('job:progress'),
  },
  update: {
    state: () => ipcRenderer.invoke('update:state'),
    check: () => ipcRenderer.invoke('update:check'),
    download: () => ipcRenderer.invoke('update:download'),
    install: () => ipcRenderer.invoke('update:install'),
    onChange: on('update'),
  },
  openExternal: (url) => ipcRenderer.invoke('shell:openExternal', url),

  // 녹화 창 전용
  recorder: {
    onBegin: on('rec:begin'),
    onPause: on('rec:pause'),
    onResume: on('rec:resume'),
    onStop: on('rec:stop'),
    onCapture: on('rec:capture'),
    chunk: (buf) => ipcRenderer.send('rec:chunk', buf),
    stopped: (info) => ipcRenderer.send('rec:stopped', info),
    failed: (message) => ipcRenderer.send('rec:failed', message),
    ended: () => ipcRenderer.send('rec:ended'),
    captured: (dataUrl) => ipcRenderer.send('rec:captured', dataUrl),
    secure: () => ipcRenderer.send('rec:secure'),
    secureCleared: () => ipcRenderer.send('rec:secureCleared'),
  },

  // 플로팅 패널·그리기 오버레이
  panel: {
    resize: (size) => ipcRenderer.send('panel:resize', size),
    move: (delta) => ipcRenderer.send('panel:move', delta),
    draw: (cmd) => ipcRenderer.send('draw:command', cmd),
  },
  overlay: {
    onInteractive: on('overlay:interactive'),
    onCommand: on('overlay:command'),
    onClear: on('overlay:clear'),
    onRegion: on('overlay:region'),
    region: () => ipcRenderer.invoke('overlay:region'),
    ctrl: (down) => ipcRenderer.send('overlay:ctrl', down),
  },
});
