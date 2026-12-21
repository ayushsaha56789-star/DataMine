// Applies the saved theme and accent before the first paint, so light-theme users see no dark flash. Loaded from
// index.html as a file: DataMine's Content-Security-Policy allows no inline script.
(function () {
  try {
    var mode = localStorage.getItem('dm.theme');
    var accent = localStorage.getItem('dm.accent');
    var dark =
      mode === 'light' ? false : mode === 'dark' || !mode ? true : !matchMedia('(prefers-color-scheme: light)').matches;
    document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
    if (/^(violet|lime|sunset|ocean|mint)$/.test(accent || '')) {
      document.documentElement.setAttribute('data-accent', accent);
    }
  } catch (e) {}
})();
