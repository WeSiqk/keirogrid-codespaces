'use strict';
(() => {
  const reduced = matchMedia('(prefers-reduced-motion: reduce)');
  const home = document.querySelector('.motion-home');
  const preview = document.querySelector('.motion-product');
  const states = ['OPEN', 'PENDING', 'PAID'];
  const syncHistory = () => {
    if (!preview) return;
    const current = states.indexOf(preview.dataset.previewState);
    preview.querySelectorAll('[data-history-step]').forEach((item, index) => {
      item.classList.toggle('is-future', index > current);
      if (index === current) item.setAttribute('aria-current', 'step');
      else item.removeAttribute('aria-current');
    });
  };
  preview?.querySelectorAll('.preview-switch').forEach(button => button.addEventListener('click', syncHistory));
  syncHistory();
  if (!home) return;
  const reveal = [...document.querySelectorAll('[data-reveal]')];
  let observer;
  const setupReveal = () => {
    observer?.disconnect();
    home.classList.remove('motion-enabled');
    if (reduced.matches || !('IntersectionObserver' in window)) {
      reveal.forEach(el => el.classList.add('is-visible'));
      return;
    }
    observer = new IntersectionObserver(entries => entries.forEach(entry => {
      if (entry.isIntersecting) { entry.target.classList.add('is-visible'); observer.unobserve(entry.target); }
    }), {threshold: .08, rootMargin: '0px 0px -25px 0px'});
    reveal.forEach(el => observer.observe(el));
    home.classList.add('motion-enabled');
  };
  setupReveal();
  const stage = document.querySelector('[data-product-stage]');
  const journey = document.querySelector('.journey-section');
  const wireLight = stage?.querySelector('.flow-wire-light');
  const header = document.querySelector('.header');
  const clamp = value => Math.min(1, Math.max(0, value));
  let frame = 0;
  let stageTop = 0, journeyTop = 0, journeyHeight = 1;
  const measure = () => {
    stageTop = (stage?.getBoundingClientRect().top || 0) + window.scrollY;
    journeyTop = (journey?.getBoundingClientRect().top || 0) + window.scrollY;
    journeyHeight = journey?.offsetHeight || 1;
    requestUpdate();
  };
  const update = () => {
    frame = 0;
    const y = window.scrollY, height = window.innerHeight;
    if (reduced.matches) {
      home.style.removeProperty('--grid-shift');
      home.style.removeProperty('--product-tilt');
      wireLight?.style.removeProperty('--wire-progress');
      journey?.style.setProperty('--journey-progress', '1');
      return;
    }
    if (wireLight) {
      const wire = wireLight.getBoundingClientRect();
      const visibleTop = header?.getBoundingClientRect().bottom ?? 0;
      // Start at the bottom of the viewport and finish when the path leaves the visible area.
      const start = Math.max(0, y + wire.top - height);
      const end = y + wire.bottom - visibleTop;
      const progress = clamp((y - start) / Math.max(1, end - start));
      wireLight.style.setProperty('--wire-progress', progress.toFixed(4));
    }
    if (y < stageTop + (stage?.offsetHeight || 0) + height) {
      home.style.setProperty('--grid-shift', Math.min(y * .12, 100).toFixed(1) + 'px');
      home.style.setProperty('--product-tilt', (3 * (1 - clamp((y + height - stageTop) / height))).toFixed(2) + 'deg');
    }
    const progress = clamp((y + height * .8 - journeyTop) / Math.min(journeyHeight, height));
    journey?.style.setProperty('--journey-progress', progress.toFixed(3));
  };
  function requestUpdate() { if (!frame) frame = requestAnimationFrame(update); }
  window.addEventListener('scroll', requestUpdate, {passive:true});
  window.addEventListener('resize', measure, {passive:true});
  window.addEventListener('pageshow', measure);
  reduced.addEventListener('change', () => { setupReveal(); measure(); });
  measure();
})();

/* v2: автопереключение статусов, направленные переходы, автообновление счёта */
(() => {
  const reduced = matchMedia('(prefers-reduced-motion: reduce)');
  const sw = document.querySelector('.motion-product .preview-switches');
  if (sw && !reduced.matches) {
    const btns = [...sw.querySelectorAll('.preview-switch')], STEP = 2400;
    let i = 0, timer, visible = false, stopped = false, started = false;
    sw.style.setProperty('--step', STEP + 'ms');
    const run = () => {
      clearTimeout(timer);
      if (stopped || !visible || document.hidden) return sw.classList.remove('is-autoplay');
      if (!started) { started = true; btns[0].click(); }
      sw.classList.add('is-autoplay');
      timer = setTimeout(() => { i = (i + 1) % btns.length; btns[i].click(); run(); }, STEP);
    };
    sw.addEventListener('click', e => { if (e.isTrusted) { stopped = true; run(); } });
    new IntersectionObserver(([en]) => { visible = en.isIntersecting; run(); }, {threshold: .35}).observe(sw);
    document.addEventListener('visibilitychange', run);
  }
  if (document.querySelector('[data-auto-refresh]')) {
    const t = setInterval(async () => {
      if (document.hidden) return;
      try {
        const r = await fetch(location.href, {credentials: 'same-origin', cache: 'no-store', headers: {Accept: 'text/html'}});
        if (r.ok && !(await r.text()).includes('data-auto-refresh')) { clearInterval(t); location.reload(); }
      } catch {}
    }, 4000);
  }
})();

addEventListener('pointermove', e => {
  const c = e.target.closest?.('.control-card,.dashboard-stat-card,.dashboard-invoice-row,.journey-step>div');
  if (!c) return;
  const r = c.getBoundingClientRect();
  c.style.setProperty('--mx', e.clientX - r.left + 'px'); c.style.setProperty('--my', e.clientY - r.top + 'px');
}, {passive: true});

document.querySelectorAll('.product-metrics strong').forEach(el => {
  const n = el.firstChild, m = n?.nodeType === 3 && n.textContent.match(/\d+(\.\d+)?/);
  if (!m || matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  const end = parseFloat(m[0]), dec = (m[0].split('.')[1] || '').length, t0 = performance.now();
  const tick = t => {
    const p = Math.min(1, Math.max(0, (t - t0 - 500) / 1500));
    n.textContent = n.textContent.replace(/\d+(\.\d+)?/, (end * (1 - Math.pow(1 - p, 3))).toFixed(dec));
    if (p < 1) requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
});
