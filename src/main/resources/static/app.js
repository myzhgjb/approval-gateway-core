/* 人工审批门禁 · 工作台前端
 * 纯原生 JS，无构建、无 CDN 依赖，离线可跑。
 */

const STATUS_META = {
    PENDING: ['amber', '待审批'],
    APPROVED: ['green', '已批准'],
    EXECUTED: ['green', '已执行'],
    REJECTED: ['red', '已驳回'],
    CHANGES_REQUESTED: ['blue', '要求修改']
};

const STAGE_FLOW = [
    { key: 'SUSPENDED', label: '挂起等待' },
    { key: 'APPROVED', label: '已批准' },
    { key: 'EXECUTED', label: '已恢复执行' }
];

const state = {
    dashboard: null,
    pending: [],
    history: { decided: [], audit: [] },
    selectedId: null,
    detail: null
};

/* ---------------- 基础工具 ---------------- */

async function api(path, options = {}) {
    const opts = Object.assign({ headers: { 'Content-Type': 'application/json' } }, options);
    const res = await fetch(path, opts);
    const text = await res.text();
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch (e) { data = { message: text }; }
    if (!res.ok) throw new Error((data && data.message) || ('请求失败 ' + res.status));
    return data;
}

function toast(msg, isErr = false) {
    const el = document.getElementById('toast');
    el.textContent = msg;
    el.className = 'toast show' + (isErr ? ' err' : '');
    clearTimeout(el._timer);
    el._timer = setTimeout(() => { el.className = 'toast'; }, 3400);
}

function esc(s) {
    if (s === null || s === undefined) return '';
    return String(s).replace(/[&<>"']/g, c => ({
        '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
    })[c]);
}

function badge(text, color) {
    return `<span class="badge ${color}">${esc(text)}</span>`;
}

function clock(iso) {
    if (!iso) return '--';
    const d = new Date(iso);
    if (isNaN(d.getTime())) return String(iso);
    const p = n => String(n).padStart(2, '0');
    return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

function money(yuan) {
    return '¥' + Number(yuan || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

/* ---------------- 数据加载 ---------------- */

async function reload(preferredId = null) {
    const [dashboard, pending, history] = await Promise.all([
        api('/api/dashboard'), api('/api/approvals'), api('/api/history')
    ]);
    state.dashboard = dashboard;
    state.pending = pending;
    state.history = history;

    if (preferredId) {
        // 允许定位到已决策的历史项（详情接口对任何审批都可用）
        state.selectedId = preferredId;
    } else if (!state.selectedId || !pending.some(p => p.id === state.selectedId)) {
        const overdue = pending.find(p => p.escalated);
        state.selectedId = overdue ? overdue.id : (pending.length ? pending[0].id : null);
    }

    state.detail = state.selectedId ? await api('/api/approvals/' + encodeURIComponent(state.selectedId)) : null;
    render();
}

/* ---------------- 渲染 ---------------- */

function render() {
    const d = state.dashboard || {};
    document.getElementById('pendingBadge').textContent = '待处理 ' + (d.pendingCount || 0);
    document.getElementById('escBadge').textContent = '升级 ' + (d.escalatedCount || 0);
    document.getElementById('avgBadge').textContent = '平均处理 ' + (d.avgHandleText || '--');

    renderKpis();
    renderQueue();
    renderDetail();
    renderHistory();
    renderAudit();
}

function renderKpis() {
    const d = state.dashboard || {};
    const items = [
        { label: '待处理', value: d.pendingCount || 0, foot: '队列持久化，重启不丢' },
        { label: '今日已批', value: d.approvedToday || 0, foot: '批准后 run 才能继续' },
        { label: '超时升级', value: d.escalatedCount || 0, foot: '超过 ' + (d.escalateMinutes || 15) + ' 分钟未处理' },
        { label: '平均处理时长', value: esc(d.avgHandleText || '--'), foot: '从挂起到决策' },
        { label: '令牌拒绝', value: d.tokenRejected || 0, foot: '跨单 / 篡改恢复被挡下' }
    ];
    document.getElementById('kpis').innerHTML = items.map(i => `
        <div class="kpi">
            <div class="label">${esc(i.label)}</div>
            <div class="value">${i.value}</div>
            <div class="foot">${esc(i.foot)}</div>
        </div>`).join('');
}

function renderQueue() {
    const box = document.getElementById('queue');
    if (!state.pending.length) {
        box.innerHTML = '<div class="empty">没有待审批事项，可以点右上角「模拟新申请」</div>';
        return;
    }
    box.innerHTML = state.pending.map(p => {
        const active = p.id === state.selectedId ? ' active' : '';
        const overdue = p.escalated ? ' overdue' : '';
        return `<div class="queue-card${active}${overdue}" data-id="${esc(p.id)}">
            <div class="qc-top">
                <span class="qc-action">${esc(p.actionLabel)}</span>
                ${p.escalated ? badge('已升级', 'red') : badge('待处理', 'amber')}
            </div>
            <div class="qc-amount">${money(p.amountYuan)}</div>
            <div class="qc-meta">
                <span>${esc(p.applicant)}</span>
                <span>等待 ${esc(p.waitText)}</span>
                <span>${esc(p.requiredRole)}</span>
            </div>
            <div class="qc-tags">
                <span class="chip">${esc(p.id)}</span>
                <span class="chip">检查点 #${p.checkpointSeq}</span>
                ${p.remindCount > 0 ? `<span class="chip warn">已催办 ${p.remindCount} 次</span>` : ''}
            </div>
        </div>`;
    }).join('');

    box.querySelectorAll('.queue-card').forEach(el => {
        el.addEventListener('click', async () => {
            state.selectedId = el.dataset.id;
            state.detail = await api('/api/approvals/' + encodeURIComponent(state.selectedId));
            render();
        });
    });
}

function renderStage(stage) {
    const idx = STAGE_FLOW.findIndex(s => s.key === stage);
    let html = '<div class="flow">' + STAGE_FLOW.map((s, i) => {
        let cls = 'flow-step';
        if (idx > i) cls += ' done';
        if (idx === i) cls += ' current';
        return `<div class="${cls}">
            <div class="dot">${i + 1}</div>
            <div class="lbl">${esc(s.label)}</div>
            <div class="flow-line"></div>
        </div>`;
    }).join('') + '</div>';
    if (stage === 'REJECTED') {
        html += `<div style="margin-top:8px">${badge('已驳回（终态）', 'red')}</div>`;
    } else if (stage === 'CHANGES_REQUESTED') {
        html += `<div style="margin-top:8px">${badge('要求修改，退回发起人', 'blue')}</div>`;
    }
    return html;
}

function renderDetail() {
    const box = document.getElementById('detail');
    if (!state.detail) {
        box.innerHTML = `<div class="empty big"><div class="empty-icon">◎</div><p>选择左侧审批事项进行处理</p></div>`;
        return;
    }
    const r = state.detail.request;
    const stage = state.detail.stage;
    const statusMeta = STATUS_META[r.status] || ['gray', r.status];
    const pending = r.status === 'PENDING';

    box.innerHTML = `
        <div class="detail-head">
            <div class="detail-title">
                <h3>${esc(r.actionLabel)} ${badge(statusMeta[1], statusMeta[0])}</h3>
                <div class="sub">
                    <span>${esc(r.id)}</span>
                    <span>${esc(r.runId)}</span>
                    <span>检查点 #${r.checkpointSeq}</span>
                    <span>${esc(r.requiredRole)}</span>
                </div>
            </div>
        </div>

        <div class="section">
            <div class="section-title">run 阶段</div>
            ${renderStage(stage)}
        </div>

        <div class="section">
            <div class="section-title">审批详情</div>
            <div class="decision-box">
                <div class="db-row"><span class="k">摘要</span><span class="v">${esc(r.summary)}</span></div>
                <div class="db-row"><span class="k">金额</span><span class="v">${money(r.amountYuan)}</span></div>
                <div class="db-row"><span class="k">申请人</span><span class="v">${esc(r.applicant)}</span></div>
                <div class="db-row"><span class="k">等待时长</span><span class="v">${esc(r.waitText)}</span></div>
                <div class="db-row"><span class="k">提交时间</span><span class="v">${esc(clock(r.createdAt))}</span></div>
                ${r.decidedAt ? `<div class="db-row"><span class="k">决策时间</span><span class="v">${esc(clock(r.decidedAt))} · ${esc(r.operator)}</span></div>` : ''}
                ${r.comment ? `<div class="db-row"><span class="k">审批意见</span><span class="v">${esc(r.comment)}</span></div>` : ''}
                ${pending ? `
                <input class="decision-input" id="comment" placeholder="审批意见（驳回/要求修改时建议填写）"/>
                <div class="decision-actions">
                    <button class="btn green" id="btnApprove">批准并恢复</button>
                    <button class="btn blue" id="btnChanges">要求修改</button>
                    <button class="btn red" id="btnReject">驳回</button>
                </div>` : `
                <div style="margin-top:12px;font-size:12px;color:#64748b">
                    该事项已处理，重复提交决策会被后端拒绝（不可覆盖已生效的决定）。
                </div>`}
            </div>
        </div>

        <div class="section">
            <div class="section-title">恢复令牌 <span class="tag">绑定 runId + 检查点序号</span></div>
            <div class="token-box">
                <code>${esc(r.resumeToken || '--')}</code>
                <div style="margin-top:8px;display:flex;gap:8px;align-items:center;flex-wrap:wrap">
                    <button class="btn small" id="btnVerify">用假 runId 验证（应被拒绝）</button>
                    <span id="verifyResult" style="font-size:11.5px;color:#64748b"></span>
                </div>
            </div>
        </div>
    `;

    bindActions(r);
}

function bindActions(r) {
    if (r.status === 'PENDING') {
        const comment = () => (document.getElementById('comment') || {}).value || '';
        const decide = async (decision, label) => {
            try {
                await api(`/api/approvals/${encodeURIComponent(r.id)}/decide`, {
                    method: 'POST',
                    body: JSON.stringify({ decision, operator: r.requiredRole + ' 刘敏', comment: comment() })
                });
                await reload();
                toast(label);
            } catch (e) { toast(e.message, true); }
        };
        document.getElementById('btnApprove').addEventListener('click', () => decide('APPROVE', '已批准，run 恢复执行'));
        document.getElementById('btnChanges').addEventListener('click', () => decide('REQUEST_CHANGES', '已要求修改'));
        document.getElementById('btnReject').addEventListener('click', () => decide('REJECT', '已驳回'));
    }

    const btnVerify = document.getElementById('btnVerify');
    if (btnVerify) {
        btnVerify.addEventListener('click', async () => {
            try {
                const res = await api('/api/token/verify', {
                    method: 'POST',
                    body: JSON.stringify({
                        approvalId: r.id,
                        runId: 'RUN-9999',
                        checkpointSeq: r.checkpointSeq
                    })
                });
                document.getElementById('verifyResult').innerHTML = res.valid
                    ? badge('意外通过', 'red')
                    : `${badge('已拒绝', 'green')} ${esc(res.reason)}`;
                await reload(r.id);
            } catch (e) { toast(e.message, true); }
        });
    }
}

function renderHistory() {
    const box = document.getElementById('historyBox');
    const decided = (state.history && state.history.decided) || [];
    if (!decided.length) {
        box.innerHTML = '<div class="empty">还没有审批记录</div>';
        return;
    }
    box.innerHTML = '<div class="timeline">' + decided.map(r => {
        const meta = STATUS_META[r.status] || ['gray', r.status];
        const cls = r.status === 'REJECTED' ? 'red' : (r.status === 'CHANGES_REQUESTED' ? 'amber' : 'ok');
        return `<div class="tl-item ${cls}" data-id="${esc(r.id)}" style="cursor:pointer">
            <div class="tl-top">
                <span class="tl-step">${esc(r.actionLabel)} · ${money(r.amountYuan)}</span>
                ${badge(meta[1], meta[0])}
                <span class="tl-time">${esc(clock(r.decidedAt))}</span>
            </div>
            <div class="tl-detail">
                ${esc(r.applicant)} → ${esc(r.operator || '--')} · 处理 ${esc(r.waitText)}
                ${r.comment ? ' · 意见：' + esc(r.comment) : ''}
            </div>
        </div>`;
    }).join('') + '</div>';

    box.querySelectorAll('.tl-item[data-id]').forEach(el => {
        el.addEventListener('click', async () => {
            state.selectedId = el.dataset.id;
            state.detail = await api('/api/approvals/' + encodeURIComponent(el.dataset.id));
            render();
        });
    });
}

function renderAudit() {
    const box = document.getElementById('auditBox');
    const events = (state.history && state.history.audit) || [];
    if (!events.length) {
        box.innerHTML = '<div class="empty">暂无审计记录</div>';
        return;
    }
    box.innerHTML = '<div class="timeline">' + events.slice(0, 12).map(e => {
        const cls = e.result === 'rejected' ? 'red' : (e.result === 'pending' ? 'amber' : 'ok');
        return `<div class="tl-item ${cls}">
            <div class="tl-top">
                <span class="tl-step">${esc(e.action)}</span>
                <span class="tl-time">${esc(clock(e.at))}</span>
            </div>
            <div class="tl-detail">${esc(e.actor)} · ${esc(e.detail || '')} · ${esc(e.result || '')}</div>
        </div>`;
    }).join('') + '</div>';
}

/* ---------------- 顶栏动作 ---------------- */

document.getElementById('btnScan').addEventListener('click', async () => {
    try {
        const r = await api('/api/approvals/scan-escalation', { method: 'POST' });
        await reload();
        toast(`扫描完成：新增升级 ${r.newlyEscalated} 条（只标记，不自动放行）`);
    } catch (e) { toast(e.message, true); }
});

document.getElementById('btnNew').addEventListener('click', async () => {
    const samples = [
        { action: 'REFUND', amountYuan: '12800.00', applicant: '孙倩', summary: '客户投诉补偿退款' },
        { action: 'CREATE_PURCHASE_ORDER', amountYuan: '66000.00', applicant: '周航', summary: '紧急备货：电源模块 800 件' },
        { action: 'BULK_EXPORT', amountYuan: '0.00', applicant: '吴敏', summary: '导出供应商联系人用于合规审查' },
        { action: 'DELETE_ACCOUNT', amountYuan: '0.00', applicant: '郑凯', summary: '注销测试租户 tenant-8821' }
    ];
    const s = samples[Math.floor(Math.random() * samples.length)];
    try {
        const r = await api('/api/requests', { method: 'POST', body: JSON.stringify(s) });
        if (r.suspended) {
            await reload(r.request.id);
            toast('已生成待审批 ' + r.request.id + '（' + s.summary + '）');
        } else {
            await reload();
            toast('该金额低于阈值，已自动放行');
        }
    } catch (e) { toast(e.message, true); }
});

document.getElementById('btnReset').addEventListener('click', async () => {
    try {
        await api('/api/reset', { method: 'POST' });
        state.selectedId = null;
        await reload();
        toast('演示数据已重置');
    } catch (e) { toast(e.message, true); }
});

/* ---------------- 启动 ---------------- */

(async function boot() {
    try {
        const hashId = decodeURIComponent((location.hash || '').replace('#', ''));
        await reload(hashId || null);
    } catch (e) {
        toast('初始化失败：' + e.message, true);
    }
})();
