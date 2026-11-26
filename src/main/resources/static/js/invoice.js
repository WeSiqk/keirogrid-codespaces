'use strict';
document.getElementById('copy-checkout')?.addEventListener('click', async () => {
  const input = document.getElementById('checkout-url');
  const result = document.getElementById('copy-result');
  try { await navigator.clipboard.writeText(input.value); result.textContent = 'Ссылка скопирована.'; }
  catch { input.focus(); input.select(); result.textContent = 'Ссылка выделена. Нажмите Ctrl+C для копирования.'; }
});
