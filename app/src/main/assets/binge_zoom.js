// BingeAPI has no picture-mode URL parameter. Use its own controls once per embed.
(() => {
  if (location.origin !== 'https://bingeapi.st' || window === window.top ||
      !/^\/embed\/(?:movie\/(?:tt)?\d+|tv\/(?:tt)?\d+\/\d+\/\d+)$/.test(location.pathname)) return;
  function applyZoom() {
    const settings = document.querySelector('button[data-settings-btn]');
    const picture = document.querySelector('button[data-open="picture"]');
    const gate = picture?.closest('[data-gate]');
    const close = gate?.querySelector('[data-gate-detail] button[data-gate-close]');
    if (!settings || !close || gate.classList.contains('open')) return;
    const focus = document.activeElement;
    settings.click();
    requestAnimationFrame(() => {
      try {
        if (!gate.classList.contains('open')) return;
        picture.click();
        const zoom = document.querySelector('[data-pic-grp="fit"] button[data-v="cover"]');
        if (zoom && !zoom.classList.contains('is-active')) zoom.click();
      } finally {
        if (gate.classList.contains('open')) close.click();
        if (focus && focus !== document.body) focus.focus({preventScroll:true});
      }
    });
  }
  // Don't change the picture after the viewer starts interacting with the player.
  let interacted = false;
  const markInteraction = event => { if (event.isTrusted) interacted = true; };
  for (const type of ['pointerdown', 'keydown']) window.addEventListener(type, markInteraction, true);
  window.addEventListener('load', () => setTimeout(() => {
    for (const type of ['pointerdown', 'keydown']) window.removeEventListener(type, markInteraction, true);
    if (!interacted) applyZoom();
  }, 0), {once:true});
})();
