(function () {
  var root = document.getElementById('cc-root');
  var toggle = document.getElementById('cc-theme-toggle');

  // Dark mode: remembered in a cookie (and localStorage as backup). Light is the default.
  function readTheme() {
    var t = null;
    try { var m = document.cookie.match(/(?:^|; )cc-theme=(dark|light)/); if (m) t = m[1]; } catch (e) {}
    if (!t) { try { t = window.localStorage.getItem('cc-theme'); } catch (e) {} }
    return t === 'dark' ? 'dark' : 'light';
  }
  function applyTheme(t) {
    if (root) root.setAttribute('data-theme', t);
    // Match the whole page (including the area behind the iOS status bar and the
    // bounce area when scrolling past the top) to the theme.
    var bg = t === 'dark' ? '#18191B' : '#ECECEC';
    var d = document.documentElement;
    d.setAttribute('data-theme', t);
    d.style.colorScheme = t;
    d.style.backgroundColor = bg;
    var mt = document.querySelector('meta[name="theme-color"]');
    if (mt) mt.setAttribute('content', bg);
    if (toggle) toggle.checked = (t === 'dark');
  }
  function saveTheme(t) {
    try { document.cookie = 'cc-theme=' + t + '; max-age=31536000; path=/; SameSite=Lax'; } catch (e) {}
    try { window.localStorage.setItem('cc-theme', t); } catch (e) {}
  }
  applyTheme(readTheme());
  if (toggle) toggle.addEventListener('change', function () {
    var t = toggle.checked ? 'dark' : 'light';
    applyTheme(t);
    saveTheme(t);
  });
  window.addEventListener('storage', function (ev) {
    if (ev.key === 'cc-theme') applyTheme(ev.newValue === 'dark' ? 'dark' : 'light');
  });
  window.addEventListener('pageshow', function () { applyTheme(readTheme()); });

  // Scroll animation: items fade in as they come into view and reset when they leave.
  var mq = window.matchMedia('(prefers-reduced-motion: reduce)');
  if (mq.matches || !('IntersectionObserver' in window)) return;
  function isGroup(el) {
    return /grid-template-columns|flex-direction: column/.test(el.getAttribute('style') || '') && el.children.length > 1;
  }
  var targets = [];
  document.querySelectorAll('section').forEach(function (sec) {
    Array.prototype.forEach.call(sec.children, function (el) {
      if (el.tagName === 'DIV' && isGroup(el)) {
        Array.prototype.forEach.call(el.children, function (child, i) {
          child.setAttribute('data-delay', String((i % 4) * 90));
          targets.push(child);
        });
      } else {
        targets.push(el);
      }
    });
  });
  targets.forEach(function (el) { el.setAttribute('data-reveal', ''); });
  document.documentElement.setAttribute('data-cc-ready', '');
  var io = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      var el = e.target;
      if (mq.matches) { el.setAttribute('data-shown', ''); return; }
      if (e.isIntersecting && e.intersectionRatio >= 0.12) {
        el.style.transitionDelay = (el.getAttribute('data-delay') || '0') + 'ms';
        el.removeAttribute('data-from');
        el.setAttribute('data-shown', '');
        clearTimeout(el._ccT);
        el._ccT = setTimeout(function () { el.style.transitionDelay = ''; }, 1200);
      } else if (!e.isIntersecting) {
        clearTimeout(el._ccT);
        el.style.transitionDelay = '0ms';
        el.setAttribute('data-from', e.boundingClientRect.top < 0 ? 'top' : 'bottom');
        el.removeAttribute('data-shown');
      }
    });
  }, { threshold: [0, 0.12] });
  targets.forEach(function (el) { io.observe(el); });
  if (mq.addEventListener) mq.addEventListener('change', function (ev) {
    if (ev.matches) targets.forEach(function (el) { el.setAttribute('data-shown', ''); });
  });
})();

// Top bar menu for phones and small tablets.
(function () {
  var btn = document.querySelector('.cc-menu-btn');
  var menu = document.getElementById('cc-menu');
  if (!btn || !menu) return;
  function isOpen() { return btn.getAttribute('aria-expanded') === 'true'; }
  function setOpen(open, returnFocus) {
    btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    menu.classList.toggle('cc-open', open);
    if (!open && returnFocus) btn.focus();
    if (open) {
      var first = menu.querySelector('a, input');
      if (first) setTimeout(function () { first.focus({ preventScroll: true }); }, 60);
    }
  }
  btn.addEventListener('click', function (ev) { ev.stopPropagation(); setOpen(!isOpen()); });
  document.addEventListener('click', function (ev) {
    if (isOpen() && !menu.contains(ev.target) && ev.target !== btn) setOpen(false);
  });
  document.addEventListener('keydown', function (ev) {
    if (ev.key === 'Escape' && isOpen()) setOpen(false, true);
  });
  menu.addEventListener('click', function (ev) {
    if (ev.target.closest && ev.target.closest('a')) setOpen(false);
  });
  var mq = window.matchMedia('(max-width: 1000px)');
  function onChange() { if (!mq.matches) setOpen(false); }
  if (mq.addEventListener) mq.addEventListener('change', onChange); else if (mq.addListener) mq.addListener(onChange);
})();
