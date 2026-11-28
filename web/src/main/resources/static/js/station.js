(() => {
    const config = window.STATION_CONFIG;
    if (!config) return;

    const csrfToken = document.querySelector('meta[name="_csrf"]')?.getAttribute('content') || '';
    const csrfHeader = document.querySelector('meta[name="_csrf_header"]')?.getAttribute('content') || 'X-CSRF-TOKEN';

    const deviceKey = 'exam_station_device_id';
    let deviceFingerprint = sessionStorage.getItem(deviceKey);
    if (!deviceFingerprint) {
        deviceFingerprint = 'DEV-' + Math.random().toString(36).slice(2) + '-' + Date.now().toString(36);
        sessionStorage.setItem(deviceKey, deviceFingerprint);
    }

    const video = document.getElementById('cameraVideo');
    const canvas = document.createElement('canvas');
    const ctx = canvas.getContext('2d', { willReadFrequently: true });

    const btnStartCam = document.getElementById('btnStartCam');
    const btnSwitchCam = document.getElementById('btnSwitchCam');
    const btnVerifyFace = document.getElementById('btnVerifyFace');
    const btnResetScan = document.getElementById('btnResetScan');
    const btnManualQr = document.getElementById('btnManualQr');
    const manualQrInput = document.getElementById('manualQrInput');

    const statusBox = document.getElementById('stationStatusBox');
    const studentPanel = document.getElementById('activeStudentPanel');
    const studentLabel = document.getElementById('activeStudentLabel');
    const countdownEl = document.getElementById('sessionCountdown');

    let currentFacing = 'user';
    let mediaStream = null;
    let qrLoopHandle = null;
    let countdownHandle = null;
    let currentSessionToken = null;
    let scanningQr = false;

    function setBanner(kind, title, detail) {
        statusBox.className = 'alert ' + (
            kind === 'green' ? 'alert-success' :
            kind === 'yellow' ? 'alert-warn' :
            kind === 'red' ? 'alert-danger' : 'alert-warn'
        );
        statusBox.innerHTML = '<strong>' + escapeHtml(title) + '</strong><br>' + escapeHtml(detail || '');
    }

    function escapeHtml(text) {
        const div = document.createElement('div');
        div.textContent = text || '';
        return div.innerHTML;
    }

    async function startCamera() {
        stopCamera();
        if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
            setBanner('red', 'Trình duyệt chưa hỗ trợ hoặc chưa chạy HTTPS',
                'Camera trên điện thoại bắt buộc truy cập qua HTTPS. Bạn vẫn có thể thử nhập chuỗi QR bên dưới.');
            return;
        }
        try {
            mediaStream = await navigator.mediaDevices.getUserMedia({
                video: { facingMode: { ideal: currentFacing }, width: { ideal: 640 }, height: { ideal: 480 } },
                audio: false
            });
            video.srcObject = mediaStream;
            await video.play();
            scanningQr = !currentSessionToken;
            setBanner('yellow', 'Camera đã bật (' + (currentFacing === 'user' ? 'Trước' : 'Sau') + ')',
                'Đưa vé QR của sinh viên vào khung hình để mở phiên quét mặt.');
            startQrLoop();
        } catch (err) {
            setBanner('red', 'Không bật được camera', err.message || 'Vui lòng cấp quyền camera và đảm bảo dùng HTTPS.');
        }
    }

    function stopCamera() {
        scanningQr = false;
        if (qrLoopHandle) {
            cancelAnimationFrame(qrLoopHandle);
            qrLoopHandle = null;
        }
        if (mediaStream) {
            mediaStream.getTracks().forEach(t => t.stop());
            mediaStream = null;
        }
    }

    let lastQrTick = 0;
    function startQrLoop() {
        const loop = (ts) => {
            if (!mediaStream) return;
            if (scanningQr && video.readyState === video.HAVE_ENOUGH_DATA && ts - lastQrTick > 220) {
                lastQrTick = ts;
                canvas.width = video.videoWidth;
                canvas.height = video.videoHeight;
                ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
                const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
                if (typeof window.jsQR === 'function') {
                    const code = window.jsQR(imgData.data, imgData.width, imgData.height, { inversionAttempts: 'dontInvert' });
                    if (code && code.data) {
                        scanningQr = false;
                        submitQrPayload(code.data);
                    }
                }
            }
            qrLoopHandle = requestAnimationFrame(loop);
        };
        qrLoopHandle = requestAnimationFrame(loop);
    }

    async function submitQrPayload(qrPayload) {
        setBanner('yellow', 'Đang kiểm tra vé QR...', '');
        try {
            const resp = await fetch('/api/station/qr-scan', {
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                    [csrfHeader]: csrfToken
                },
                body: JSON.stringify({
                    roomSessionId: config.roomSessionId,
                    qrPayload: qrPayload,
                    deviceFingerprint: deviceFingerprint
                })
            });
            const data = await resp.json();
            if (!resp.ok || !data.ok) {
                setBanner('red', 'Từ chối vé QR [' + (data.reasonCode || 'ERROR') + ']', data.message);
                await refreshRoomSummary();
                setTimeout(() => { if (!currentSessionToken) scanningQr = true; }, 1800);
                return;
            }
            activateFaceSession(data);
        } catch (err) {
            setBanner('red', 'Lỗi kết nối máy chủ', err.message);
            setTimeout(() => { if (!currentSessionToken && mediaStream) scanningQr = true; }, 1800);
        }
    }

    function activateFaceSession(data) {
        currentSessionToken = data.sessionToken;
        scanningQr = false;
        studentPanel.style.display = 'block';
        studentLabel.textContent = data.studentCode + ' - ' + data.fullName + ' (Ghế: ' + data.seatNumber + ')';
        btnVerifyFace.disabled = false;
        setBanner('yellow', 'Phiên quét mặt đã mở', data.message);
        startCountdown(data.expiresInSeconds || 60);
    }

    function startCountdown(seconds) {
        if (countdownHandle) clearInterval(countdownHandle);
        let remain = seconds;
        countdownEl.textContent = remain + 's';
        countdownHandle = setInterval(() => {
            remain -= 1;
            countdownEl.textContent = Math.max(0, remain) + 's';
            if (remain <= 0) {
                clearInterval(countdownHandle);
                countdownHandle = null;
                resetToQrScan('Phiên quét mặt hết hạn (chưa khóa vé). Quét lại QR để mở phiên mới.');
            }
        }, 1000);
    }

    function resetToQrScan(msg) {
        if (countdownHandle) {
            clearInterval(countdownHandle);
            countdownHandle = null;
        }
        currentSessionToken = null;
        studentPanel.style.display = 'none';
        btnVerifyFace.disabled = true;
        scanningQr = Boolean(mediaStream);
        if (msg) {
            setBanner('yellow', 'Sẵn sàng quét vé tiếp theo', msg);
        }
    }

    async function captureAndVerifyFace() {
        if (!currentSessionToken) {
            setBanner('red', 'Chưa có phiên quét mặt', 'Phải quét vé QR hợp lệ trước khi chụp khuôn mặt.');
            return;
        }
        if (!mediaStream || video.readyState < 2) {
            setBanner('red', 'Chưa có hình ảnh camera', 'Vui lòng bật camera trước khi chụp khuôn mặt.');
            return;
        }
        btnVerifyFace.disabled = true;
        btnVerifyFace.textContent = 'Đang xác thực...';
        setBanner('yellow', 'Đang xác thực khuôn mặt 1:1...', 'Ảnh chỉ xử lý trong RAM và không lưu trên điện thoại.');

        canvas.width = video.videoWidth || 640;
        canvas.height = video.videoHeight || 480;
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);

        canvas.toBlob(async (blob) => {
            if (!blob) {
                setBanner('red', 'Lỗi khung hình', 'Không tạo được ảnh từ camera.');
                btnVerifyFace.disabled = false;
                btnVerifyFace.textContent = 'Chụp & Xác thực khuôn mặt';
                return;
            }
            const form = new FormData();
            form.append('roomSessionId', String(config.roomSessionId));
            form.append('sessionToken', currentSessionToken);
            form.append('deviceFingerprint', deviceFingerprint);
            form.append('file', blob, 'live.jpg');

            try {
                const resp = await fetch('/api/station/face-verify', {
                    method: 'POST',
                    headers: { [csrfHeader]: csrfToken },
                    body: form
                });
                const data = await resp.json();
                btnVerifyFace.textContent = 'Chụp & Xác thực khuôn mặt';
                handleFaceOutcome(data);
            } catch (err) {
                setBanner('red', 'Lỗi gửi ảnh', err.message);
                btnVerifyFace.disabled = false;
                btnVerifyFace.textContent = 'Chụp & Xác thực khuôn mặt';
            }
        }, 'image/jpeg', 0.88);
    }

    async function handleFaceOutcome(data) {
        await refreshRoomSummary();
        const liveText = data.livenessScore != null ? `, liveness=${data.livenessScore}` : '';
        if (data.decision === 'GREEN') {
            setBanner('green', 'XANH - ĐIỂM DANH THÀNH CÔNG (' + (data.studentCode || '') + ')',
                data.message + ' (sim=' + data.similarity + liveText + ', ' + data.latencyMs + 'ms)');
            setTimeout(() => resetToQrScan('Mời thí sinh tiếp theo đưa mã QR.'), 2800);
            return;
        }
        if (data.decision === 'YELLOW' && data.nextSessionToken) {
            currentSessionToken = data.nextSessionToken;
            btnVerifyFace.disabled = false;
            setBanner('yellow', 'VÀNG - THỬ LẠI 1 LẦN',
                data.message + ' Vui lòng nhìn thẳng nơi đủ sáng và bấm chụp lại.');
            return;
        }
        if (data.decision === 'RED') {
            setBanner('red', 'ĐỎ - YÊU CẦU GIÁM THỊ ĐỐI CHIẾU GIẤY TỜ',
                (data.studentCode || '') + ' - ' + (data.fullName || '') + ': ' + data.message
                + (liveText ? ' (' + liveText.slice(2) + ')' : ''));
            resetToQrScan(null);
            return;
        }
        setBanner('yellow', 'LỖI QUÉT MẶT (CHƯA KHÓA VÉ)', data.message || 'Vui lòng quét lại QR.');
        resetToQrScan(null);
    }

    async function refreshRoomSummary() {
        try {
            const resp = await fetch('/api/station/summary/' + config.roomSessionId);
            if (!resp.ok) return;
            const tickets = await resp.json();
            const tbody = document.getElementById('roomTicketsBody');
            const redContainer = document.getElementById('redCasesContainer');
            if (tbody) {
                tbody.innerHTML = tickets.map(t => `
                    <tr>
                        <td><strong>${escapeHtml(t.studentCode)}</strong><br><span class="muted">${escapeHtml(t.fullName)}</span></td>
                        <td>${escapeHtml(t.seatNumber)}</td>
                        <td><span class="badge ${t.status === 'VERIFIED_GREEN' || t.status === 'MANUAL_APPROVED' ? 'badge-up' : (t.status === 'FLAGGED_RED' || t.status === 'MANUAL_REJECTED' ? 'badge-down' : '')}">${escapeHtml(t.statusDisplay)}</span></td>
                    </tr>
                `).join('');
            }
            if (redContainer) {
                const needManual = tickets.filter(t => t.status === 'FLAGGED_RED' || (t.noFaceBypassAllowed && !t.terminalLocked));
                if (needManual.length === 0) {
                    redContainer.innerHTML = '<p class="muted">Hiện không có ca Đỏ hoặc ca lối không dùng mặt cần xử lý.</p>';
                } else {
                    redContainer.innerHTML = needManual.map(t => `
                        <div class="card" style="border-color:#fca5a5;">
                            <strong>${escapeHtml(t.studentCode)} - ${escapeHtml(t.fullName)}</strong>
                            (Ghế ${escapeHtml(t.seatNumber)} | CCCD: ${escapeHtml(t.idCardNumber || 'N/A')})<br>
                            <span class="badge badge-down">${escapeHtml(t.statusDisplay)}</span>
                            ${t.noFaceBypassAllowed ? '<span class="badge">Lối không dùng mặt</span>' : ''}
                            <div style="margin:0.5rem 0;">
                                <img src="/proctor/sessions/${config.roomSessionId}/tickets/${t.id}/student-photo"
                                     alt="Ảnh thẻ đối chiếu" style="max-height:150px;border-radius:8px;border:1px solid #cbd5e1;">
                            </div>
                            <input type="text" id="reason_${t.id}" placeholder="Bắt buộc nhập lý do đối chiếu giấy tờ..." style="margin-bottom:0.4rem;">
                            <div style="display:flex;gap:0.4rem;flex-wrap:wrap;">
                                <button type="button" class="btn btn-primary btn-sm"
                                        onclick="window.resolveRedCase(${t.id}, 'APPROVE', '${t.noFaceBypassAllowed ? 'NO_FACE_BYPASS' : 'MANUAL_OVERRIDE'}')">
                                    ${t.noFaceBypassAllowed ? 'Xác nhận lối không dùng mặt' : 'Đúng người - Cho vào'}
                                </button>
                                <button type="button" class="btn btn-danger btn-sm"
                                        onclick="window.resolveRedCase(${t.id}, 'REJECT', 'MANUAL_OVERRIDE')">
                                    Từ chối (Nghi thi hộ)
                                </button>
                            </div>
                        </div>
                    `).join('');
                }
            }
        } catch (_) {
            // Bỏ qua lỗi polling tạm thời
        }
    }

    window.resolveRedCase = async (ticketId, action, method) => {
        const input = document.getElementById('reason_' + ticketId);
        const reason = input ? input.value.trim() : '';
        if (!reason) {
            alert('Giám thị bắt buộc ghi rõ lý do trước khi xác nhận.');
            return;
        }
        const resp = await fetch('/api/station/red-resolve', {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                [csrfHeader]: csrfToken
            },
            body: JSON.stringify({
                roomSessionId: config.roomSessionId,
                ticketId: ticketId,
                action: action,
                method: method,
                reason: reason
            })
        });
        const data = await resp.json();
        if (!resp.ok || !data.ok) {
            alert(data.message || 'Không xử lý được ca đỏ.');
            return;
        }
        setBanner(action === 'APPROVE' ? 'green' : 'red', 'Đã chốt xử lý ngoại lệ', data.message);
        await refreshRoomSummary();
    };

    btnStartCam?.addEventListener('click', startCamera);
    btnSwitchCam?.addEventListener('click', () => {
        currentFacing = currentFacing === 'user' ? 'environment' : 'user';
        startCamera();
    });
    btnVerifyFace?.addEventListener('click', captureAndVerifyFace);
    btnResetScan?.addEventListener('click', () => resetToQrScan('Đã đặt lại về chế độ chờ quét QR.'));
    btnManualQr?.addEventListener('click', () => {
        const val = manualQrInput?.value?.trim();
        if (val) submitQrPayload(val);
    });

    refreshRoomSummary();
})();
