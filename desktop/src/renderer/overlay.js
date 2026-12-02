'use strict';
// 녹화 화면 위의 투명한 그리기 판. Ctrl을 누르고 있는 동안만 마우스를 받는다.
(async () => {
  const api = window.baro;
  const canvas = document.getElementById('c');
  const ctx = canvas.getContext('2d');
  const count = document.getElementById('count');

  const strokes = [];
  let current = null;
  let style = { tool: 'pen', color: '#FF3B5C', width: 4 };
  let interactive = false;
  let lastCtrl = false;

  try {
    const s = await api.settings.get();
    style = { tool: s.drawTool, color: s.drawColor, width: s.drawWidth };
  } catch (_) {}

  function resize() {
    canvas.width = Math.round(innerWidth * devicePixelRatio);
    canvas.height = Math.round(innerHeight * devicePixelRatio);
    redraw();
  }

  function redraw() {
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
    for (const s of strokes) Draw.render(ctx, s);
    if (current) Draw.render(ctx, current);
  }

  window.addEventListener('resize', resize);
  window.addEventListener('contextmenu', (e) => e.preventDefault());

  window.addEventListener('mousedown', (e) => {
    if (!interactive || e.button !== 2) return;
    e.preventDefault();
    current = { ...style, shift: e.shiftKey, points: [{ x: e.clientX, y: e.clientY }] };
    redraw();
  });
  window.addEventListener('mousemove', (e) => {
    // uiohook을 못 쓸 때: 넘겨받은 마우스 이동의 Ctrl 상태로 판단
    if (e.ctrlKey !== lastCtrl) {
      lastCtrl = e.ctrlKey;
      if (!current) api.overlay.ctrl(e.ctrlKey);
    }
    if (!current) return;
    current.shift = e.shiftKey;
    const pt = { x: e.clientX, y: e.clientY };
    if (current.tool === 'pen' || current.tool === 'highlighter') current.points.push(pt);
    else current.points[1] = pt;
    redraw();
  });
  const finish = () => {
    if (!current) return;
    if (current.points.length > 1 || current.tool === 'pen' || current.tool === 'highlighter') strokes.push(current);
    current = null;
    redraw();
  };
  window.addEventListener('mouseup', (e) => {
    if (e.button === 2) finish();
  });

  api.overlay.onInteractive((on) => {
    interactive = on;
    document.body.classList.toggle('interactive', on);
    if (!on) finish();
  });
  api.overlay.onCommand((cmd) => {
    if (cmd.type === 'style') style = { tool: cmd.tool, color: cmd.color, width: cmd.width };
    if (cmd.type === 'undo') strokes.pop();
    if (cmd.type === 'clear') strokes.length = 0;
    redraw();
  });
  function showRegion(r) {
    const el = document.getElementById('region');
    if (!r) { el.style.display = 'none'; return; }
    el.style.cssText = `display:block;left:${r.x}px;top:${r.y}px;width:${r.w}px;height:${r.h}px`;
  }
  api.overlay.onRegion(showRegion);
  // 창이 준비되기 전에 보낸 알림을 놓쳤을 수 있으니 직접 묻는다.
  api.overlay.region().then(showRegion).catch(() => {});
  api.overlay.onClear(() => {
    strokes.length = 0;
    redraw();
  });

  // 카운트다운 숫자 (녹화 시작 전이라 영상에 찍히지 않는다)
  let lastCount = 0;
  api.rec.onState((s) => {
    if (s.phase === 'countdown' && s.countdown > 0) {
      if (s.countdown !== lastCount) {
        count.classList.remove('on');
        void count.offsetWidth;
        count.textContent = s.countdown;
        count.classList.add('on');
      }
      lastCount = s.countdown;
    } else {
      count.classList.remove('on');
      lastCount = 0;
    }
  });

  resize();
  window.__overlay = { strokes, redraw, setInteractive: (on) => { interactive = on; } };
})();
