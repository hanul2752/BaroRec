'use strict';
// 시간·크기 표시 (안드로이드 앱과 같은 형식)
const fmt = {
  clock(ms) {
    const total = Math.max(0, Math.floor(ms / 1000));
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const p = (n) => String(n).padStart(2, '0');
    return h > 0 ? `${h}:${p(m)}:${p(s)}` : `${p(m)}:${p(s)}`;
  },
  precise(sec) {
    const ms = Math.max(0, Math.round(sec * 1000));
    const m = Math.floor(ms / 60000);
    const s = Math.floor((ms % 60000) / 1000);
    const d = Math.floor((ms % 1000) / 100);
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}.${d}`;
  },
  length(sec) {
    if (sec < 60) return `${sec.toFixed(1)}초`;
    return `${Math.floor(sec / 60)}분 ${Math.floor(sec % 60)}초`;
  },
  size(bytes) {
    if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toFixed(2)}GB`;
    if (bytes >= 1024 ** 2) return `${(bytes / 1024 ** 2).toFixed(1)}MB`;
    return `${Math.max(1, Math.round(bytes / 1024))}KB`;
  },
  date(ms) {
    const d = new Date(ms);
    const h = d.getHours();
    const ampm = h < 12 ? '오전' : '오후';
    const h12 = h % 12 === 0 ? 12 : h % 12;
    return `${d.getMonth() + 1}월 ${d.getDate()}일 ${ampm} ${h12}:${String(d.getMinutes()).padStart(2, '0')}`;
  },
};
if (typeof window !== 'undefined') window.fmt = fmt;
if (typeof module !== 'undefined') module.exports = fmt;
