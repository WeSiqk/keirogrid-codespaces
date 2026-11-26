'use strict';
(() => {
  const portalLinks = [...document.querySelectorAll('.portal-nav a')];
  const activeLink = portalLinks.filter(link => {
    const path = new URL(link.href).pathname;
    return location.pathname === path || (!['/app', '/admin'].includes(path) && location.pathname.startsWith(path + '/'));
  }).sort((left, right) => right.pathname.length - left.pathname.length)[0];
  activeLink?.setAttribute('aria-current', 'page');
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
  const menu = document.querySelector('.mobile-menu');
  if (menu) {
    const summary = menu.querySelector('summary');
    const panel = menu.querySelector('.mobile-panel');
    let closing;
    const finishClose = () => {
      clearTimeout(closing);
      closing = undefined;
      menu.open = false;
      menu.classList.remove('is-closing');
      panel.inert = true;
    };
    const close = () => {
      if (!menu.open || closing) return;
      menu.classList.add('is-closing');
      panel.inert = true;
      closing = setTimeout(finishClose, reducedMotion.matches ? 0 : 220);
    };
    summary.addEventListener('click', event => {
      if (closing) {
        event.preventDefault();
        clearTimeout(closing);
        closing = undefined;
        menu.classList.remove('is-closing');
        panel.inert = false;
      } else if (menu.open) {
        event.preventDefault();
        close();
      }
    });
    menu.addEventListener('toggle', () => { panel.inert = !menu.open || Boolean(closing); });
    panel.inert = !menu.open;
    document.addEventListener('click', event => { if (!menu.contains(event.target)) close(); });
    document.addEventListener('keydown', event => {
      if (event.key === 'Escape' && menu.open) {
        close();
        summary.focus();
      }
    });
    panel.addEventListener('click', event => { if (event.target.closest('a')) close(); });
    window.matchMedia('(min-width: 1101px)').addEventListener('change', event => {
      if (event.matches) finishClose();
    });
  }

  const preview = document.querySelector('.invoice-preview');
  preview?.querySelectorAll('.preview-switch').forEach(button => {
    button.addEventListener('click', () => {
      preview.dataset.previewState = button.dataset.state;
      preview.querySelector('#preview-state').textContent = button.dataset.label;
      preview.querySelectorAll('.preview-switch').forEach(item => {
        item.setAttribute('aria-pressed', String(item === button));
      });
    });
  });

  const track = document.getElementById('reviews-track');
  if (track) {
    const ribbon = track.querySelector('.reviews-ribbon');
    const group = track.querySelector('.reviews-group');
    const copy = group.cloneNode(true);
    copy.setAttribute('aria-hidden', 'true');
    copy.inert = true;
    ribbon.append(copy);
    let hovered = false, focused = false, visible = false;
    const sync = () => {
      ribbon.classList.toggle('is-paused', reducedMotion.matches || hovered || focused || !visible || document.hidden);
    };
    track.addEventListener('pointerenter', event => { if (event.pointerType === 'mouse') { hovered = true; sync(); } });
    track.addEventListener('pointerleave', () => { hovered = false; sync(); });
    track.addEventListener('focusin', () => { focused = true; sync(); });
    track.addEventListener('focusout', event => { if (!track.contains(event.relatedTarget)) { focused = false; sync(); } });
    new IntersectionObserver(entries => { visible = entries[0].isIntersecting; sync(); }, {threshold: .1}).observe(track);
    document.addEventListener('visibilitychange', sync);
    reducedMotion.addEventListener('change', sync);
    sync();
    ribbon.classList.add('is-looping');
  }

  const progress = document.querySelector('.scroll-progress');
  if (progress) {
    let pending = false;
    const update = () => {
      const height = document.documentElement.scrollHeight - window.innerHeight;
      progress.value = height > 0 ? Math.min(100, Math.max(0, window.scrollY / height * 100)) : 0;
      pending = false;
    };
    window.addEventListener('scroll', () => {
      if (!pending) { pending = true; requestAnimationFrame(update); }
    }, {passive: true});
    window.addEventListener('resize', update);
    update();
  }
})();
