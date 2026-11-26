'use strict';
// This script runs in the head so arrival styles are set before the first paint.
(() => {
  const root = document.documentElement;
  const reduced = matchMedia('(prefers-reduced-motion: reduce)');
  const native = 'CSSViewTransitionRule' in window && 'onpagereveal' in window;
  root.dataset.pageMotion = native ? 'native' : 'fallback';

  if (native) {
    let activeTransition;
    addEventListener('pagereveal', ({viewTransition}) => {
      if (!viewTransition) return;
      if (reduced.matches) {
        viewTransition.skipTransition();
        return;
      }

      const activation = window.navigation?.activation;
      const back = activation?.navigationType === 'traverse' && activation.entry?.index < activation.from?.index;
      root.dataset.pageDirection = back ? 'back' : 'forward';
      root.dataset.pageArrival = 'swipe';
      activeTransition = viewTransition;
      const clear = () => {
        if (activeTransition === viewTransition) activeTransition = undefined;
      };
      viewTransition.finished.then(clear, clear);
    });
    addEventListener('pageswap', ({viewTransition}) => {
      if (reduced.matches) viewTransition?.skipTransition();
    });
    reduced.addEventListener('change', () => {
      if (reduced.matches) activeTransition?.skipTransition();
    });
    return;
  }

  const markerKey = 'keirogrid:page-motion';
  try {
    const timestamp = Number(sessionStorage.getItem(markerKey));
    sessionStorage.removeItem(markerKey);
    const age = Date.now() - timestamp;
    if (!reduced.matches && age >= 0 && age < 10000) root.dataset.pageArrival = 'swipe';
  } catch {
    // Storage can be disabled. The browser still follows the link normally.
  }

  document.addEventListener('click', event => {
    const anchor = event.target.closest?.('a[href]');
    if (!(anchor instanceof HTMLAnchorElement) || reduced.matches || event.defaultPrevented || event.button !== 0
      || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey
      || (anchor.target && anchor.target !== '_self') || anchor.hasAttribute('download')
      || anchor.closest('[data-no-transition]')) return;

    if ((anchor.protocol !== 'http:' && anchor.protocol !== 'https:') || anchor.origin !== location.origin
      || (anchor.pathname === location.pathname && anchor.search === location.search)) return;

    // The next page animates on arrival. Start navigation with the browser's default action.
    try { sessionStorage.setItem(markerKey, String(Date.now())); } catch {}
  });
})();
