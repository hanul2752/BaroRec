'use strict';
// 녹화 중 화면 위의 작은 제어 패널 (녹화 영상에는 찍히지 않음)
(async () => {
  const $ = (s) => document.querySelector(s);
  const api = window.baro;
  const panel = $('#panel');
  $('#grip').innerHTML = icon('drag');
  $('#capture').innerHTML = icon('camera');
  $('#draw').innerHTML = icon('pen');
  $('#stop').innerHTML = icon('stop');

  const TOOLS = [['pen', '펜'], ['highlighter', '형광펜'], ['line', '직선'], ['arrow', '화살표'], ['rect', '사각형'], ['ellipse', '원']];
  const COLORS = ['#FF3B5C', '#FFD60A', '#34D399', '#3B82F6', '#FFFFFF', '#111111'];
  const WIDTHS = [2, 4, 8];

  let settings = await api.settings.get();
  let state = await api.rec.state();

  function fit() {
    const r = panel.getBoundingClientRect();
    api.panel.resize({ width: Math.ceil(r.width) + 2, height: Math.ceil(r.height) + 2 });
  }

  function sendStyle() {
    api.panel.draw({ type: 'style', tool: settings.drawTool, color: settings.drawColor, width: settings.drawWidth });
  }

  function renderTools() {
    const box = $('#tools');
    box.innerHTML = '<div class="trow" id="row1"></div><div class="trow" id="row2"></div>';
    let t = $('#row1');
    const add = (html, cls, title, onClick) => {
      const b = document.createElement('button');
      b.className = cls;
      b.title = title;
      b.innerHTML = html;
      b.onclick = onClick;
      t.appendChild(b);
      return b;
    };
    for (const [tool, label] of TOOLS) {
      add(icon(tool), 't' + (settings.drawTool === tool ? ' on' : ''), label, async () => {
        settings = await api.settings.set({ drawTool: tool });
        renderTools();
        sendStyle();
      });
    }
    t.insertAdjacentHTML('beforeend', '<span class="sep"></span>');
    add(icon('undo'), 't', '되돌리기', () => api.panel.draw({ type: 'undo' }));
    add(icon('delete'), 't', '모두 지우기 (Alt+F12)', () => api.panel.draw({ type: 'clear' }));
    t = $('#row2');
    for (const color of COLORS) {
      const b = add('', 'c' + (settings.drawColor.toUpperCase() === color ? ' on' : ''), color, async () => {
        settings = await api.settings.set({ drawColor: color });
        renderTools();
        sendStyle();
      });
      b.style.background = color;
    }
    t.insertAdjacentHTML('beforeend', '<span class="sep"></span>');
    for (const w of WIDTHS) {
      const s = 4 + w * 1.5;
      add(`<span style="width:${s}px;height:${s}px"></span>`, 'w' + (settings.drawWidth === w ? ' on' : ''), `굵기 ${w}`, async () => {
        settings = await api.settings.set({ drawWidth: w });
        renderTools();
        sendStyle();
      });
    }
    box.insertAdjacentHTML('beforeend', '<div class="tip">Ctrl을 누른 채 오른쪽 마우스로 끌어 그리기 · Shift로 반듯하게</div>');
    requestAnimationFrame(fit);
  }

  $('#draw').onclick = () => {
    panel.classList.toggle('open');
    $('#draw').classList.toggle('on', panel.classList.contains('open'));
    requestAnimationFrame(fit);
  };
  $('#pause').onclick = () => api.rec.togglePause();
  $('#capture').onclick = () => api.rec.capture();
  $('#stop').onclick = () => api.rec.stop();

  // 끌어서 이동
  for (const handle of [$('#grip'), $('#stat')]) {
    handle.addEventListener('pointerdown', (e) => {
      handle.setPointerCapture(e.pointerId);
      let lx = e.screenX;
      let ly = e.screenY;
      handle.onpointermove = (ev) => {
        api.panel.move({ dx: ev.screenX - lx, dy: ev.screenY - ly });
        lx = ev.screenX;
        ly = ev.screenY;
      };
      handle.onpointerup = () => (handle.onpointermove = null);
    });
  }

  let base = 0;
  let at = 0;
  function render() {
    panel.dataset.phase = state.phase;
    // 프로그램(창) 녹화는 그 창만 찍혀 그리기가 녹화되지 않으므로 그리기 버튼을 숨긴다.
    const canDraw = state.mode !== 'window';
    $('#draw').style.display = canDraw ? '' : 'none';
    if (!canDraw && panel.classList.contains('open')) { panel.classList.remove('open'); $('#draw').classList.remove('on'); }
    $('#pause').innerHTML = icon(state.phase === 'paused' ? 'play' : 'pause');
    $('#pause').title = state.phase === 'paused' ? '다시 시작 (Alt+F10)' : '일시정지 (Alt+F10)';
    const active = state.phase === 'recording' || state.phase === 'paused';
    $('#pause').disabled = !active;
    $('#capture').disabled = !active;
    base = state.elapsedMs || 0;
    at = performance.now();
  }
  setInterval(() => {
    if (state.phase === 'countdown') $('#time').textContent = `${state.countdown}초 후 시작`;
    else $('#time').textContent = fmt.clock(state.phase === 'recording' ? base + performance.now() - at : state.elapsedMs || 0);
  }, 250);
  api.rec.onState((s) => { state = s; render(); requestAnimationFrame(fit); });

  renderTools();
  render();
  sendStyle();
  requestAnimationFrame(fit);
})();
