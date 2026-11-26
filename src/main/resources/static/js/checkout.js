'use strict';
(() => {
  const root = document.getElementById('checkout');
  if (!root) return;
  const labels = {OPEN: 'Ожидает', PENDING: 'На проверке', PAID: 'Подтверждён', FAILED: 'Ошибка обработки', EXPIRED: 'Срок истёк', CANCELLED: 'Отменён'};
  const terminal = new Set(['PAID', 'FAILED', 'EXPIRED', 'CANCELLED', 'UNAVAILABLE']);
  let status = root.dataset.status, expires = Date.parse(root.dataset.expires);
  let offset = Date.parse(root.dataset.now) - Date.now(), delay = 5000, timer, controller;
  const feedback = document.getElementById('checkout-feedback');
  const countdown = document.getElementById('checkout-countdown');
  function tick() {
    if (status !== 'OPEN') { countdown.textContent = ''; return; }
    const seconds = Math.max(0, Math.ceil((expires - Date.now() - offset) / 1000));
    countdown.textContent = seconds > 0 ? `До окончания: ${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}` : 'Проверяем состояние по времени сервера…';
  }
  function schedule() { clearTimeout(timer); if (!document.hidden && !terminal.has(status)) timer = setTimeout(poll, delay); }
  async function poll() {
    if (document.hidden || terminal.has(status)) return;
    controller = new AbortController();
    const timeout = setTimeout(() => controller?.abort(), 8000);
    try {
      const response = await fetch(`${location.pathname.replace(/\/$/, '')}/status`, {credentials: 'omit', cache: 'no-store', signal: controller.signal, headers: {'Accept': 'application/json'}});
      if (!response.ok) {
        if (response.status === 404) { clearTimeout(timer); status = 'UNAVAILABLE'; countdown.textContent = ''; feedback.textContent = 'Ссылка больше недоступна.'; return; }
        if (response.status === 429) delay = Math.max(5000, Math.min(60000, Number(response.headers.get('Retry-After') || 60) * 1000));
        throw new Error('unavailable');
      }
      const data = await response.json();
      if (!Object.hasOwn(labels, data.status) || !Number.isFinite(Date.parse(data.serverNow))) throw new Error('invalid');
      status = data.status; expires = Date.parse(data.expiresAt); offset = Date.parse(data.serverNow) - Date.now(); delay = 5000;
      document.getElementById('checkout-status').textContent = labels[status]; feedback.textContent = ''; tick();
    } catch { if (!document.hidden) { delay = Math.min(60000, delay * 2); feedback.textContent = 'Связь временно недоступна. Повторяем проверку автоматически.'; } }
    finally { clearTimeout(timeout); controller = null; if (status !== 'UNAVAILABLE') schedule(); }
  }
  document.addEventListener('visibilitychange', () => { clearTimeout(timer); if (document.hidden) controller?.abort(); else { tick(); schedule(); } });
  setInterval(() => { if (!document.hidden) tick(); }, 1000); tick(); schedule();
})();
