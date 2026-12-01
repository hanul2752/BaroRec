'use strict';
// 그리기 도형 계산과 그리기 (오버레이와 테스트에서 함께 쓴다)
const Draw = {
  /** Shift: 직선·화살표는 45도 단위, 사각형·원은 정사각형·정원 */
  constrain(tool, a, b, shift) {
    if (!shift) return b;
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    if (tool === 'line' || tool === 'arrow') {
      const ang = Math.round(Math.atan2(dy, dx) / (Math.PI / 4)) * (Math.PI / 4);
      const len = Math.hypot(dx, dy);
      return { x: a.x + Math.cos(ang) * len, y: a.y + Math.sin(ang) * len };
    }
    if (tool === 'rect' || tool === 'ellipse') {
      const s = Math.max(Math.abs(dx), Math.abs(dy));
      return { x: a.x + Math.sign(dx || 1) * s, y: a.y + Math.sign(dy || 1) * s };
    }
    return b;
  },

  /** 화살촉 두 점 */
  arrowHead(a, b, width) {
    const ang = Math.atan2(b.y - a.y, b.x - a.x);
    const len = Math.max(14, width * 4.5);
    const spread = Math.PI / 7;
    return [
      { x: b.x - len * Math.cos(ang - spread), y: b.y - len * Math.sin(ang - spread) },
      { x: b.x - len * Math.cos(ang + spread), y: b.y - len * Math.sin(ang + spread) },
    ];
  },

  render(ctx, s) {
    ctx.save();
    const highlighter = s.tool === 'highlighter';
    ctx.strokeStyle = s.color;
    ctx.fillStyle = s.color;
    ctx.lineWidth = highlighter ? s.width * 4 : s.width;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    if (highlighter) ctx.globalAlpha = 0.35;
    else {
      ctx.shadowColor = 'rgba(0,0,0,.35)';
      ctx.shadowBlur = 2;
    }
    const p = s.points;
    if (s.tool === 'pen' || highlighter) {
      ctx.beginPath();
      ctx.moveTo(p[0].x, p[0].y);
      if (p.length === 1) ctx.lineTo(p[0].x + 0.01, p[0].y + 0.01);
      for (let i = 1; i < p.length - 1; i++) {
        const mx = (p[i].x + p[i + 1].x) / 2;
        const my = (p[i].y + p[i + 1].y) / 2;
        ctx.quadraticCurveTo(p[i].x, p[i].y, mx, my);
      }
      if (p.length > 1) ctx.lineTo(p[p.length - 1].x, p[p.length - 1].y);
      ctx.stroke();
    } else {
      const a = p[0];
      const b = Draw.constrain(s.tool, a, p[p.length - 1], s.shift);
      ctx.beginPath();
      if (s.tool === 'line' || s.tool === 'arrow') {
        ctx.moveTo(a.x, a.y);
        ctx.lineTo(b.x, b.y);
        ctx.stroke();
        if (s.tool === 'arrow' && Math.hypot(b.x - a.x, b.y - a.y) > 2) {
          const [h1, h2] = Draw.arrowHead(a, b, s.width);
          ctx.beginPath();
          ctx.moveTo(b.x, b.y);
          ctx.lineTo(h1.x, h1.y);
          ctx.lineTo(h2.x, h2.y);
          ctx.closePath();
          ctx.fill();
        }
      } else if (s.tool === 'rect') {
        ctx.strokeRect(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(b.x - a.x), Math.abs(b.y - a.y));
      } else if (s.tool === 'ellipse') {
        ctx.ellipse((a.x + b.x) / 2, (a.y + b.y) / 2, Math.abs(b.x - a.x) / 2, Math.abs(b.y - a.y) / 2, 0, 0, Math.PI * 2);
        ctx.stroke();
      }
    }
    ctx.restore();
  },
};
if (typeof window !== 'undefined') window.Draw = Draw;
if (typeof module !== 'undefined') module.exports = Draw;
