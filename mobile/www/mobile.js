(() => {
  const DEFAULT_SERVER = 'https://192.168.0.101:8443';
  const K_SERVER = 'examface_server_url';
  const K_TOKEN = 'examface_access_token';
  const K_USER = 'examface_user';

  const state = {
    serverUrl: (localStorage.getItem(K_SERVER) || DEFAULT_SERVER).replace(/\/+$/, ''),
    token: localStorage.getItem(K_TOKEN) || '',
    user: JSON.parse(localStorage.getItem(K_USER) || 'null'),
    preOtpToken: '',
    activeTab: '',
    studentData: null,
    proctorSessions: [],
    activeRoomSessionId: Number(localStorage.getItem('examface_room_id') || '0') || null,
    roomOverview: null,
    staffData: null,
    notifications: [],
    unreadCount: 0,
    photoCache: {},
    camStream: null,
    camFacing: 'user',
    qrLoop: null,
    qrScanning: false,
    scanSessionToken: null,
    scanTimer: null,
    scanRemain: 0,
    scanBanner: null,
    recheckTaskId: null,
    recheckLabel: '',
    deviceId: localStorage.getItem('examface_dev_id') || (() => {
      const id = 'MOB-' + Math.random().toString(36).slice(2, 10).toUpperCase();
      localStorage.setItem('examface_dev_id', id);
      return id;
    })()
  };

  const root = document.getElementById('appRoot');
  const canvas = document.createElement('canvas');
  const ctx = canvas.getContext('2d', { willReadFrequently: true });

  function esc(v) {
    const d = document.createElement('div');
    d.textContent = v == null ? '' : String(v);
    return d.innerHTML;
  }

  async function api(path, opts = {}) {
    const headers = Object.assign({}, opts.headers || {});
    if (state.token) {
      headers['Authorization'] = 'Bearer ' + state.token;
    }
    if (opts.json !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    const resp = await fetch(state.serverUrl + path, {
      method: opts.method || (opts.json !== undefined ? 'POST' : 'GET'),
      headers,
      body: opts.json !== undefined ? JSON.stringify(opts.json) : opts.body
    });
    if (resp.status === 401 && !path.startsWith('/api/mobile/auth/')) {
      clearSession();
      render();
      throw new Error('Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại.');
    }
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok && data.ok === undefined) {
      data.ok = false;
    }
    return { status: resp.status, ok: resp.ok && data.ok !== false, data };
  }

  function clearSession() {
    stopCamera();
    state.token = '';
    state.user = null;
    state.preOtpToken = '';
    localStorage.removeItem(K_TOKEN);
    localStorage.removeItem(K_USER);
  }

  function stopCamera() {
    state.qrScanning = false;
    if (state.qrLoop) {
      cancelAnimationFrame(state.qrLoop);
      state.qrLoop = null;
    }
    if (state.scanTimer) {
      clearInterval(state.scanTimer);
      state.scanTimer = null;
    }
    if (state.camStream) {
      state.camStream.getTracks().forEach((t) => t.stop());
      state.camStream = null;
    }
  }

  function setAlert(elId, kind, msg) {
    const el = document.getElementById(elId);
    if (!el) return;
    el.className = 'banner banner-' + kind;
    el.innerHTML = esc(msg);
    el.classList.remove('hidden');
  }

  // --- AUTH SCREENS ---

  function renderAuth() {
    document.body.className = 'auth-mode';
    const isOtp = Boolean(state.preOtpToken);
    root.innerHTML = `
      <div class="auth-wrap">
        <div class="card" style="width:100%;max-width:420px;">
          <div class="row-between" style="margin-bottom:0.4rem;">
            <h2>ExamFace Mobile</h2>
            <span class="badge">${isOtp ? 'Bước 2/2 OTP' : 'Bước 1/2'}</span>
          </div>
          <p class="muted" style="margin-top:0;">Ứng dụng thi cử &amp; xác thực khuôn mặt chống thi hộ.</p>

          <div id="authMsg" class="banner hidden"></div>

          ${!isOtp ? `
            <div class="fg">
              <label for="inpUser">Tên đăng nhập (MSSV / Mã GV / CB)</label>
              <input id="inpUser" type="text" placeholder="sv001 / proctor01 / staff01" autocomplete="username">
            </div>
            <div class="fg">
              <label for="inpPass">Mật khẩu</label>
              <input id="inpPass" type="password" placeholder="Nhập mật khẩu" autocomplete="current-password">
            </div>
            <button id="btnLogin" type="button" class="btn btn-primary btn-full">Đăng nhập &amp; Nhận OTP</button>
          ` : `
            <div id="otpDevBox" class="banner banner-warn ${state.devOtp ? '' : 'hidden'}">
              OTP Demo: <strong>${esc(state.devOtp || '')}</strong>
            </div>
            <div class="fg">
              <label for="inpOtp">Nhập mã OTP (6 số)</label>
              <input id="inpOtp" type="text" inputmode="numeric" maxlength="6" placeholder="123456">
            </div>
            <div class="row">
              <button id="btnVerifyOtp" type="button" class="btn btn-primary" style="flex:2;">Xác nhận OTP</button>
              <button id="btnResendOtp" type="button" class="btn btn-secondary" style="flex:1;">Gửi lại</button>
            </div>
            <button id="btnBackLogin" type="button" class="btn btn-secondary btn-sm btn-full" style="margin-top:0.6rem;">Quay lại</button>
          `}

          <details style="margin-top:0.9rem;">
            <summary class="muted" style="cursor:pointer;">Cấu hình máy chủ (${esc(state.serverUrl)})</summary>
            <div style="margin-top:0.55rem;">
              <input id="inpServer" type="url" value="${esc(state.serverUrl)}" style="margin-bottom:0.45rem;">
              <div class="row">
                <button id="btnTestServer" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Lưu &amp; Kiểm tra kết nối</button>
              </div>
              <p class="muted" style="margin:0.45rem 0 0 0;font-size:0.78rem;">
                Trên iPhone chạy LAN HTTPS tự ký: cài 1 lần chứng chỉ tại <code>${esc(state.serverUrl)}/cert/exam-dev.cer</code> qua Safari → Cài đặt → Tin cậy.
              </p>
            </div>
          </details>
        </div>
      </div>
    `;

    document.getElementById('btnTestServer')?.addEventListener('click', async () => {
      const val = (document.getElementById('inpServer').value || '').trim().replace(/\/+$/, '');
      if (!val.startsWith('http://') && !val.startsWith('https://')) {
        setAlert('authMsg', 'red', 'Địa chỉ máy chủ phải bắt đầu bằng https:// hoặc http://');
        return;
      }
      state.serverUrl = val;
      localStorage.setItem(K_SERVER, val);
      try {
        const res = await api('/api/mobile/auth/ping');
        setAlert('authMsg', res.ok ? 'green' : 'red',
          res.ok ? 'Kết nối thành công tới ' + val : 'Không phản hồi hợp lệ từ máy chủ.');
      } catch (e) {
        setAlert('authMsg', 'red', 'Không kết nối được (' + e.message + '). Nếu dùng iPhone với cert dev tự ký, hãy cài exam-dev.cer trên Safari trước.');
      }
    });

    document.getElementById('btnLogin')?.addEventListener('click', async () => {
      const u = document.getElementById('inpUser').value.trim();
      const p = document.getElementById('inpPass').value;
      if (!u || !p) {
        setAlert('authMsg', 'red', 'Vui lòng nhập đầy đủ tài khoản và mật khẩu.');
        return;
      }
      const btn = document.getElementById('btnLogin');
      btn.disabled = true;
      btn.textContent = 'Đang đăng nhập...';
      try {
        const { ok, data } = await api('/api/mobile/auth/login', { json: { username: u, password: p } });
        if (!ok) {
          setAlert('authMsg', 'red', data.message || 'Đăng nhập thất bại.');
          return;
        }
        state.preOtpToken = data.preOtpToken;
        state.devOtp = data.devOtpPreview || '';
        renderAuth();
      } catch (err) {
        setAlert('authMsg', 'red', 'Lỗi kết nối: ' + err.message);
      } finally {
        btn.disabled = false;
        btn.textContent = 'Đăng nhập & Nhận OTP';
      }
    });

    document.getElementById('btnVerifyOtp')?.addEventListener('click', async () => {
      const code = document.getElementById('inpOtp').value.trim();
      if (!code) {
        setAlert('authMsg', 'red', 'Vui lòng nhập mã OTP 6 chữ số.');
        return;
      }
      const btn = document.getElementById('btnVerifyOtp');
      btn.disabled = true;
      try {
        const { ok, data } = await api('/api/mobile/auth/otp-verify', {
          json: { preOtpToken: state.preOtpToken, code }
        });
        if (!ok) {
          setAlert('authMsg', 'red', data.message || 'OTP không hợp lệ.');
          return;
        }
        state.token = data.accessToken;
        state.user = data.user;
        state.preOtpToken = '';
        state.devOtp = '';
        localStorage.setItem(K_TOKEN, state.token);
        localStorage.setItem(K_USER, JSON.stringify(state.user));
        state.activeTab = defaultTabForRole(state.user.role);
        await loadRoleData();
        render();
      } catch (err) {
        setAlert('authMsg', 'red', 'Lỗi xác thực: ' + err.message);
      } finally {
        btn.disabled = false;
      }
    });

    document.getElementById('btnResendOtp')?.addEventListener('click', async () => {
      try {
        const { ok, data } = await api('/api/mobile/auth/otp-resend', {
          json: { preOtpToken: state.preOtpToken }
        });
        if (ok) {
          state.devOtp = data.devOtpPreview || '';
          renderAuth();
          setAlert('authMsg', 'green', 'Đã gửi lại mã OTP mới.');
        } else {
          setAlert('authMsg', 'red', data.message || 'Không gửi lại được OTP.');
        }
      } catch (err) {
        setAlert('authMsg', 'red', err.message);
      }
    });

    document.getElementById('btnBackLogin')?.addEventListener('click', () => {
      state.preOtpToken = '';
      state.devOtp = '';
      renderAuth();
    });
  }

  function defaultTabForRole(role) {
    if (role === 'STUDENT') return 'st_home';
    if (role === 'PROCTOR') return 'pr_sessions';
    return 'sf_monitor';
  }

  async function loadRoleData() {
    if (!state.user) return;
    if (state.user.role === 'STUDENT') {
      const r = await api('/api/mobile/student/home');
      if (r.ok) {
        state.studentData = r.data;
        state.unreadCount = r.data.unreadNotifications || 0;
        for (const p of (r.data.profiles || [])) {
          if (p.hasPhoto && !state.photoCache['st_' + p.id]) {
            api('/api/mobile/student/photo/' + p.id).then((imgR) => {
              if (imgR.ok) {
                state.photoCache['st_' + p.id] = imgR.data.dataUrl;
                if (state.activeTab === 'st_profile') renderMain();
              }
            }).catch(() => {});
          }
        }
      }
    } else if (state.user.role === 'PROCTOR') {
      const r = await api('/api/mobile/proctor/sessions');
      if (r.ok) {
        state.proctorSessions = r.data.assignments || [];
        state.unreadCount = r.data.unreadNotifications || 0;
        if (!state.activeRoomSessionId && state.proctorSessions.length > 0) {
          state.activeRoomSessionId = state.proctorSessions[0].roomSessionId;
        }
      }
      if (state.activeRoomSessionId) {
        const ov = await api('/api/mobile/proctor/sessions/' + state.activeRoomSessionId + '/overview');
        if (ov.ok) {
          state.roomOverview = ov.data;
          loadRedPhotos(ov.data);
        }
      }
    } else if (state.user.role === 'STAFF') {
      const r = await api('/api/mobile/staff/monitor');
      if (r.ok) {
        state.staffData = r.data;
        state.unreadCount = r.data.unreadNotifications || 0;
      }
    }
    const nRes = await api('/api/mobile/notifications');
    if (nRes.ok) {
      state.notifications = nRes.data.items || [];
      state.unreadCount = nRes.data.unreadCount || 0;
    }
  }

  function loadRedPhotos(overview) {
    const sid = overview?.roomSession?.id;
    if (!sid) return;
    const redList = (overview.tickets || []).filter((t) => t.status === 'FLAGGED_RED' || (t.noFaceBypassAllowed && !t.terminalLocked));
    for (const t of redList) {
      const key = 'pr_' + sid + '_' + t.id;
      if (!state.photoCache[key]) {
        api(`/api/mobile/proctor/sessions/${sid}/tickets/${t.id}/photo`).then((res) => {
          if (res.ok) {
            state.photoCache[key] = res.data.dataUrl;
            if (state.activeTab === 'pr_station') renderMain();
          }
        }).catch(() => {});
      }
    }
  }

  // --- MAIN SHELL ---

  function render() {
    if (!state.token || !state.user) {
      renderAuth();
      return;
    }
    if (!state.activeTab) {
      state.activeTab = defaultTabForRole(state.user.role);
    }
    renderMain();
  }

  function renderMain() {
    document.body.className = '';
    const tabs = getTabsForRole(state.user.role);
    root.innerHTML = `
      <header class="app-header">
        <div>
          <div class="app-title">ExamFace</div>
          <div class="app-subtitle">${esc(state.user.fullName)} · ${esc(state.user.roleDisplay)}</div>
        </div>
        <button id="btnAppLogout" type="button" class="btn-ghost">Đăng xuất</button>
      </header>

      <main class="main-wrap">
        <div id="appAlert" class="banner hidden"></div>
        ${renderTabBody()}
      </main>

      <nav class="tab-bar">
        ${tabs.map((tb) => `
          <button type="button" class="tab-btn ${state.activeTab === tb.id ? 'active' : ''}" data-tab="${tb.id}">
            <span class="tab-pill">${esc(tb.label)}</span>
          </button>
        `).join('')}
      </nav>
    `;

    document.getElementById('btnAppLogout')?.addEventListener('click', async () => {
      try { await api('/api/mobile/auth/logout', { method: 'POST' }); } catch (_) {}
      clearSession();
      render();
    });

    document.querySelectorAll('.tab-btn').forEach((b) => {
      b.addEventListener('click', async () => {
        const nextTab = b.dataset.tab;
        if (nextTab !== 'pr_station' && nextTab !== 'pr_ops') {
          stopCamera();
        }
        state.activeTab = nextTab;
        renderMain();
      });
    });

    bindTabEvents();
  }

  function getTabsForRole(role) {
    const nLabel = state.unreadCount > 0 ? `TB (${state.unreadCount})` : 'Thông báo';
    if (role === 'STUDENT') {
      return [
        { id: 'st_home', label: 'Trang chủ' },
        { id: 'st_profile', label: 'Hồ sơ mặt' },
        { id: 'st_tickets', label: 'Vé QR' },
        { id: 'notifs', label: nLabel }
      ];
    }
    if (role === 'PROCTOR') {
      return [
        { id: 'pr_sessions', label: 'Ca thi' },
        { id: 'pr_station', label: 'Trạm quét' },
        { id: 'pr_ops', label: 'Quét lại & BB' },
        { id: 'notifs', label: nLabel }
      ];
    }
    return [
      { id: 'sf_monitor', label: 'Theo dõi phòng' },
      { id: 'notifs', label: nLabel }
    ];
  }

  function renderTabBody() {
    switch (state.activeTab) {
      case 'st_home': return renderStudentHome();
      case 'st_profile': return renderStudentProfile();
      case 'st_tickets': return renderStudentTickets();
      case 'pr_sessions': return renderProctorSessions();
      case 'pr_station': return renderProctorStation();
      case 'pr_ops': return renderProctorOps();
      case 'sf_monitor': return renderStaffMonitor();
      case 'notifs': return renderNotifications();
      default: return '<div class="card">Đang tải...</div>';
    }
  }

  // --- STUDENT SCREENS ---

  function renderStudentHome() {
    const d = state.studentData;
    if (!d) return '<div class="card">Đang tải hồ sơ sinh viên...</div>';
    const activePhotos = (d.profiles || []).filter((p) => p.status === 'APPROVED' && p.active).length;
    const validTickets = (d.tickets || []).filter((t) => !t.terminalLocked).length;
    return `
      <div class="card hero-card">
        <div class="muted">Sinh viên dự thi</div>
        <h2 style="font-size:1.25rem;margin:0.2rem 0;">${esc(d.student.fullName)}</h2>
        <div class="muted">MSSV: <strong>${esc(d.student.studentCode)}</strong> · Lớp ${esc(d.student.className)}</div>
      </div>

      <div class="stat-grid">
        <div class="stat-box">
          <div class="muted">Đồng ý dữ liệu</div>
          <div style="margin-top:0.35rem;">
            <span class="badge ${d.activeConsent ? 'badge-green' : 'badge-red'}">
              ${d.activeConsent ? 'Đã đồng ý' : 'Chưa đồng ý'}
            </span>
          </div>
        </div>
        <div class="stat-box">
          <div class="muted">Ảnh thẻ hợp lệ</div>
          <div class="stat-val">${activePhotos}</div>
        </div>
        <div class="stat-box">
          <div class="muted">Vé QR sẵn sàng</div>
          <div class="stat-val">${validTickets}</div>
        </div>
        <div class="stat-box">
          <div class="muted">Thông báo mới</div>
          <div class="stat-val">${state.unreadCount}</div>
        </div>
      </div>

      <div class="card">
        <h3>Thao tác nhanh</h3>
        <div class="row">
          <button type="button" class="btn btn-primary btn-sm" style="flex:1;" onclick="window.__goTab('st_profile')">Ảnh thẻ &amp; Đồng ý</button>
          <button type="button" class="btn btn-secondary btn-sm" style="flex:1;" onclick="window.__goTab('st_tickets')">Mở Vé QR dự thi</button>
        </div>
      </div>
    `;
  }

  function renderStudentProfile() {
    const d = state.studentData;
    if (!d) return '<div class="card">Đang tải...</div>';
    return `
      <div class="card">
        <h3>1. Đồng ý sử dụng dữ liệu khuôn mặt</h3>
        ${d.activeConsent ? `
          <div class="banner banner-green">
            Đã đồng ý (${esc(d.activeConsent.version)}). Hạn lưu: ${esc(d.activeConsent.retentionExpiresAt.slice(0, 10))}
          </div>
          <button id="btnRevokeConsent" type="button" class="btn btn-danger btn-sm btn-full">Rút đồng ý &amp; Xóa dữ liệu khuôn mặt</button>
        ` : `
          <p class="muted">Bạn cần đồng ý dùng khuôn mặt để tải ảnh thẻ điểm danh.</p>
          <div class="fg">
            <label for="inpRetention">Thời hạn lưu trữ (ngày)</label>
            <input id="inpRetention" type="number" min="1" max="${d.maxRetentionDays}" value="${d.defaultRetentionDays}">
          </div>
          <button id="btnAgreeConsent" type="button" class="btn btn-primary btn-full">Tôi đồng ý sử dụng dữ liệu khuôn mặt</button>
        `}
      </div>

      <div class="card">
        <h3>2. Tải ảnh thẻ khuôn mặt</h3>
        ${d.activeConsent ? `
          <div class="fg">
            <input id="inpStudentPhoto" type="file" accept="image/*" capture="user">
          </div>
          <button id="btnUploadStudentPhoto" type="button" class="btn btn-primary btn-full">Chụp / Tải ảnh thẻ lên</button>
        ` : '<p class="muted">Hãy xác nhận đồng ý ở bước 1 trước khi tải ảnh.</p>'}
      </div>

      <div class="card">
        <h3>Lịch sử hồ sơ ảnh (${(d.profiles || []).length})</h3>
        ${(d.profiles || []).map((p) => `
          <div style="border-top:1px solid var(--border);padding-top:0.75rem;margin-top:0.75rem;">
            <div class="row-between">
              <strong>Hồ sơ #${p.id}</strong>
              <span class="badge ${p.status === 'APPROVED' ? 'badge-green' : (p.status === 'REJECTED' || p.status === 'EXPIRED' ? 'badge-red' : 'badge-warn')}">${esc(p.statusDisplay)}</span>
            </div>
            ${state.photoCache['st_' + p.id] ? `<img src="${state.photoCache['st_' + p.id]}" alt="Ảnh thẻ" style="width:100%;max-height:190px;object-fit:contain;border-radius:10px;margin:0.5rem 0;border:1px solid var(--border);">` : ''}
            <div class="muted">Điểm chất lượng: ${p.qualityScore ?? 'Chưa chấm'} ${p.rejectReason ? '· Từ chối: ' + esc(p.rejectReason) : ''}</div>
          </div>
        `).join('') || '<p class="muted">Chưa có ảnh thẻ nào.</p>'}
      </div>
    `;
  }

  function renderStudentTickets() {
    const tickets = state.studentData?.tickets || [];
    if (tickets.length === 0) {
      return '<div class="card"><p class="muted">Bạn chưa có lịch thi hoặc vé QR nào được phát hành.</p></div>';
    }
    return tickets.map((t) => `
      <div class="card">
        <div class="row-between">
          <strong>${esc(t.subjectCode + ' - ' + t.subjectName)}</strong>
          <span class="badge ${t.status === 'VERIFIED_GREEN' || t.status === 'MANUAL_APPROVED' ? 'badge-green' : (t.terminalLocked ? 'badge-red' : 'badge-warn')}">${esc(t.statusDisplay)}</span>
        </div>
        <p class="muted" style="margin:0.45rem 0;">
          Phòng <strong>${esc(t.roomCode)}</strong> · Ghế/SBD <strong>${esc(t.seatNumber)}</strong><br>
          Ca ${esc(t.shiftCode)} · ${esc(t.examDate)} (${esc(t.timeWindow)})
        </p>
        ${!t.terminalLocked && t.qrDataUrl ? `
          <img class="qr-frame" src="${t.qrDataUrl}" alt="Vé QR">
          <div class="muted" style="font-size:0.72rem;word-break:break-all;text-align:center;">${esc(t.qrPayload)}</div>
        ` : ''}
        ${t.revokedReason ? `<div class="banner banner-red" style="margin-top:0.5rem;">${esc(t.revokedReason)}</div>` : ''}
      </div>
    `).join('');
  }

  // --- PROCTOR SCREENS ---

  function renderProctorSessions() {
    const list = state.proctorSessions || [];
    if (list.length === 0) {
      return '<div class="card"><p class="muted">Bạn chưa được phân công coi thi phòng nào.</p></div>';
    }
    return list.map((a) => `
      <div class="card">
        <div class="row-between">
          <strong>Phòng ${esc(a.roomCode)} — ${esc(a.shiftCode)}</strong>
          <span class="badge ${a.checkinStatus === 'CHECKED_IN' ? 'badge-green' : 'badge-warn'}">${esc(a.checkinStatusDisplay)}</span>
        </div>
        <p class="muted" style="margin:0.4rem 0;">
          ${esc(a.subjectCode + ' - ' + a.subjectName)}<br>
          ${esc(a.examDate)} (${esc(a.timeWindow)}) · Trạm: <strong>${esc(a.stationStatusDisplay)}</strong>
        </p>
        <div class="row">
          ${a.checkinStatus === 'ASSIGNED' ? `
            <button type="button" class="btn btn-primary btn-sm" style="flex:1;" data-checkin="${a.roomSessionId}">Check-in phòng</button>
          ` : `
            ${a.stationStatus !== 'OPEN' ? `<button type="button" class="btn btn-primary btn-sm" style="flex:1;" data-open="${a.roomSessionId}">Mở trạm quét</button>` : ''}
            <button type="button" class="btn btn-primary btn-sm" style="flex:1;" data-enter="${a.roomSessionId}">Vào Trạm quét</button>
            <button type="button" class="btn btn-secondary btn-sm" style="flex:1;" data-ops="${a.roomSessionId}">Quét lại / Biên bản</button>
          `}
        </div>
      </div>
    `).join('');
  }

  function renderProctorStation() {
    const ov = state.roomOverview;
    if (!ov) {
      return `<div class="card"><p class="muted">Hãy vào tab Ca thi, bấm Check-in và chọn một phòng để mở Trạm quét.</p></div>`;
    }
    const rs = ov.roomSession;
    const redCases = (ov.tickets || []).filter((t) => t.status === 'FLAGGED_RED' || (t.noFaceBypassAllowed && !t.terminalLocked));
    const sb = state.scanBanner || { kind: 'warn', title: 'Sẵn sàng quét', detail: 'Bật camera để quét QR rồi chụp mặt xác thực 1:1.' };

    return `
      <div class="card">
        <div class="row-between">
          <div>
            <strong>Phòng ${esc(rs.roomCode)} (${esc(rs.shiftCode)})</strong>
            <div class="muted">${esc(rs.subjectName)}</div>
          </div>
          <span class="badge ${rs.stationStatus === 'OPEN' ? 'badge-green' : 'badge-red'}">${esc(rs.stationStatusDisplay)}</span>
        </div>
        <div class="row" style="margin-top:0.6rem;">
          ${rs.stationStatus !== 'OPEN' ? `<button type="button" class="btn btn-primary btn-sm" data-ststatus="OPEN">Mở trạm</button>` : `<button type="button" class="btn btn-secondary btn-sm" data-ststatus="PAUSED">Tạm dừng</button>`}
          <button type="button" class="btn btn-danger btn-sm" data-ststatus="CLOSED">Đóng trạm</button>
        </div>
      </div>

      <div class="card">
        <div id="scanBanner" class="banner banner-${sb.kind}">
          <strong>${esc(sb.title)}</strong><br>${esc(sb.detail)}
        </div>

        <div class="video-box">
          <video id="mobVideo" playsinline autoplay muted></video>
        </div>

        <div class="row" style="margin-bottom:0.65rem;">
          <button id="btnMobStartCam" type="button" class="btn btn-primary btn-sm" style="flex:1;">${state.camStream ? 'Đang bật Camera' : 'Bật Camera'}</button>
          <button id="btnMobSwitchCam" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Đổi Trước/Sau</button>
        </div>

        ${state.scanSessionToken ? `
          <div class="banner banner-warn">
            Thí sinh: <strong>${esc(state.scanStudentLabel)}</strong> · Còn <strong>${state.scanRemain}s</strong>
            <div class="row" style="margin-top:0.55rem;">
              <button id="btnMobVerifyFace" type="button" class="btn btn-primary btn-sm" style="flex:2;">Chụp &amp; Xác thực 1:1</button>
              <button id="btnMobCancelScan" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Hủy</button>
            </div>
          </div>
        ` : ''}

        <details>
          <summary class="muted" style="cursor:pointer;">Nhập chuỗi QR thủ công (fallback)</summary>
          <div class="row" style="margin-top:0.45rem;">
            <input id="inpManualQr" type="text" placeholder="EX1|uuid|sig" style="flex:2;">
            <button id="btnMobManualQr" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Quét QR</button>
          </div>
        </details>
      </div>

      <div class="card">
        <h3>Ca Đỏ &amp; Lối không dùng mặt (${redCases.length})</h3>
        ${redCases.length === 0 ? '<p class="muted">Không có ca cần xử lý thủ công.</p>' : redCases.map((t) => `
          <div style="border:1px solid #fecaca;border-radius:12px;padding:0.75rem;margin-bottom:0.65rem;">
            <strong>${esc(t.studentCode)} - ${esc(t.fullName)}</strong> (Ghế ${esc(t.seatNumber)} · CCCD: ${esc(t.idCardNumber || 'N/A')})
            ${state.photoCache['pr_' + rs.id + '_' + t.id] ? `<img src="${state.photoCache['pr_' + rs.id + '_' + t.id]}" style="width:100%;max-height:150px;object-fit:contain;border-radius:8px;margin:0.45rem 0;">` : ''}
            <input id="redReason_${t.id}" type="text" placeholder="Nhập lý do đối chiếu CCCD..." style="margin-bottom:0.45rem;">
            <div class="row">
              <button type="button" class="btn btn-primary btn-sm" style="flex:1;" data-redapprove="${t.id}" data-method="${t.noFaceBypassAllowed ? 'NO_FACE_BYPASS' : 'MANUAL_OVERRIDE'}">Cho vào</button>
              <button type="button" class="btn btn-danger btn-sm" style="flex:1;" data-redreject="${t.id}">Từ chối</button>
            </div>
          </div>
        `).join('')}
      </div>

      <div class="card">
        <h3>Danh sách phòng (${(ov.tickets || []).length})</h3>
        ${(ov.tickets || []).map((t) => `
          <div class="row-between" style="border-top:1px solid var(--border);padding:0.5rem 0;">
            <div><strong>${esc(t.studentCode)}</strong> · ${esc(t.fullName)} <span class="muted">(${esc(t.seatNumber)})</span></div>
            <span class="badge ${t.checkedIn ? 'badge-green' : (t.status === 'FLAGGED_RED' || t.status === 'MANUAL_REJECTED' ? 'badge-red' : '')}">${esc(t.statusDisplay)}</span>
          </div>
        `).join('')}
      </div>
    `;
  }

  function renderProctorOps() {
    const ov = state.roomOverview;
    if (!ov) {
      return '<div class="card"><p class="muted">Chọn một phòng đã check-in ở tab Ca thi trước.</p></div>';
    }
    const pendingRechecks = (ov.rechecks || []).filter((r) => r.status === 'PENDING');
    return `
      <div class="card">
        <h3>Quét lại giữa/cuối ca (Không cần QR)</h3>
        <div class="row" style="margin-bottom:0.75rem;">
          <input id="inpRandCount" type="number" min="1" max="10" value="2" style="width:80px;">
          <button id="btnMobRandomRecheck" type="button" class="btn btn-primary btn-sm" style="flex:1;">Chọn ngẫu nhiên</button>
        </div>

        <div class="fg">
          <select id="selSuspectTicket">
            <option value="">-- Chọn SV đánh dấu nghi ngờ --</option>
            ${(ov.eligibleRecheckTickets || []).map((e) => `<option value="${e.id}">${esc(e.label)}</option>`).join('')}
          </select>
        </div>
        <div class="row" style="margin-bottom:0.75rem;">
          <input id="inpSuspectReason" type="text" placeholder="Lý do nghi ngờ..." style="flex:2;">
          <button id="btnMobSuspect" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Đánh dấu</button>
        </div>

        ${pendingRechecks.length > 0 ? `
          <div class="video-box"><video id="mobRecheckVideo" playsinline autoplay muted></video></div>
          <div class="row" style="margin-bottom:0.5rem;">
            <button id="btnRecheckCam" type="button" class="btn btn-secondary btn-sm" style="flex:1;">Bật Camera</button>
            <button id="btnRecheckShot" type="button" class="btn btn-primary btn-sm" style="flex:2;" ${state.recheckTaskId ? '' : 'disabled'}>
              ${state.recheckTaskId ? 'Chụp quét lại #' + state.recheckTaskId : 'Chọn SV bên dưới'}
            </button>
          </div>
        ` : ''}

        ${(ov.rechecks || []).map((rt) => `
          <div class="row-between" style="border-top:1px solid var(--border);padding:0.55rem 0;">
            <div>
              <strong>${esc(rt.studentCode)} - ${esc(rt.fullName)}</strong><br>
              <span class="muted">${esc(rt.triggerType)} · ${esc(rt.note)}</span>
            </div>
            <div class="row">
              <span class="badge ${rt.status === 'COMPLETED_GREEN' ? 'badge-green' : (rt.status === 'COMPLETED_RED' ? 'badge-red' : 'badge-warn')}">${esc(rt.statusDisplay)}</span>
              ${rt.status === 'PENDING' ? `<button type="button" class="btn btn-primary btn-sm" data-pickrecheck="${rt.id}" data-label="${esc(rt.studentCode)}">Quét</button>` : ''}
            </div>
          </div>
        `).join('') || '<p class="muted">Chưa có yêu cầu quét lại.</p>'}
      </div>

      <div class="card">
        <h3>Ghi nhận sự cố &amp; Biên bản phòng</h3>
        <div class="stat-grid">
          <div class="stat-box"><div class="muted">Xanh / Tổng</div><div class="stat-val">${ov.report.totalCheckedInGreen} / ${ov.report.totalAssigned}</div></div>
          <div class="stat-box"><div class="muted">Sự cố / Quét lại</div><div class="stat-val">${ov.report.totalIncidents} / ${ov.report.totalRechecks}</div></div>
        </div>
        <div class="fg">
          <label>Báo sự cố mới</label>
          <select id="selIncType" style="margin-bottom:0.45rem;">
            <option value="TECHNICAL_ERROR">Sự cố kỹ thuật</option>
            <option value="IMPERSONATION_SUSPECTED">Nghi ngờ thi hộ</option>
            <option value="OTHER">Sự cố khác</option>
          </select>
          <textarea id="txtIncDesc" rows="2" placeholder="Mô tả sự cố..."></textarea>
        </div>
        <button id="btnMobAddIncident" type="button" class="btn btn-danger btn-sm btn-full" style="margin-bottom:0.9rem;">Ghi sự cố</button>

        <div class="fg">
          <label>Xác nhận biên bản cuối ca (${esc(ov.report.statusDisplay)})</label>
          <textarea id="txtReportNote" rows="2" ${ov.report.status === 'LOCKED' ? 'disabled' : ''}>${esc(ov.report.summaryNote)}</textarea>
        </div>
        ${ov.report.status !== 'LOCKED' ? '<button id="btnMobConfirmReport" type="button" class="btn btn-primary btn-full">Xác nhận &amp; Gửi biên bản</button>' : ''}
      </div>
    `;
  }

  // --- STAFF SCREEN ---

  function renderStaffMonitor() {
    const s = state.staffData;
    if (!s) return '<div class="card">Đang tải dữ liệu giám sát...</div>';
    return `
      <div class="stat-grid">
        <div class="stat-box"><div class="muted">Kỳ thi</div><div class="stat-val">${s.counts.exams}</div></div>
        <div class="stat-box"><div class="muted">Phòng / SV</div><div class="stat-val">${s.counts.rooms} / ${s.counts.students}</div></div>
      </div>
      <div class="card">
        <div class="row-between">
          <h3>Phòng thi trực tiếp (${(s.rows || []).length})</h3>
          <button id="btnRefreshStaff" type="button" class="btn btn-secondary btn-sm">Làm mới</button>
        </div>
        ${(s.rows || []).map((r) => `
          <div style="border-top:1px solid var(--border);padding:0.6rem 0;">
            <div class="row-between">
              <strong>Phòng ${esc(r.roomCode)} — ${esc(r.shiftCode)}</strong>
              <span class="badge ${r.stationStatus === 'OPEN' ? 'badge-green' : ''}">${esc(r.stationStatusDisplay)}</span>
            </div>
            <div class="muted">Điểm danh: ${r.totalCheckedIn}/${r.totalAssigned} · Đỏ: ${r.totalRedFlagged} · Sự cố: ${r.incidentCount} · BB: ${esc(r.reportStatusDisplay)}</div>
          </div>
        `).join('') || '<p class="muted">Chưa có phòng-ca nào.</p>'}
      </div>
      <div class="card">
        <h3>Sự cố mới nhất (${(s.incidents || []).length})</h3>
        ${(s.incidents || []).map((i) => `
          <div style="border-top:1px solid var(--border);padding:0.5rem 0;">
            <span class="badge ${i.severity === 'CRITICAL' || i.severity === 'HIGH' ? 'badge-red' : 'badge-warn'}">${esc(i.severity)}</span>
            <strong>${esc(i.roomCode)}</strong>: ${esc(i.description)}
          </div>
        `).join('') || '<p class="muted">Không có sự cố nào.</p>'}
      </div>
    `;
  }

  // --- NOTIFICATIONS SCREEN ---

  function renderNotifications() {
    return `
      <div class="card">
        <div class="row-between">
          <h3>Thông báo của tôi (${state.notifications.length})</h3>
          <button id="btnReadAll" type="button" class="btn btn-secondary btn-sm">Đọc tất cả</button>
        </div>
        ${state.notifications.map((n) => `
          <div style="border-top:1px solid var(--border);padding:0.65rem 0;">
            <div class="row-between">
              <strong>${esc(n.title)}</strong>
              <span class="badge ${n.read ? 'badge-green' : 'badge-red'}">${n.read ? 'Đã đọc' : 'Mới'}</span>
            </div>
            <p class="muted" style="margin:0.3rem 0;">${esc(n.content)}</p>
            ${!n.read ? `<button type="button" class="btn btn-primary btn-sm" data-readnotif="${n.id}">Đánh dấu đã đọc</button>` : ''}
          </div>
        `).join('') || '<p class="muted">Bạn chưa có thông báo nào.</p>'}
      </div>
    `;
  }

  // --- EVENT BINDING ---

  window.__goTab = (tabId) => {
    state.activeTab = tabId;
    renderMain();
  };

  function bindTabEvents() {
    // Student events
    document.getElementById('btnAgreeConsent')?.addEventListener('click', async () => {
      const days = Number(document.getElementById('inpRetention')?.value || '180');
      const r = await api('/api/mobile/student/consent/agree', { json: { retentionDays: days } });
      if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
      else setAlert('appAlert', 'red', r.data.message);
    });

    document.getElementById('btnRevokeConsent')?.addEventListener('click', async () => {
      if (!confirm('Rút đồng ý sẽ xóa toàn bộ ảnh & đặc trưng khuôn mặt?')) return;
      const r = await api('/api/mobile/student/consent/revoke', { method: 'POST' });
      if (r.ok) { state.photoCache = {}; await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
      else setAlert('appAlert', 'red', r.data.message);
    });

    document.getElementById('btnUploadStudentPhoto')?.addEventListener('click', async () => {
      const file = document.getElementById('inpStudentPhoto')?.files?.[0];
      if (!file) { setAlert('appAlert', 'red', 'Vui lòng chọn hoặc chụp ảnh thẻ trước.'); return; }
      const btn = document.getElementById('btnUploadStudentPhoto');
      btn.disabled = true; btn.textContent = 'Đang tải lên...';
      try {
        const fd = new FormData();
        fd.append('file', file, file.name || 'card.jpg');
        const r = await api('/api/mobile/student/photo/upload', { method: 'POST', body: fd });
        if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
        else setAlert('appAlert', 'red', r.data.message || 'Tải ảnh thất bại.');
      } finally { btn.disabled = false; btn.textContent = 'Chụp / Tải ảnh thẻ lên'; }
    });

    // Proctor sessions
    document.querySelectorAll('[data-checkin]').forEach((b) => b.addEventListener('click', async () => {
      const id = Number(b.dataset.checkin);
      const r = await api(`/api/mobile/proctor/sessions/${id}/checkin`, { method: 'POST' });
      if (r.ok) { state.activeRoomSessionId = id; await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
      else setAlert('appAlert', 'red', r.data.message);
    }));
    document.querySelectorAll('[data-open]').forEach((b) => b.addEventListener('click', async () => {
      const id = Number(b.dataset.open);
      const r = await api(`/api/mobile/proctor/sessions/${id}/station-status`, { json: { status: 'OPEN' } });
      if (r.ok) { state.activeRoomSessionId = id; state.activeTab = 'pr_station'; await loadRoleData(); renderMain(); }
      else setAlert('appAlert', 'red', r.data.message);
    }));
    document.querySelectorAll('[data-enter]').forEach((b) => b.addEventListener('click', async () => {
      state.activeRoomSessionId = Number(b.dataset.enter);
      localStorage.setItem('examface_room_id', String(state.activeRoomSessionId));
      state.activeTab = 'pr_station';
      await loadRoleData(); renderMain();
    }));
    document.querySelectorAll('[data-ops]').forEach((b) => b.addEventListener('click', async () => {
      state.activeRoomSessionId = Number(b.dataset.ops);
      localStorage.setItem('examface_room_id', String(state.activeRoomSessionId));
      state.activeTab = 'pr_ops';
      await loadRoleData(); renderMain();
    }));

    // Proctor station
    document.querySelectorAll('[data-ststatus]').forEach((b) => b.addEventListener('click', async () => {
      const sid = state.roomOverview?.roomSession?.id;
      const r = await api(`/api/mobile/proctor/sessions/${sid}/station-status`, { json: { status: b.dataset.ststatus } });
      if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
      else setAlert('appAlert', 'red', r.data.message);
    }));

    if (state.activeTab === 'pr_station') {
      const videoEl = document.getElementById('mobVideo');
      if (videoEl && state.camStream) { videoEl.srcObject = state.camStream; videoEl.play().catch(() => {}); }
      document.getElementById('btnMobStartCam')?.addEventListener('click', () => startCameraOn(document.getElementById('mobVideo'), true));
      document.getElementById('btnMobSwitchCam')?.addEventListener('click', () => {
        state.camFacing = state.camFacing === 'user' ? 'environment' : 'user';
        startCameraOn(document.getElementById('mobVideo'), true);
      });
      document.getElementById('btnMobManualQr')?.addEventListener('click', () => {
        const val = document.getElementById('inpManualQr')?.value?.trim();
        if (val) submitQr(val);
      });
      document.getElementById('btnMobVerifyFace')?.addEventListener('click', captureAndVerify);
      document.getElementById('btnMobCancelScan')?.addEventListener('click', () => {
        state.scanSessionToken = null;
        if (state.scanTimer) clearInterval(state.scanTimer);
        state.qrScanning = Boolean(state.camStream);
        state.scanBanner = { kind: 'warn', title: 'Đã hủy phiên', detail: 'Đưa QR thí sinh tiếp theo vào camera.' };
        renderMain();
      });
      document.querySelectorAll('[data-redapprove]').forEach((b) => b.addEventListener('click', () => resolveRed(Number(b.dataset.redapprove), 'APPROVE', b.dataset.method)));
      document.querySelectorAll('[data-redreject]').forEach((b) => b.addEventListener('click', () => resolveRed(Number(b.dataset.redreject), 'REJECT', 'MANUAL_OVERRIDE')));
    }

    // Proctor ops
    if (state.activeTab === 'pr_ops') {
      const rVid = document.getElementById('mobRecheckVideo');
      if (rVid && state.camStream) { rVid.srcObject = state.camStream; rVid.play().catch(() => {}); }
      document.getElementById('btnMobRandomRecheck')?.addEventListener('click', async () => {
        const sid = state.roomOverview?.roomSession?.id;
        const cnt = Number(document.getElementById('inpRandCount')?.value || '2');
        const r = await api(`/api/mobile/proctor/sessions/${sid}/recheck/random`, { json: { count: cnt } });
        if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
        else setAlert('appAlert', 'red', r.data.message);
      });
      document.getElementById('btnMobSuspect')?.addEventListener('click', async () => {
        const sid = state.roomOverview?.roomSession?.id;
        const tid = Number(document.getElementById('selSuspectTicket')?.value || '0');
        const reason = document.getElementById('inpSuspectReason')?.value?.trim() || '';
        const r = await api(`/api/mobile/proctor/sessions/${sid}/recheck/suspicious`, { json: { ticketId: tid, reason } });
        if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
        else setAlert('appAlert', 'red', r.data.message);
      });
      document.querySelectorAll('[data-pickrecheck]').forEach((b) => b.addEventListener('click', () => {
        state.recheckTaskId = Number(b.dataset.pickrecheck);
        state.recheckLabel = b.dataset.label;
        renderMain();
      }));
      document.getElementById('btnRecheckCam')?.addEventListener('click', () => startCameraOn(document.getElementById('mobRecheckVideo'), false));
      document.getElementById('btnRecheckShot')?.addEventListener('click', captureAndVerifyRecheck);
      document.getElementById('btnMobAddIncident')?.addEventListener('click', async () => {
        const sid = state.roomOverview?.roomSession?.id;
        const r = await api(`/api/mobile/proctor/sessions/${sid}/incidents`, {
          json: {
            incidentType: document.getElementById('selIncType').value,
            severity: 'HIGH',
            description: document.getElementById('txtIncDesc').value.trim()
          }
        });
        if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
        else setAlert('appAlert', 'red', r.data.message);
      });
      document.getElementById('btnMobConfirmReport')?.addEventListener('click', async () => {
        const sid = state.roomOverview?.roomSession?.id;
        const r = await api(`/api/mobile/proctor/sessions/${sid}/report/confirm`, {
          json: { summaryNote: document.getElementById('txtReportNote').value }
        });
        if (r.ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', r.data.message); }
        else setAlert('appAlert', 'red', r.data.message);
      });
    }

    // Staff & Notifs
    document.getElementById('btnRefreshStaff')?.addEventListener('click', async () => { await loadRoleData(); renderMain(); });
    document.getElementById('btnReadAll')?.addEventListener('click', async () => {
      await api('/api/mobile/notifications/read-all', { method: 'POST' });
      await loadRoleData(); renderMain();
    });
    document.querySelectorAll('[data-readnotif]').forEach((b) => b.addEventListener('click', async () => {
      await api(`/api/mobile/notifications/${b.dataset.readnotif}/read`, { method: 'POST' });
      await loadRoleData(); renderMain();
    }));
  }

  async function startCameraOn(videoEl, withQr) {
    stopCamera();
    if (!navigator.mediaDevices?.getUserMedia) {
      setAlert('appAlert', 'red', 'Thiết bị không hỗ trợ getUserMedia.');
      return;
    }
    try {
      state.camStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: state.camFacing }, width: { ideal: 640 }, height: { ideal: 480 } },
        audio: false
      });
      if (videoEl) {
        videoEl.srcObject = state.camStream;
        await videoEl.play();
      }
      state.qrScanning = withQr && !state.scanSessionToken;
      if (withQr) {
        state.scanBanner = { kind: 'warn', title: 'Camera đã bật', detail: 'Đưa mã QR của sinh viên vào khung hình.' };
        startQrLoop();
      }
      renderMain();
    } catch (err) {
      setAlert('appAlert', 'red', 'Không bật được camera: ' + err.message);
    }
  }

  let lastTick = 0;
  function startQrLoop() {
    const loop = (ts) => {
      const v = document.getElementById('mobVideo');
      if (!state.camStream || !v) return;
      if (state.qrScanning && v.readyState === v.HAVE_ENOUGH_DATA && ts - lastTick > 240) {
        lastTick = ts;
        canvas.width = v.videoWidth;
        canvas.height = v.videoHeight;
        ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
        const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
        if (typeof window.jsQR === 'function') {
          const code = window.jsQR(imgData.data, imgData.width, imgData.height, { inversionAttempts: 'dontInvert' });
          if (code && code.data) {
            state.qrScanning = false;
            submitQr(code.data);
          }
        }
      }
      state.qrLoop = requestAnimationFrame(loop);
    };
    state.qrLoop = requestAnimationFrame(loop);
  }

  async function submitQr(qrPayload) {
    const sid = state.roomOverview?.roomSession?.id;
    state.scanBanner = { kind: 'warn', title: 'Đang kiểm tra vé QR...', detail: '' };
    renderMain();
    try {
      const { ok, data } = await api('/api/station/qr-scan', {
        json: { roomSessionId: sid, qrPayload, deviceFingerprint: state.deviceId }
      });
      if (!ok) {
        state.scanBanner = { kind: 'red', title: 'Từ chối QR [' + (data.reasonCode || 'ERR') + ']', detail: data.message };
        await loadRoleData();
        renderMain();
        setTimeout(() => { if (!state.scanSessionToken && state.camStream) state.qrScanning = true; }, 1600);
        return;
      }
      state.scanSessionToken = data.sessionToken;
      state.scanStudentLabel = data.studentCode + ' - ' + data.fullName + ' (Ghế ' + data.seatNumber + ')';
      state.scanRemain = data.expiresInSeconds || 60;
      state.scanBanner = { kind: 'warn', title: 'Phiên quét mặt đã mở', detail: data.message };
      if (state.scanTimer) clearInterval(state.scanTimer);
      state.scanTimer = setInterval(() => {
        state.scanRemain -= 1;
        if (state.scanRemain <= 0) {
          clearInterval(state.scanTimer);
          state.scanSessionToken = null;
          state.qrScanning = Boolean(state.camStream);
          state.scanBanner = { kind: 'warn', title: 'Hết giờ phiên quét', detail: 'Quét lại mã QR để mở phiên mới.' };
          renderMain();
        }
      }, 1000);
      renderMain();
    } catch (err) {
      state.scanBanner = { kind: 'red', title: 'Lỗi kết nối', detail: err.message };
      setTimeout(() => { if (!state.scanSessionToken && state.camStream) state.qrScanning = true; }, 1600);
      renderMain();
    }
  }

  async function captureAndVerify() {
    const v = document.getElementById('mobVideo');
    const sid = state.roomOverview?.roomSession?.id;
    if (!v || !state.camStream || !state.scanSessionToken) return;
    canvas.width = v.videoWidth || 640;
    canvas.height = v.videoHeight || 480;
    ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
    canvas.toBlob(async (blob) => {
      if (!blob) return;
      const fd = new FormData();
      fd.append('roomSessionId', String(sid));
      fd.append('sessionToken', state.scanSessionToken);
      fd.append('deviceFingerprint', state.deviceId);
      fd.append('file', blob, 'live.jpg');
      const { data } = await api('/api/station/face-verify', { method: 'POST', body: fd });
      await loadRoleData();
      if (data.decision === 'GREEN') {
        state.scanBanner = { kind: 'green', title: 'XANH - THÀNH CÔNG (' + (data.studentCode || '') + ')', detail: data.message };
        state.scanSessionToken = null;
        if (state.scanTimer) clearInterval(state.scanTimer);
        state.qrScanning = Boolean(state.camStream);
      } else if (data.decision === 'YELLOW' && data.nextSessionToken) {
        state.scanSessionToken = data.nextSessionToken;
        state.scanBanner = { kind: 'warn', title: 'VÀNG - THỬ LẠI 1 LẦN', detail: data.message };
      } else {
        state.scanBanner = { kind: 'red', title: data.decision === 'RED' ? 'ĐỎ - CẦN ĐỐI CHIẾU CCCD' : 'LỖI', detail: data.message };
        state.scanSessionToken = null;
        if (state.scanTimer) clearInterval(state.scanTimer);
        state.qrScanning = Boolean(state.camStream);
      }
      renderMain();
    }, 'image/jpeg', 0.88);
  }

  async function resolveRed(ticketId, action, method) {
    const reason = document.getElementById('redReason_' + ticketId)?.value?.trim() || '';
    if (!reason) { setAlert('appAlert', 'red', 'Giám thị bắt buộc ghi lý do.'); return; }
    const sid = state.roomOverview?.roomSession?.id;
    const { ok, data } = await api('/api/station/red-resolve', {
      json: { roomSessionId: sid, ticketId, action, method, reason }
    });
    if (ok) { await loadRoleData(); renderMain(); setAlert('appAlert', 'green', data.message); }
    else setAlert('appAlert', 'red', data.message);
  }

  async function captureAndVerifyRecheck() {
    const v = document.getElementById('mobRecheckVideo');
    const sid = state.roomOverview?.roomSession?.id;
    if (!v || !state.camStream || !state.recheckTaskId) return;
    canvas.width = v.videoWidth || 640;
    canvas.height = v.videoHeight || 480;
    ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
    canvas.toBlob(async (blob) => {
      if (!blob) return;
      const fd = new FormData();
      fd.append('roomSessionId', String(sid));
      fd.append('taskId', String(state.recheckTaskId));
      fd.append('file', blob, 'recheck.jpg');
      const { data } = await api('/api/station/recheck-verify', { method: 'POST', body: fd });
      state.recheckTaskId = null;
      await loadRoleData();
      renderMain();
      setAlert('appAlert', data.ok ? 'green' : 'red', data.message || 'Đã xử lý quét lại.');
    }, 'image/jpeg', 0.9);
  }

  (async () => {
    if (state.token && state.user) {
      await loadRoleData().catch(() => {});
    }
    render();
  })();
})();
