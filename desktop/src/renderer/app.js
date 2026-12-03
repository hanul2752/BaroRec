'use strict';
// 메인 화면: 녹화 / 내 영상 / 설정 / 도움말
(async () => {
  const $ = (s, el = document) => el.querySelector(s);
  const $$ = (s, el = document) => Array.from(el.querySelectorAll(s));
  const api = window.baro;
  const app = $('#app');

  // 아이콘 채우기
  const fillIcons = (root = document) => $$('[data-icon]', root).forEach((el) => {
    if (!el.dataset.filled) {
      el.insertAdjacentHTML('afterbegin', icon(el.dataset.icon));
      el.dataset.filled = '1';
    }
  });
  $('#btn-pause').innerHTML = icon('pause');
  $('#btn-capture').innerHTML = icon('camera');
  $('#btn-sources').innerHTML = icon('refresh');
  $('#btn-lib-refresh').innerHTML = icon('refresh');
  $('#trim-close').innerHTML = icon('close');
  fillIcons();

  const info = await api.info();
  let settings = await api.settings.get();
  let state = await api.rec.state();
  let selectedScreen = settings.lastSourceId;
  let selectedWindow = settings.lastWindowId;
  let sources = [];

  // region 공통

  let toastTimer = 0;
  function toast(message) {
    const t = $('#toast');
    t.textContent = message;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 3200);
  }
  api.onToast(toast);

  /** 간단한 대화상자. buttons: [{label, primary, value}] */
  function dialog({ title, message = '', body = null, buttons = [] }) {
    return new Promise((resolve) => {
      const m = $('#dialog-modal');
      $('#dlg-title').textContent = title;
      $('#dlg-message').textContent = message;
      $('#dlg-message').hidden = !message;
      const b = $('#dlg-body');
      b.innerHTML = '';
      if (body) b.appendChild(body);
      const btns = $('#dlg-buttons');
      btns.innerHTML = '';
      const close = (v) => {
        m.classList.remove('open');
        resolve(v);
      };
      for (const def of buttons) {
        const el = document.createElement('button');
        el.className = 'btn ' + (def.primary ? 'primary' : 'ghost');
        el.textContent = def.label;
        el.onclick = () => close(def.value);
        btns.appendChild(el);
      }
      m.dataset.close = '1';
      m.onclick = (e) => {
        if (e.target === m) close(null);
      };
      m.classList.add('open');
      dialog.close = close;
    });
  }

  function setTab(name) {
    $$('.nav').forEach((n) => n.classList.toggle('active', n.dataset.tab === name));
    $$('.page').forEach((p) => p.classList.toggle('active', p.id === 'page-' + name));
    if (name === 'library') loadLibrary();
    if (name === 'record') loadSources();
  }
  $$('.nav').forEach((n) => (n.onclick = () => setTab(n.dataset.tab)));

  $('#side-version').textContent = `버전 ${info.version}`;

  // endregion

  // region 녹화

  function renderState() {
    app.dataset.phase = state.phase;
    const p = state.phase;
    $('#rec-num').textContent = state.countdown || '';
    $('#status').textContent = {
      idle: '녹화 준비 완료', countdown: `${state.countdown}초 후 녹화 시작`, recording: '녹화 중', paused: '일시정지', saving: '저장 중…',
    }[p];
    $('#hint').textContent = {
      idle: '녹화할 화면을 고르고 버튼을 누르세요', countdown: '버튼을 누르면 취소합니다', recording: '버튼을 누르면 종료하고 저장합니다',
      paused: '버튼을 누르면 종료하고 저장합니다', saving: 'MP4로 저장하는 중입니다',
    }[p];
    $('#rec-btn').setAttribute('aria-label', p === 'idle' ? '녹화 시작' : p === 'countdown' ? '취소' : '종료·저장');
    $('#rec-btn').disabled = p === 'saving';
    $('#btn-pause').innerHTML = icon(p === 'paused' ? 'play' : 'pause');
    $('#pause-label').textContent = p === 'paused' ? '다시 시작' : '일시정지';
    $('#live').classList.toggle('on', p === 'recording' || p === 'paused');
    $('#live-text').textContent = p === 'paused' ? '일시정지' : '녹화 중';
    app.classList.toggle('locked', p !== 'idle');
    tick();
  }

  let tickBase = 0;
  let tickAt = 0;
  function tick() {
    tickBase = state.elapsedMs || 0;
    tickAt = performance.now();
  }
  setInterval(() => {
    const ms = state.phase === 'recording' ? tickBase + (performance.now() - tickAt) : state.elapsedMs || 0;
    $('#timer').textContent = fmt.clock(ms);
  }, 200);

  api.rec.onState((s) => {
    const was = state.phase;
    state = s;
    renderState();
    if (was !== 'idle' && s.phase === 'idle') loadLibrary();
  });

  $('#rec-btn').onclick = async () => {
    if (state.phase === 'idle') {
      const mode = settings.captureMode;
      if (mode === 'window' && !selectedWindow) {
        toast('녹화할 프로그램을 먼저 골라 주세요.');
        return;
      }
      // 전체 화면에서 고른 화면이 없으면 메인 프로세스가 주 화면을 고른다. 영역은 설정에 저장된 영역을 쓴다.
      await api.rec.start(mode === 'window' ? selectedWindow : mode === 'screen' ? selectedScreen || '' : '');
    } else {
      await api.rec.stop();
    }
  };
  $('#btn-pause').onclick = () => api.rec.togglePause();
  $('#btn-capture').onclick = () => api.rec.capture();

  function renderChips() {
    const res = settings.resolution === 'source' ? '원본' : settings.resolution + 'p';
    $('#chip-quality').innerHTML = `${icon('monitor')}${res} · ${settings.fps}fps`;
    $('#chip-system').innerHTML = `${icon('speaker')}시스템 소리`;
    $('#chip-system').classList.toggle('off', !settings.systemAudio);
    $('#chip-mic').innerHTML = `${icon(settings.mic ? 'mic' : 'micOff')}마이크`;
    $('#chip-mic').classList.toggle('off', !settings.mic);
    $('#chip-countdown').innerHTML = `${icon('timer')}${settings.countdown ? '3초' : '바로 시작'}`;
    $('#chip-countdown').classList.toggle('off', !settings.countdown);
  }
  const toggleSetting = async (key) => {
    settings = await api.settings.set({ [key]: !settings[key] });
    renderAllSettings();
  };
  $('#chip-quality').onclick = () => setTab('settings');
  $('#chip-system').onclick = () => toggleSetting('systemAudio');
  $('#chip-mic').onclick = () => toggleSetting('mic');
  $('#chip-countdown').onclick = () => toggleSetting('countdown');

  const MODE_NOTES = {
    screen: '모니터 화면 전체를 녹화합니다.',
    region: '화면에서 고른 부분만 녹화합니다. 녹화 중에는 영역 바깥이 살짝 어두워지고 테두리가 보이지만 영상에는 찍히지 않습니다.',
    window: '고른 프로그램 창만 녹화합니다. 다른 창에 가려져도 그 프로그램만 찍힙니다(창을 최소화하면 멈춥니다). 이 방식에서는 화면 그리기가 녹화되지 않습니다.',
  };

  function renderMode() {
    const mode = settings.captureMode;
    $$('#seg-mode button').forEach((b) => b.classList.toggle('on', b.dataset.v === mode));
    $('#mode-note').textContent = MODE_NOTES[mode];
    const card = $('#region-card');
    card.hidden = mode !== 'region';
    if (mode === 'region') {
      const has = settings.regionW > 0 && settings.regionH > 0;
      $('#region-size').textContent = has ? `${settings.regionW} × ${settings.regionH}` : '영역을 아직 고르지 않았습니다';
      $('#region-where').textContent = has ? '아래에서 다른 모니터를 누르면 그 화면에서 다시 고릅니다.' : '버튼을 눌러 화면에서 드래그로 고르세요.';
      $('#btn-region').innerHTML = `${icon('region')}${has ? '다시 선택' : '영역 선택'}`;
    }
  }

  async function chooseRegion(displayId) {
    const r = await api.region.select(displayId || settings.regionDisplay || '');
    settings = await api.settings.get();
    renderMode();
    renderSourceList();
    if (r) toast(`${r.w} × ${r.h} 영역을 녹화합니다.`);
  }

  $$('#seg-mode button').forEach((b) => (b.onclick = async () => {
    if (state.phase !== 'idle') return;
    settings = await api.settings.set({ captureMode: b.dataset.v });
    renderMode();
    renderSourceList();
  }));
  $('#btn-region').onclick = () => chooseRegion(settings.regionDisplay);

  async function loadSources() {
    if (state.phase !== 'idle') return;
    sources = await api.sources();
    const screens = sources.filter((s) => s.isScreen);
    const windows = sources.filter((s) => !s.isScreen);
    if (!screens.find((s) => s.id === selectedScreen)) selectedScreen = (screens[0] || {}).id || '';
    if (!windows.find((s) => s.id === selectedWindow)) selectedWindow = '';
    renderSourceList();
  }

  function renderSourceList() {
    const mode = settings.captureMode;
    const list = $('#source-list');
    list.innerHTML = '';
    const screens = sources.filter((s) => s.isScreen);
    const windows = sources.filter((s) => !s.isScreen);
    const items = mode === 'window' ? windows : screens;
    const label = mode === 'window' ? ['녹화할 프로그램', 'window'] : mode === 'region' ? ['영역을 고를 모니터', 'monitor'] : ['녹화할 화면', 'monitor'];
    const g = document.createElement('div');
    g.className = 'source-group';
    g.innerHTML = `${icon(label[1])}${label[0]}`;
    list.appendChild(g);
    const grid = document.createElement('div');
    grid.className = 'source-list';
    const isSel = (s) => (mode === 'window' ? s.id === selectedWindow
      : mode === 'region' ? (settings.regionDisplay ? s.displayId === String(settings.regionDisplay) : screens[0] && s.id === screens[0].id)
        : s.id === selectedScreen);
    for (const s of items) {
      const b = document.createElement('button');
      b.className = 'source' + (isSel(s) ? ' sel' : '');
      b.innerHTML = '<div class="thumb"></div><div class="name"></div>';
      if (s.thumbnail) $('.thumb', b).style.backgroundImage = `url("${s.thumbnail}")`;
      $('.name', b).textContent = s.name;
      b.title = s.name;
      b.onclick = () => {
        if (mode === 'region') return chooseRegion(s.displayId);
        if (mode === 'window') selectedWindow = s.id;
        else selectedScreen = s.id;
        $$('.source', list).forEach((x) => x.classList.remove('sel'));
        b.classList.add('sel');
        return undefined;
      };
      grid.appendChild(b);
    }
    list.appendChild(grid);
    if (items.length === 0) {
      list.insertAdjacentHTML('beforeend', `<div class="hint">${mode === 'window' ? '녹화할 수 있는 프로그램 창이 없습니다. 프로그램을 연 뒤 새로고침을 누르세요.' : '녹화할 화면을 찾지 못했습니다.'}</div>`);
    }
  }
  $('#btn-sources').onclick = loadSources;

  // endregion

  // region 내 영상

  let videos = [];
  async function loadLibrary() {
    videos = await api.lib.list();
    $('#lib-count').textContent = `영상 ${videos.length}개`;
    $('#lib-empty').hidden = videos.length > 0;
    const grid = $('#lib-grid');
    grid.innerHTML = '';
    for (const v of videos) {
      const card = document.createElement('div');
      card.className = 'vcard';
      card.innerHTML = `
        <div class="thumb"><span class="dur tnum"></span><span class="play">${icon('play')}</span></div>
        <div class="title"></div><div class="meta tnum"></div>
        <div class="acts">
          <button data-a="trim" title="자르기 · GIF">${icon('cut')}</button>
          <button data-a="compress" title="용량 줄이기">${icon('compress')}</button>
          <button data-a="reveal" title="폴더에서 보기">${icon('folder')}</button>
          <button data-a="delete" class="danger" title="삭제">${icon('delete')}</button>
        </div>`;
      $('.title', card).textContent = fmt.date(v.mtime);
      $('.title', card).title = v.name;
      $('.meta', card).textContent = fmt.size(v.size);
      $('.thumb', card).onclick = () => api.lib.open(v.path);
      $('[data-a=trim]', card).onclick = () => openTrim(v.path);
      $('[data-a=compress]', card).onclick = () => compress(v);
      $('[data-a=reveal]', card).onclick = () => api.lib.reveal(v.path);
      $('[data-a=delete]', card).onclick = () => removeVideo(v);
      grid.appendChild(card);
      api.lib.thumb(v.path).then((t) => t && ($('.thumb', card).style.backgroundImage = `url("${t}")`));
      api.lib.info(v.path).then((i) => {
        $('.dur', card).textContent = fmt.clock((i.duration || 0) * 1000);
        const res = i.width && i.height ? `${Math.min(i.width, i.height)}p  ·  ` : '';
        $('.meta', card).textContent = `${fmt.clock((i.duration || 0) * 1000)}  ·  ${res}${fmt.size(v.size)}`;
      }).catch(() => {});
    }
  }
  $('#btn-lib-refresh').onclick = loadLibrary;
  $('#btn-folder').onclick = () => api.lib.openFolder();
  $('#btn-import').onclick = async () => {
    const file = await api.lib.importFile();
    if (file) openTrim(file);
  };
  api.rec.onSaved(() => loadLibrary());

  async function removeVideo(v) {
    const ok = await dialog({ title: '영상 삭제', message: '이 영상을 휴지통으로 옮기시겠습니까?',
      buttons: [{ label: '취소', value: false }, { label: '삭제', primary: true, value: true }] });
    if (!ok) return;
    if (await api.lib.remove(v.path)) {
      toast('삭제했습니다.');
      loadLibrary();
    } else {
      toast('삭제하지 못했습니다.');
    }
  }

  /** 진행률 대화상자를 띄우고 작업을 실행한다. */
  function runWithProgress(title, start) {
    const id = 'job' + Date.now();
    const body = document.createElement('div');
    body.innerHTML = '<div class="bar"><div></div></div>';
    const bar = $('.bar > div', body);
    const off = api.lib.onProgress((p) => {
      if (p.id !== id) return;
      bar.style.width = p.progress + '%';
      $('#dlg-title').textContent = `${title} ${p.progress}%`;
    });
    let cancelled = false;
    dialog({ title: `${title} 0%`, body, buttons: [{ label: '취소', value: 'cancel' }] }).then((v) => {
      if (v === 'cancel' || v === null) {
        cancelled = true;
        api.lib.cancel(id);
      }
    });
    return start(id).then(
      (r) => { off(); if (!cancelled) dialog.close('done'); return r; },
      (e) => { off(); if (!cancelled) dialog.close('done'); throw Object.assign(e, { cancelled }); },
    );
  }

  async function compress(v) {
    const body = document.createElement('div');
    const pick = new Promise((resolve) => {
      for (const [target, label, desc] of [['keep', '화질 유지', '해상도는 그대로 두고, 화질 변화가 거의 없게 용량만 줄입니다.'], ['1080', '1080p', '화면 크기를 1080p로 줄입니다(이미 1080p 이하면 크기는 그대로). 화질은 최대한 지킵니다.']]) {
        const b = document.createElement('button');
        b.className = 'choice';
        b.innerHTML = `${icon('compress')}<div><b>${label}</b><span>${desc}</span></div>`;
        b.onclick = () => { resolve(target); dialog.close(target); };
        body.appendChild(b);
      }
    });
    const chosen = await Promise.race([pick, dialog({ title: '용량 줄이기', message: '원본은 그대로 두고 작게 다시 저장한 사본을 만듭니다.', body, buttons: [{ label: '취소', value: null }] })]);
    if (!chosen) return;
    try {
      const r = await runWithProgress('용량 줄이는 중…', (id) => api.lib.compress({ id, file: v.path, preset: chosen }));
      toast(`용량을 줄인 사본을 저장했습니다 (${fmt.size(r.before)} → ${fmt.size(r.after)})`);
      loadLibrary();
    } catch (e) {
      toast(e.cancelled ? '용량 줄이기를 취소했습니다.' : '용량을 줄이지 못했습니다.');
    }
  }

  // endregion

  // region 자르기

  const trim = { file: '', duration: 0, start: 0, end: 0, playing: false };
  const tv = $('#trim-video');
  const range = $('#trim-range');

  async function openTrim(file) {
    trim.file = file;
    trim.duration = 0;
    $('#trim-modal').classList.add('open');
    tv.src = 'file:///' + file.replace(/\\/g, '/').replace(/^\/+/, '').split('/').map(encodeURIComponent).join('/').replace(/^([A-Za-z])%3A/, '$1:');
    tv.load();
  }
  tv.addEventListener('loadedmetadata', () => {
    trim.duration = tv.duration || 0;
    trim.start = 0;
    trim.end = trim.duration;
    renderTrim();
    drawStrip();
  });
  tv.addEventListener('error', () => {
    if (!$('#trim-modal').classList.contains('open')) return;
    toast('영상 미리보기를 열 수 없습니다.');
  });
  function closeTrim() {
    tv.pause();
    tv.removeAttribute('src');
    tv.load();
    $('#trim-modal').classList.remove('open');
  }
  $('#trim-close').onclick = closeTrim;

  function renderTrim() {
    const W = range.clientWidth;
    const hw = 16;
    const track = W - hw * 2;
    const x = (t) => hw + (trim.duration > 0 ? (t / trim.duration) * track : 0);
    const sx = x(trim.start);
    const ex = x(trim.end);
    $('#dim-l').style.cssText = `left:0;width:${sx}px`;
    $('#dim-r').style.cssText = `left:${ex}px;right:0`;
    $('#trim-sel').style.cssText = `left:${sx}px;width:${ex - sx}px`;
    $('#h-l').style.left = sx - hw + 'px';
    $('#h-r').style.left = ex + 'px';
    $('#trim-start').textContent = fmt.precise(trim.start);
    $('#trim-end').textContent = fmt.precise(trim.end);
    $('#trim-len').textContent = `${fmt.length(trim.end - trim.start)} 선택`;
    const head = $('#trim-head');
    const t = tv.currentTime;
    head.style.display = t >= trim.start && t <= trim.end ? 'block' : 'none';
    head.style.left = x(t) - 1.5 + 'px';
  }
  tv.addEventListener('timeupdate', () => {
    if (trim.playing && tv.currentTime >= trim.end) {
      tv.pause();
      trim.playing = false;
    }
    renderTrim();
  });

  async function drawStrip() {
    const c = $('#trim-strip');
    const W = range.clientWidth - 32;
    const H = range.clientHeight;
    c.width = range.clientWidth * devicePixelRatio;
    c.height = H * devicePixelRatio;
    const ctx = c.getContext('2d');
    ctx.scale(devicePixelRatio, devicePixelRatio);
    const probe = document.createElement('video');
    probe.muted = true;
    probe.src = tv.src;
    await new Promise((r) => { probe.onloadeddata = r; probe.onerror = r; });
    const n = 10;
    const cw = W / n;
    for (let i = 0; i < n && $('#trim-modal').classList.contains('open'); i++) {
      probe.currentTime = (trim.duration * (i + 0.5)) / n;
      await new Promise((r) => { probe.onseeked = r; setTimeout(r, 1500); });
      const vw = probe.videoWidth || 16;
      const vh = probe.videoHeight || 9;
      const scale = Math.max(cw / vw, H / vh);
      const sw = cw / scale;
      const sh = H / scale;
      try { ctx.drawImage(probe, (vw - sw) / 2, (vh - sh) / 2, sw, sh, 16 + i * cw, 0, cw, H); } catch (_) {}
    }
    probe.removeAttribute('src');
  }

  let drag = null;
  range.addEventListener('pointerdown', (e) => {
    if (trim.duration <= 0) return;
    const rect = range.getBoundingClientRect();
    const hw = 16;
    const track = rect.width - hw * 2;
    const tAt = (cx) => Math.max(0, Math.min(trim.duration, ((cx - rect.left - hw) / track) * trim.duration));
    const ls = Math.abs(e.clientX - (rect.left + hw + (trim.start / trim.duration) * track) + hw / 2);
    const rs = Math.abs(e.clientX - (rect.left + hw + (trim.end / trim.duration) * track) - hw / 2);
    drag = Math.min(ls, rs) > 26 ? 'seek' : ls <= rs ? 'l' : 'r';
    range.setPointerCapture(e.pointerId);
    const move = (ev) => {
      const t = tAt(ev.clientX);
      const minLen = Math.min(1, trim.duration);
      if (drag === 'l') { trim.start = Math.min(t, trim.end - minLen); tv.currentTime = trim.start; }
      else if (drag === 'r') { trim.end = Math.max(t, trim.start + minLen); tv.currentTime = trim.end; }
      else tv.currentTime = Math.max(trim.start, Math.min(trim.end, t));
      tv.pause();
      trim.playing = false;
      renderTrim();
    };
    move(e);
    range.onpointermove = move;
    range.onpointerup = () => { range.onpointermove = null; drag = null; };
  });
  tv.onclick = togglePlay;
  function togglePlay() {
    if (trim.duration <= 0) return;
    if (!tv.paused) { tv.pause(); trim.playing = false; return; }
    if (tv.currentTime < trim.start || tv.currentTime >= trim.end - 0.1) tv.currentTime = trim.start;
    trim.playing = true;
    tv.play();
  }
  document.addEventListener('keydown', (e) => {
    if (!$('#trim-modal').classList.contains('open')) return;
    if (e.code === 'Space') { e.preventDefault(); togglePlay(); }
    if (e.code === 'Escape') closeTrim();
  });
  window.addEventListener('resize', () => { if (trim.duration) { renderTrim(); drawStrip(); } });

  async function saveTrim(overwrite) {
    if (trim.end - trim.start < Math.min(1, trim.duration)) return toast('1초 이상 선택해 주세요.');
    if (overwrite) {
      const ok = await dialog({ title: '원본 영상 덮어쓰기', message: '잘라낸 영상으로 원본을 교체합니다. 선택 범위 밖의 영상은 삭제됩니다.',
        buttons: [{ label: '취소', value: false }, { label: '덮어쓰기', primary: true, value: true }] });
      if (!ok) return;
    }
    tv.pause();
    const file = trim.file;
    const start = trim.start;
    const end = trim.end >= trim.duration - 0.05 ? trim.duration + 1 : trim.end;
    closeTrim();
    try {
      await runWithProgress('자르는 중…', (id) => api.lib.trim({ id, file, start, end, overwrite }));
      toast(overwrite ? '원본 영상을 교체했습니다.' : '잘라낸 사본을 저장했습니다.');
      loadLibrary();
    } catch (e) {
      toast(e.cancelled ? '자르기를 취소했습니다.' : '저장하지 못했습니다. 선택 범위나 파일 권한을 확인하세요.');
    }
  }
  $('#trim-save').onclick = () => saveTrim(false);
  $('#trim-overwrite').onclick = () => saveTrim(true);
  $('#trim-gif').onclick = async () => {
    const len = trim.end - trim.start;
    if (len > 10) return toast(`GIF는 10초 이하로 선택해 주세요. (지금 ${fmt.length(len)})`);
    tv.pause();
    const { file, start, end } = trim;
    try {
      const r = await runWithProgress('GIF 만드는 중…', (id) => api.lib.gif({ id, file, start, end }));
      toast(`GIF를 저장했습니다 (${fmt.size(r.size)}). 사진/BaroRec 폴더`);
    } catch (e) {
      toast(e.cancelled ? 'GIF 만들기를 취소했습니다.' : 'GIF를 만들지 못했습니다.');
    }
  };

  // endregion

  // region 설정

  const fpsCaption = () => (settings.fps === 60 ? '60fps · 움직임이 많은 게임에 좋습니다' : '30fps · 안정성 우선, 강의·업무용');
  function renderAllSettings() {
    $$('#seg-res button').forEach((b) => b.classList.toggle('on', String(settings.resolution) === b.dataset.v));
    $$('#seg-fps button').forEach((b) => b.classList.toggle('on', String(settings.fps) === b.dataset.v));
    $('#fps-caption').textContent = fpsCaption();
    $$('[data-toggle]').forEach((row) => $('.switch', row).classList.toggle('on', !!settings[row.dataset.toggle]));
    $('#save-dir').textContent = settings.saveDir || info.videoDir;
    $('#time-limit').value = String(settings.timeLimitMinutes);
    $('#mic-device').value = settings.micDeviceId;
    renderChips();
  }
  $$('#seg-res button').forEach((b) => (b.onclick = async () => {
    settings = await api.settings.set({ resolution: b.dataset.v === 'source' ? 'source' : Number(b.dataset.v) });
    renderAllSettings();
  }));
  $$('#seg-fps button').forEach((b) => (b.onclick = async () => {
    settings = await api.settings.set({ fps: Number(b.dataset.v) });
    renderAllSettings();
  }));
  $$('[data-toggle]').forEach((row) => (row.onclick = () => toggleSetting(row.dataset.toggle)));
  const tl = $('#time-limit');
  for (const m of info.timeLimitChoices) {
    const o = document.createElement('option');
    o.value = String(m);
    o.textContent = m === 0 ? '제한 없음' : `${m}분`;
    tl.appendChild(o);
  }
  tl.onchange = async () => { settings = await api.settings.set({ timeLimitMinutes: Number(tl.value) }); renderAllSettings(); };
  $('#btn-choose-dir').onclick = async () => { settings = await api.settings.chooseFolder(); renderAllSettings(); loadLibrary(); };

  async function loadMics() {
    const sel = $('#mic-device');
    sel.innerHTML = '<option value="default">기본 마이크</option>';
    try {
      const devices = await navigator.mediaDevices.enumerateDevices();
      for (const d of devices.filter((x) => x.kind === 'audioinput' && x.deviceId && x.deviceId !== 'default' && x.deviceId !== 'communications')) {
        const o = document.createElement('option');
        o.value = d.deviceId;
        o.textContent = d.label || '마이크';
        sel.appendChild(o);
      }
    } catch (_) {}
    sel.value = settings.micDeviceId;
    if (sel.value !== settings.micDeviceId) sel.value = 'default';
  }
  $('#mic-device').onchange = async (e) => { settings = await api.settings.set({ micDeviceId: e.target.value }); };
  api.settings.onChange((v) => { settings = v; renderAllSettings(); renderMode(); });

  // endregion

  // region 도움말·업데이트

  $('#help-version').textContent = `버전 ${info.version}`;
  const keyNames = { toggle: '녹화 시작·종료', pause: '일시정지·다시 시작', capture: '화면 캡처 (사진/BaroRec)', clearDrawing: '그린 내용 모두 지우기' };
  const kbd = (accel) => accel.split('+').map((k) => `<kbd>${k}</kbd>`).join('+');
  $('#keys').innerHTML = Object.entries(info.hotkeys).map(([k, a]) => `<div>${kbd(a)}</div><span>${keyNames[k]}</span>`).join('')
    + `<div>${kbd('Ctrl')} + 오른쪽 드래그</div><span>녹화 중 화면에 그리기 (도형·색은 제어 패널에서)</span>`;
  const helpItem = (ic, title, body) => `<div class="help-item"><div class="ri" style="width:36px;height:36px;border-radius:12px;background:var(--surface3);display:grid;place-items:center">${icon(ic)}</div><div><b>${title}</b><span>${body}</span></div></div>`;
  $('#help-usage').innerHTML = [
    helpItem('tabRecord', '녹화 시작과 종료', '녹화 탭에서 화면 전체나 창을 고르고 큰 버튼을 누르세요. 다시 누르거나 Alt+F9로 끝내면 MP4로 저장됩니다. 창을 닫아도 트레이에서 녹화가 계속됩니다.'),
    helpItem('region', '녹화 범위: 전체 화면 · 영역 지정 · 프로그램', '녹화 탭 오른쪽에서 고릅니다. 영역 지정은 화면에서 드래그로 범위를 고르고 손잡이로 크기를 조절하며, 녹화 중에는 영역 바깥에 테두리가 보이지만 영상에는 찍히지 않습니다. 프로그램은 고른 창만 녹화하며 다른 창에 가려져도 그 프로그램만 찍힙니다(이때 그리기는 녹화되지 않습니다).'),
    helpItem('layers', '제어 패널', '녹화 중 화면 위쪽에 패널이 떠서 일시정지·캡처·그리기 도구·종료를 할 수 있습니다. 패널은 녹화 영상에 찍히지 않습니다.'),
    helpItem('pen', '화면에 그리기와 도형', 'Ctrl을 누른 채 오른쪽 마우스로 끌면 그립니다. 패널에서 펜·형광펜·직선·화살표·사각형·원과 색, 굵기를 고르세요. Shift를 함께 누르면 정사각형·정원·45도 직선이 됩니다. Ctrl을 누르고 있는 동안에는 다른 프로그램을 클릭할 수 없습니다.'),
    helpItem('speaker', '소리', '시스템 소리(PC에서 나는 소리)와 마이크를 함께 녹음할 수 있습니다. 설정에서 켜고 끄세요.'),
    helpItem('cut', '자르기 · GIF · 용량 줄이기', '내 영상에서 가위 버튼으로 앞뒤를 자르고, 10초 이하 구간은 GIF로 저장할 수 있습니다. 용량 줄이기는 화질 유지 또는 1080p 사본을 만듭니다.'),
    helpItem('folder', '저장 위치', `영상은 ${settings.saveDir || info.videoDir}, 캡처와 GIF는 ${info.pictureDir}에 저장됩니다.`),
  ].join('');
  $('#help-trouble').innerHTML = [
    helpItem('shield', '화면이 검게 녹화돼요', '넷플릭스 같은 보호된 영상이나 일부 프로그램은 Windows 정책상 검게 녹화됩니다. 계속 검게 찍히면 앱이 알려 드립니다.'),
    helpItem('speaker', '소리가 녹음되지 않아요', '설정에서 시스템 소리·마이크 녹음이 켜져 있는지, Windows 설정의 마이크 개인 정보 보호에서 앱 접근이 허용됐는지 확인하세요.'),
    helpItem('hourglass', '녹화가 저절로 끝났어요', '녹화 시간 제한, 저장 공간 부족, 녹화하던 창이 닫힌 경우 영상을 저장하고 끝냅니다.'),
    helpItem('lock', '설치할 때 경고가 떠요', '코드 서명 인증서가 없어 Windows가 \'알 수 없는 게시자\'로 표시합니다. \'추가 정보 → 실행\'을 누르면 설치됩니다.'),
  ].join('');

  let update = await api.update.state();
  function renderUpdate() {
    const s = update.status;
    const r = update.release;
    const colors = { latest: 'var(--green)', failed: 'var(--amber)', idle: 'var(--text2)', checking: 'var(--text2)' };
    const color = colors[s] || 'var(--accent)';
    const text = {
      idle: '업데이트를 확인하지 않았습니다', checking: '새 버전 확인 중…', latest: '최신 버전입니다',
      available: `새 버전 ${r && r.version} 있음`, downloading: `새 버전 ${r && r.version} 받는 중 · ${update.progress || 0}%`,
      ready: `새 버전 ${r && r.version} 설치 준비 완료`, installing: '설치를 시작합니다…',
      failed: update.message === 'download' ? '새 버전을 받지 못했습니다' : update.message === 'install' ? '설치하지 못했습니다' : '업데이트를 확인하지 못했습니다',
    }[s];
    const pill = $('#update-pill');
    pill.style.color = color;
    pill.style.background = `color-mix(in srgb, ${color} 14%, transparent)`;
    $('span', pill).textContent = text;
    $('#update-bar').hidden = s !== 'downloading';
    $('#update-bar > div').style.width = (update.progress || 0) + '%';
    $('#update-notes').hidden = !(r && r.notes);
    $('#update-notes').textContent = (r && r.notes) || '';
    const action = $('#update-action');
    const label = { idle: '업데이트 확인', latest: '업데이트 확인', available: '다운로드', ready: '지금 설치', failed: '다시 시도' }[s] || '잠시만 기다려 주세요';
    action.textContent = label;
    action.disabled = ['checking', 'downloading', 'installing'].includes(s);
    action.className = 'btn lg ' + (s === 'ready' || s === 'available' ? 'primary' : 'ghost');
    $('#update-dot').classList.toggle('on', ['available', 'downloading', 'ready'].includes(s));
  }
  $('#update-action').onclick = () => {
    const s = update.status;
    if (s === 'available' || (s === 'failed' && update.release)) api.update.download();
    else if (s === 'ready') api.update.install();
    else api.update.check();
  };
  let promptedVersion = '';
  api.update.onChange(async (u) => {
    update = u;
    renderUpdate();
    if (u.status === 'ready' && u.release && promptedVersion !== u.release.version && state.phase === 'idle') {
      promptedVersion = u.release.version;
      const ok = await dialog({ title: `새 버전 ${u.release.version}`, message: '새 버전을 받아 두었습니다. 지금 설치할까요? 설치 후 앱이 다시 열립니다.',
        buttons: [{ label: '나중에', value: false }, { label: '지금 설치', primary: true, value: true }] });
      if (ok) api.update.install();
    }
  });

  // endregion

  renderAllSettings();
  renderMode();
  renderState();
  renderUpdate();
  loadMics();
  loadSources();
  window.__ready = true;
})();
