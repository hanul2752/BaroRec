'use strict';
// 녹화 영역 고르기: 드래그로 새로 만들기, 안쪽 끌어 옮기기, 손잡이로 크기 조절
(() => {
  const api = window.baro.region;
  const $ = (s) => document.getElementById(s);
  const box = $('box');
  const MIN = 32;
  let W = innerWidth;
  let H = innerHeight;
  let sel = null; // { x, y, w, h }
  let drag = null;

  const HANDLES = ['nw', 'n', 'ne', 'e', 'se', 's', 'sw', 'w'];
  for (const h of HANDLES) {
    const el = document.createElement('div');
    el.className = 'h';
    el.dataset.h = h;
    el.style.cursor = h + '-resize';
    box.appendChild(el);
  }

  function clamp(r) {
    let { x, y, w, h } = r;
    w = Math.max(MIN, Math.min(w, W));
    h = Math.max(MIN, Math.min(h, H));
    x = Math.max(0, Math.min(x, W - w));
    y = Math.max(0, Math.min(y, H - h));
    return { x: Math.round(x), y: Math.round(y), w: Math.round(w), h: Math.round(h) };
  }

  function render() {
    const shades = ['s1', 's2', 's3', 's4'].map($);
    $('hint').style.display = sel ? 'none' : 'block';
    if (!sel) {
      shades[0].style.cssText = 'left:0;top:0;right:0;bottom:0';
      shades.slice(1).forEach((s) => (s.style.cssText = 'display:none'));
      box.style.display = 'none';
      $('size').style.display = 'none';
      $('bar').style.display = 'none';
      return;
    }
    const { x, y, w, h } = sel;
    shades[0].style.cssText = `left:0;top:0;width:${W}px;height:${y}px`;
    shades[1].style.cssText = `left:0;top:${y + h}px;width:${W}px;height:${H - y - h}px`;
    shades[2].style.cssText = `left:0;top:${y}px;width:${x}px;height:${h}px`;
    shades[3].style.cssText = `left:${x + w}px;top:${y}px;width:${W - x - w}px;height:${h}px`;
    box.style.cssText = `display:block;left:${x - 2}px;top:${y - 2}px;width:${w + 4}px;height:${h + 4}px`;
    const pos = { nw: [0, 0], n: [0.5, 0], ne: [1, 0], e: [1, 0.5], se: [1, 1], s: [0.5, 1], sw: [0, 1], w: [0, 0.5] };
    for (const el of box.children) {
      const [px, py] = pos[el.dataset.h];
      el.style.left = `calc(${px * 100}% - 7px)`;
      el.style.top = `calc(${py * 100}% - 7px)`;
    }
    const size = $('size');
    size.textContent = `${w} × ${h}`;
    size.style.display = 'block';
    size.style.left = x + 'px';
    size.style.top = (y >= 34 ? y - 32 : y + 6) + 'px';
    const bar = $('bar');
    bar.style.display = 'flex';
    const bw = bar.offsetWidth || 380;
    const bh = bar.offsetHeight || 56;
    let by = y + h + 12;
    if (by + bh > H) by = y - bh - 40 >= 0 ? y - bh - 40 : y + h - bh - 12;
    bar.style.left = Math.max(8, Math.min(x + w - bw, W - bw - 8)) + 'px';
    bar.style.top = Math.max(8, by) + 'px';
  }

  // 십자 포인터·안내선: 영역 안(이동)·손잡이·버튼 위에서는 기본 포인터를 쓴다.
  const guides = ['gh', 'gv', 'cross', 'coord'].map($);
  function moveGuides(e) {
    const t = e.target;
    const overUi = !drag && (t === box || (t.dataset && t.dataset.h) || (t.closest && t.closest('#bar')));
    const show = !overUi;
    for (const g of guides) g.style.display = show ? 'block' : 'none';
    if (!show) return;
    const x = Math.round(e.clientX);
    const y = Math.round(e.clientY);
    $('gh').style.top = y + 'px';
    $('gv').style.left = x + 'px';
    $('cross').style.transform = `translate(${x - 22}px, ${y - 22}px)`;
    const c = $('coord');
    c.textContent = drag && drag.type === 'new' && sel ? `${sel.w} × ${sel.h}` : `${x}, ${y}`;
    const cw = c.offsetWidth || 80;
    c.style.left = (x + 18 + cw > W ? x - 18 - cw : x + 18) + 'px';
    c.style.top = (y + 40 > H ? y - 34 : y + 18) + 'px';
  }
  document.addEventListener('pointerleave', () => guides.forEach((g) => (g.style.display = 'none')));

  window.addEventListener('pointerdown', (e) => {
    if (e.button !== 0 || e.target.closest('#bar')) return;
    const handle = e.target.dataset && e.target.dataset.h;
    const p = { x: e.clientX, y: e.clientY };
    if (handle && sel) drag = { type: 'resize', handle, start: p, orig: { ...sel } };
    else if (sel && e.target === box) drag = { type: 'move', start: p, orig: { ...sel } };
    else drag = { type: 'new', start: p };
    document.body.setPointerCapture(e.pointerId);
  });
  window.addEventListener('pointermove', (e) => {
    if (!drag) return;
    const dx = e.clientX - drag.start.x;
    const dy = e.clientY - drag.start.y;
    if (drag.type === 'new') {
      if (Math.abs(dx) < 4 && Math.abs(dy) < 4) return;
      sel = clamp({ x: Math.min(drag.start.x, e.clientX), y: Math.min(drag.start.y, e.clientY), w: Math.abs(dx), h: Math.abs(dy) });
    } else if (drag.type === 'move') {
      sel = clamp({ ...drag.orig, x: drag.orig.x + dx, y: drag.orig.y + dy });
    } else {
      let { x, y, w, h } = drag.orig;
      const hd = drag.handle;
      if (hd.includes('e')) w += dx;
      if (hd.includes('s')) h += dy;
      if (hd.includes('w')) { x += dx; w -= dx; }
      if (hd.includes('n')) { y += dy; h -= dy; }
      if (w < MIN) { if (hd.includes('w')) x -= MIN - w; w = MIN; }
      if (h < MIN) { if (hd.includes('n')) y -= MIN - h; h = MIN; }
      sel = clamp({ x, y, w, h });
    }
    render();
  });
  window.addEventListener('pointerup', () => (drag = null));
  // 영역을 갱신한 다음에 포인터·크기 표시를 그린다 (등록 순서대로 불린다)
  window.addEventListener('pointermove', moveGuides);

  const confirm = () => sel && api.done(sel);
  const cancel = () => api.done(null);
  $('ok').onclick = confirm;
  $('cancel').onclick = cancel;
  $('full').onclick = () => { sel = { x: 0, y: 0, w: W, h: H }; render(); };
  window.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') confirm();
    if (e.key === 'Escape') cancel();
  });
  window.addEventListener('resize', () => { W = innerWidth; H = innerHeight; if (sel) sel = clamp(sel); render(); });

  api.onInit(({ initial, width, height }) => {
    W = width || innerWidth;
    H = height || innerHeight;
    sel = initial ? clamp(initial) : null;
    render();
  });
  render();
  window.__region = { get: () => sel, set: (r) => { sel = clamp(r); render(); } };
})();
