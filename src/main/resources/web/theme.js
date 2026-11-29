// Runs before first paint so the page never flashes the wrong theme.
(function () {
  var theme = 'light';
  try {
    var asked = new URLSearchParams(location.search).get('theme');
    var saved = localStorage.getItem('cellar.theme');
    theme = asked || saved || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  } catch (e) { /* private mode: fall back to light */ }
  document.documentElement.dataset.theme = theme === 'dark' ? 'dark' : 'light';
})();
