(() => {
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', () => {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    });
  }

  // Highlight active nav links
  const path = window.location.pathname;
  document.querySelectorAll('.nav-actions a, .mobile-bottom-nav a').forEach((a) => {
    const href = a.getAttribute('href');
    if (href && (path === href || (href.length > 6 && path.startsWith(href)))) {
      a.classList.add('active');
    }
  });

  // Mobile menu toggle
  const menuBtn = document.getElementById('btnMobileMenu');
  const navPanel = document.getElementById('mainNavActions');
  if (menuBtn && navPanel) {
    menuBtn.addEventListener('click', () => {
      navPanel.classList.toggle('open');
      menuBtn.setAttribute('aria-expanded', navPanel.classList.contains('open') ? 'true' : 'false');
    });
  }

  // PWA install prompt (hide if already running standalone or inside native WebView)
  const isStandalone = window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone === true;
  let deferredPrompt = null;
  const installBtn = document.getElementById('btnInstallPwa');
  if (isStandalone && installBtn) {
    installBtn.style.display = 'none';
  }
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferredPrompt = e;
    if (installBtn && !isStandalone) {
      installBtn.style.display = 'inline-flex';
    }
  });
  if (installBtn) {
    installBtn.addEventListener('click', async () => {
      if (deferredPrompt) {
        deferredPrompt.prompt();
        await deferredPrompt.userChoice.catch(() => {});
        deferredPrompt = null;
        installBtn.style.display = 'none';
      } else {
        alert('Trên iPhone/Safari: bấm nút Chia sẻ (□↑) rồi chọn "Thêm vào MH chính".\nTrên Android Chrome: mở menu ⋮ rồi chọn "Cài đặt ứng dụng" / "Thêm vào màn hình chính".');
      }
    });
  }

  // Prevent double-submit & give immediate button feedback (avoid stuck click perception)
  document.querySelectorAll('form').forEach((form) => {
    form.addEventListener('submit', (e) => {
      const submitter = e.submitter;
      if (submitter && submitter.dataset.confirm && !window.confirm(submitter.dataset.confirm)) {
        e.preventDefault();
        return;
      }
      if (submitter && !submitter.dataset.noLock) {
        if (!submitter.dataset.origText) {
          submitter.dataset.origText = submitter.textContent;
        }
        setTimeout(() => {
          submitter.disabled = true;
          submitter.textContent = 'Đang xử lý...';
        }, 0);
        setTimeout(() => {
          submitter.disabled = false;
          if (submitter.dataset.origText) submitter.textContent = submitter.dataset.origText;
        }, 8000);
      }
    });
  });
})();
