(() => {
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', () => {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    });
  }

  // Highlight active portal links & parent dropdowns
  const path = window.location.pathname;
  document.querySelectorAll('.portal-nav a[href]').forEach((a) => {
    const href = a.getAttribute('href');
    if (href && (path === href || (href.length > 6 && path.startsWith(href)))) {
      a.classList.add('active');
      const dropdown = a.closest('.nav-dropdown');
      if (dropdown) {
        dropdown.classList.add('active');
      }
    }
  });

  // Update breadcrumb title dynamically from page heading
  const bcTitle = document.getElementById('portalBreadcrumbTitle');
  if (bcTitle) {
    const h2 = document.querySelector('main .card h2, main h2');
    if (h2 && h2.textContent.trim()) {
      bcTitle.textContent = h2.textContent.trim();
    } else if (document.title) {
      bcTitle.textContent = document.title;
    }
  }

  // Mobile menu toggle
  const menuBtn = document.getElementById('btnMobileMenu');
  const navPanel = document.getElementById('mainNavActions');
  if (menuBtn && navPanel) {
    menuBtn.addEventListener('click', () => {
      navPanel.classList.toggle('open');
      menuBtn.setAttribute('aria-expanded', navPanel.classList.contains('open') ? 'true' : 'false');
    });
  }

  // Click / touch toggle for multi-level nav dropdowns
  document.querySelectorAll('.nav-dropdown-toggle').forEach((btn) => {
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      const parent = btn.closest('.nav-dropdown');
      const wasOpen = parent.classList.contains('open');
      document.querySelectorAll('.nav-dropdown.open').forEach((d) => {
        d.classList.remove('open');
        const t = d.querySelector('.nav-dropdown-toggle');
        if (t) t.setAttribute('aria-expanded', 'false');
      });
      if (!wasOpen) {
        parent.classList.add('open');
        btn.setAttribute('aria-expanded', 'true');
      }
    });
  });

  document.addEventListener('click', () => {
    document.querySelectorAll('.nav-dropdown.open').forEach((d) => {
      d.classList.remove('open');
      const t = d.querySelector('.nav-dropdown-toggle');
      if (t) t.setAttribute('aria-expanded', 'false');
    });
  });

  // PWA install prompt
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

  // Prevent double-submit & give immediate button feedback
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

  // --- OTP 6-BOX INPUT & EXPIRATION COUNTDOWN BAR ---
  const otpForm = document.getElementById('otpVerifyForm');
  const otpHidden = document.getElementById('code');
  const digitBoxes = Array.from(document.querySelectorAll('.otp-digit-box'));

  function syncOtpHidden() {
    if (!otpHidden) return;
    const val = digitBoxes.map((b) => b.value.replace(/\D/g, '').slice(0, 1)).join('');
    otpHidden.value = val;
    digitBoxes.forEach((b) => b.classList.toggle('filled', Boolean(b.value)));
  }

  if (digitBoxes.length === 6 && otpHidden) {
    digitBoxes.forEach((box, idx) => {
      box.addEventListener('input', (e) => {
        const clean = (e.target.value || '').replace(/\D/g, '');
        if (clean.length > 1) {
          for (let i = 0; i < 6; i++) {
            digitBoxes[i].value = clean[i] || '';
          }
          const focusIdx = Math.min(clean.length, 5);
          digitBoxes[focusIdx].focus();
        } else {
          box.value = clean;
          if (clean && idx < 5) {
            digitBoxes[idx + 1].focus();
          }
        }
        syncOtpHidden();
      });

      box.addEventListener('keydown', (e) => {
        if (e.key === 'Backspace' && !box.value && idx > 0) {
          digitBoxes[idx - 1].focus();
          digitBoxes[idx - 1].value = '';
          syncOtpHidden();
        } else if (e.key === 'ArrowLeft' && idx > 0) {
          digitBoxes[idx - 1].focus();
        } else if (e.key === 'ArrowRight' && idx < 5) {
          digitBoxes[idx + 1].focus();
        }
      });

      box.addEventListener('paste', (e) => {
        const text = (e.clipboardData || window.clipboardData)?.getData('text') || '';
        const digits = text.replace(/\D/g, '').slice(0, 6);
        if (digits.length > 0) {
          e.preventDefault();
          for (let i = 0; i < 6; i++) {
            digitBoxes[i].value = digits[i] || '';
          }
          digitBoxes[Math.min(digits.length - 1, 5)].focus();
          syncOtpHidden();
        }
      });
    });

    const quickFillBtn = document.getElementById('btnQuickFillOtp');
    if (quickFillBtn) {
      quickFillBtn.addEventListener('click', () => {
        const code = (quickFillBtn.dataset.code || '').replace(/\D/g, '').slice(0, 6);
        for (let i = 0; i < 6; i++) {
          digitBoxes[i].value = code[i] || '';
        }
        syncOtpHidden();
        digitBoxes[5].focus();
      });
    }

    if (otpForm) {
      otpForm.addEventListener('submit', (e) => {
        syncOtpHidden();
        if (!/^\d{6}$/.test(otpHidden.value)) {
          e.preventDefault();
          const warn = document.getElementById('otpClientHint');
          if (warn) {
            warn.textContent = 'Vui lòng nhập đủ 6 chữ số mã OTP.';
            warn.style.display = 'block';
          }
          const firstEmpty = digitBoxes.find((b) => !b.value) || digitBoxes[0];
          firstEmpty.focus();
        }
      });
    }
  }

  const timerBox = document.getElementById('otpCountdownBox');
  if (timerBox) {
    const ttlTotal = Math.max(1, Number(timerBox.dataset.ttl || '300'));
    let remain = Math.max(0, Number(timerBox.dataset.remaining || String(ttlTotal)));
    const badge = document.getElementById('otpTimerBadge');
    const fill = document.getElementById('otpTimerBar');
    const submitBtn = document.getElementById('btnSubmitOtp');
    const statusText = document.getElementById('otpTimerLabel');

    function fmtTime(sec) {
      const m = String(Math.floor(sec / 60)).padStart(2, '0');
      const s = String(sec % 60).padStart(2, '0');
      return `${m}:${s}`;
    }

    function renderTimer() {
      const pct = Math.max(0, Math.min(100, (remain / ttlTotal) * 100));
      if (badge) {
        badge.textContent = remain > 0 ? fmtTime(remain) : 'Hết hạn';
        badge.className = 'otp-timer-badge' + (remain <= 20 ? ' danger' : (remain <= 60 ? ' warn' : ''));
      }
      if (fill) {
        fill.style.width = pct.toFixed(1) + '%';
        fill.className = 'otp-timer-fill' + (remain <= 20 ? ' danger' : (remain <= 60 ? ' warn' : ''));
      }
      if (remain <= 0) {
        if (statusText) statusText.textContent = 'Mã OTP đã hết hạn — vui lòng gửi lại mã mới';
        if (submitBtn) {
          submitBtn.disabled = true;
          submitBtn.textContent = 'Mã OTP đã hết hạn';
        }
      }
    }

    renderTimer();
    const timerHandle = window.setInterval(() => {
      if (remain <= 0) {
        window.clearInterval(timerHandle);
        return;
      }
      remain -= 1;
      renderTimer();
    }, 1000);
  }
})();
