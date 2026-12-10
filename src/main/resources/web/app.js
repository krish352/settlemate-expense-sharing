const $ = (selector) => document.querySelector(selector);
const ui = {
  shell: $('#appShell'), gate: $('#loginGate'), loginForm: $('#loginForm'), loginError: $('#loginError'),
  groupNav: $('#groupNav'), empty: $('#emptyState'), dashboard: $('#dashboard'),
  createDialog: $('#createGroupDialog'), memberDialog: $('#addMemberDialog'), expenseDialog: $('#addExpenseDialog'),
  toast: $('#toast'), currency: $('#currencySelect')
};
let state = { groups: [] };
let activeGroupId = localStorage.getItem('settlemate-group') || '';
let currency = localStorage.getItem('settlemate-currency') || 'INR';
let toastTimer;

ui.currency.value = currency;
ui.currency.addEventListener('change', () => { currency = ui.currency.value; localStorage.setItem('settlemate-currency', currency); render(); });

function showToast(message) {
  ui.toast.textContent = message;
  ui.toast.classList.add('visible');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => ui.toast.classList.remove('visible'), 2600);
}

function showLogin() {
  ui.shell.classList.add('hidden');
  ui.gate.classList.remove('hidden');
  $('#loginPassword').focus();
}

function showApp() {
  ui.gate.classList.add('hidden');
  ui.shell.classList.remove('hidden');
}

async function request(path, options = {}) {
  const headers = { ...(options.body ? { 'Content-Type': 'application/json' } : {}), ...(options.headers || {}) };
  const token = sessionStorage.getItem('settlemate-token');
  if (token && path !== '/api/login') headers.Authorization = `Bearer ${token}`;
  const response = await fetch(path, { ...options, headers });
  const payload = await response.json().catch(() => ({}));
  if (response.status === 401 && path !== '/api/login') {
    sessionStorage.removeItem('settlemate-token');
    showLogin();
  }
  if (!response.ok) throw new Error(payload.error || 'Something went wrong. Please try again.');
  return payload;
}

async function boot() {
  try {
    const config = await request('/api/config');
    if (config.authEnabled && !sessionStorage.getItem('settlemate-token')) { showLogin(); return; }
    showApp();
    $('#logoutButton').classList.toggle('hidden', !config.authEnabled);
    await refresh();
  } catch (error) {
    showLogin();
    $('#loginError').textContent = error.message;
  }
}

async function refresh() {
  try {
    state = await request('/api/state');
    if (!state.groups.some(group => group.id === activeGroupId)) activeGroupId = state.groups[0]?.id || '';
    if (activeGroupId) localStorage.setItem('settlemate-group', activeGroupId);
    render();
  } catch (error) {
    showToast(error.message);
  }
}

function currentGroup() { return state.groups.find(group => group.id === activeGroupId) || null; }
function fmt(cents) {
  try { return new Intl.NumberFormat(undefined, { style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 2 }).format((cents || 0) / 100); }
  catch { return `${(cents / 100).toFixed(2)} ${currency}`; }
}
function initials(name) { return name.trim().split(/\s+/).slice(0, 2).map(part => part[0] || '').join('').toUpperCase(); }
function escapeHtml(value) { return String(value ?? '').replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[char])); }
function avatar(name, index = 0) { return `<span class="member-avatar avatar-${index % 5}" aria-hidden="true">${escapeHtml(initials(name) || '?')}</span>`; }

function render() {
  renderGroups();
  const group = currentGroup();
  const hasGroups = state.groups.length > 0;
  ui.empty.classList.toggle('hidden', hasGroups);
  ui.dashboard.classList.toggle('hidden', !group);
  $('#breadcrumbGroup').textContent = group?.name || 'Overview';
  $('#addExpenseButton').disabled = !group || group.members.length < 2;
  $('#addPersonButton').disabled = !group;
  if (!group) return;
  $('#groupTitle').textContent = group.name;
  $('#groupMeta').textContent = `${group.members.length} ${group.members.length === 1 ? 'person' : 'people'} · ${group.expenses.length} ${group.expenses.length === 1 ? 'expense' : 'expenses'}`;
  $('#groupTotal').textContent = fmt(group.totalCents);
  $('#groupCount').textContent = `${group.expenses.length} shared ${group.expenses.length === 1 ? 'expense' : 'expenses'}`;
  $('#statShared').textContent = fmt(group.totalCents);
  $('#statPeople').textContent = String(group.members.length);
  $('#statActivity').textContent = String(group.expenses.length + group.payments.length);
  const absoluteOpen = group.members.reduce((sum, member) => sum + Math.max(0, member.balanceCents), 0);
  $('#statSettle').textContent = fmt(absoluteOpen);
  renderBalances(group);
  renderActivity(group);
  renderSettlements(group);
  renderPeople(group);
}

function renderGroups() {
  if (!state.groups.length) {
    ui.groupNav.innerHTML = '<div class="group-nav-empty">Your groups will live here.</div>';
    return;
  }
  ui.groupNav.innerHTML = state.groups.map((group, index) => `<button type="button" class="group-nav-button ${group.id === activeGroupId ? 'selected' : ''}" data-group-id="${escapeHtml(group.id)}"><span class="group-nav-icon">${['✳', '◉', '⌂', '◇'][index % 4]}</span><span>${escapeHtml(group.name)}</span></button>`).join('');
  ui.groupNav.querySelectorAll('[data-group-id]').forEach(button => button.addEventListener('click', () => selectGroup(button.dataset.groupId)));
}

function selectGroup(id) {
  activeGroupId = id;
  localStorage.setItem('settlemate-group', id);
  render();
}

function renderBalances(group) {
  const host = $('#balanceList');
  if (!group.members.length) { host.innerHTML = '<div class="balance-placeholder">Add your people to see everyone’s balance here.</div>'; return; }
  host.innerHTML = group.members.map((member, index) => {
    const balance = member.balanceCents;
    const status = balance > 0 ? 'is owed' : balance < 0 ? 'owes' : 'settled';
    const value = balance > 0 ? `+${fmt(balance)}` : fmt(balance);
    const style = balance > 0 ? 'positive' : balance < 0 ? 'negative' : 'neutral';
    const detail = balance > 0 ? 'should receive' : balance < 0 ? 'should pay' : 'all square';
    return `<div class="balance-row"><div class="member-chip">${avatar(member.name, index)}<div><div class="member-name">${escapeHtml(member.name)}</div><div class="member-subtitle">${status}</div></div></div><div class="balance-value ${style}">${value}<small>${detail}</small></div></div>`;
  }).join('');
}

function renderActivity(group) {
  const activities = [
    ...group.expenses.map(item => ({ ...item, kind: 'expense', sortWhen: item.when })),
    ...group.payments.map(item => ({ ...item, kind: 'payment', sortWhen: item.when }))
  ].sort((a, b) => b.sortWhen.localeCompare(a.sortWhen));
  $('#activityCount').textContent = `${activities.length} ${activities.length === 1 ? 'item' : 'items'}`;
  if (!activities.length) { $('#activityList').innerHTML = '<div class="activity-empty">Your first shared expense will show up here.</div>'; return; }
  $('#activityList').innerHTML = activities.slice(0, 8).map(item => {
    const date = new Date(item.when.replace(' ', 'T'));
    const dateText = Number.isNaN(date.getTime()) ? item.when : date.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
    if (item.kind === 'payment') return `<div class="activity-row"><span class="activity-icon payment">↗</span><div><div class="activity-title">${escapeHtml(item.fromName)} paid ${escapeHtml(item.toName)}</div><div class="activity-subtitle">Repayment · ${dateText}</div></div><div class="activity-amount">${fmt(item.amountCents)}<small>settled</small></div></div>`;
    return `<div class="activity-row"><span class="activity-icon">↗</span><div><div class="activity-title">${escapeHtml(item.description)}</div><div class="activity-subtitle">${escapeHtml(item.payerName)} paid · ${dateText}</div></div><div class="activity-amount">${fmt(item.totalCents)}<small>${item.shares ? Object.keys(item.shares).length : 0} people</small></div></div>`;
  }).join('');
}

function renderSettlements(group) {
  const list = $('#settlementList');
  const settled = $('#settledMessage');
  if (!group.suggestions.length) {
    list.innerHTML = '';
    settled.classList.remove('hidden');
    return;
  }
  settled.classList.add('hidden');
  list.innerHTML = group.suggestions.map((item, index) => `<div class="settlement-row"><div class="settlement-copy"><strong>${escapeHtml(item.fromName)}</strong> pays <strong>${escapeHtml(item.toName)}</strong><span class="transfer-amount">${fmt(item.amountCents)}</span></div><button class="settle-action" type="button" data-settle-index="${index}">Record repayment</button></div>`).join('');
  list.querySelectorAll('[data-settle-index]').forEach(button => button.addEventListener('click', async () => {
    const transfer = group.suggestions[Number(button.dataset.settleIndex)];
    button.disabled = true;
    try {
      await request(`/api/groups/${encodeURIComponent(group.id)}/payments`, { method: 'POST', body: JSON.stringify({ fromId: transfer.fromId, toId: transfer.toId, amount: (transfer.amountCents / 100).toFixed(2) }) });
      await refresh(); showToast('Repayment recorded. Balances updated.');
    } catch (error) { button.disabled = false; showToast(error.message); }
  }));
}

function renderPeople(group) {
  $('#peopleList').innerHTML = group.members.length ? group.members.map((member, index) => `<div class="person-pill">${avatar(member.name, index)}<span>${escapeHtml(member.name)}</span></div>`).join('') : '<div class="empty-inline">No people yet.</div>';
  $('#expensePayer').innerHTML = group.members.map(member => `<option value="${escapeHtml(member.id)}">${escapeHtml(member.name)}</option>`).join('');
}

function createGroupDialog() { ui.createDialog.showModal(); setTimeout(() => $('#newGroupName').focus(), 40); }
function addMemberDialog() {
  const group = currentGroup();
  if (!group) { createGroupDialog(); return; }
  $('#memberGroupName').textContent = group.name;
  ui.memberDialog.showModal(); setTimeout(() => $('#newMemberName').focus(), 40);
}
function openExpenseDialog() {
  const group = currentGroup();
  if (!group) { createGroupDialog(); return; }
  if (group.members.length < 2) { showToast('Add at least two people before adding an expense.'); addMemberDialog(); return; }
  $('#expenseError').textContent = '';
  $('#expenseAmount').value = '';
  $('#expenseDescription').value = '';
  $('#splitMode').value = 'equal';
  $('#amountCurrency').textContent = new Intl.NumberFormat(undefined, { style: 'currency', currency, maximumFractionDigits: 0 }).formatToParts(0).find(part => part.type === 'currency')?.value || currency;
  updateSplitControls();
  ui.expenseDialog.showModal(); setTimeout(() => $('#expenseDescription').focus(), 40);
}

function updateSplitControls() {
  const group = currentGroup();
  const mode = $('#splitMode').value;
  if (!group) return;
  if (mode === 'equal') { $('#splitControls').innerHTML = `<div class="split-total">Split across all ${group.members.length} people.</div>`; return; }
  if (mode === 'selected') {
    $('#splitControls').innerHTML = `<div class="split-choice-list">${group.members.map((member, i) => `<label class="split-choice">${avatar(member.name, i)}<span>${escapeHtml(member.name)}</span><input class="split-member-check" type="checkbox" value="${escapeHtml(member.id)}" checked></label>`).join('')}</div>`;
    return;
  }
  $('#splitControls').innerHTML = group.members.map((member, i) => `<label class="share-entry"><span>${avatar(member.name, i)} ${escapeHtml(member.name)}</span><input class="exact-share" data-member-id="${escapeHtml(member.id)}" type="number" min="0" step="0.01" value="0.00" aria-label="${escapeHtml(member.name)} share"></label>`).join('') + '<p id="splitTotal" class="split-total">Enter the amount each person owes.</p>';
  document.querySelectorAll('.exact-share').forEach(input => input.addEventListener('input', updateExactTotal));
}

function updateExactTotal() {
  const sum = [...document.querySelectorAll('.exact-share')].reduce((total, input) => total + Math.round((Number(input.value) || 0) * 100), 0);
  $('#splitTotal').textContent = `Shares entered: ${fmt(sum)}`;
}

async function submitForm(form, endpoint, toBody, dialog, after) {
  const button = form.querySelector('button[type="submit"]');
  button.disabled = true;
  try {
    const body = toBody(new FormData(form));
    await request(endpoint, { method: 'POST', body: JSON.stringify(body) });
    dialog.close();
    if (after) await after();
    await refresh();
    showToast('Saved. Everyone’s balances are up to date.');
  } catch (error) {
    const target = form.querySelector('.form-error');
    if (target) target.textContent = error.message;
    else showToast(error.message);
  } finally { button.disabled = false; }
}

ui.loginForm.addEventListener('submit', async event => {
  event.preventDefault(); ui.loginError.textContent = '';
  const button = ui.loginForm.querySelector('button[type="submit"]'); button.disabled = true;
  try {
    const result = await request('/api/login', { method: 'POST', body: JSON.stringify({ password: $('#loginPassword').value }) });
    sessionStorage.setItem('settlemate-token', result.token); $('#loginPassword').value = '';
    showApp(); $('#logoutButton').classList.remove('hidden'); await refresh();
  } catch (error) { ui.loginError.textContent = error.message; }
  finally { button.disabled = false; }
});

$('#logoutButton').addEventListener('click', () => { sessionStorage.removeItem('settlemate-token'); showLogin(); });
$('#sideCreateGroup').addEventListener('click', createGroupDialog);
$('#emptyCreateGroup').addEventListener('click', createGroupDialog);
$('#addPersonButton').addEventListener('click', addMemberDialog);
$('#peopleAddButton').addEventListener('click', addMemberDialog);
$('#peopleAddText').addEventListener('click', addMemberDialog);
$('#addExpenseButton').addEventListener('click', openExpenseDialog);
$('#refreshButton').addEventListener('click', refresh);
$('#groupPickerButton').addEventListener('click', () => {
  if (state.groups.length < 2) { showToast('Create another group to switch groups.'); return; }
  const index = state.groups.findIndex(group => group.id === activeGroupId);
  selectGroup(state.groups[(index + 1) % state.groups.length].id);
});
$('#splitMode').addEventListener('change', updateSplitControls);

$('#createGroupForm').addEventListener('submit', event => {
  event.preventDefault();
  submitForm(event.currentTarget, '/api/groups', data => ({ name: data.get('name') }), ui.createDialog, async () => {
    const fresh = await request('/api/state');
    const latest = fresh.groups[fresh.groups.length - 1];
    if (latest) { activeGroupId = latest.id; localStorage.setItem('settlemate-group', latest.id); }
  });
});

$('#addMemberForm').addEventListener('submit', event => {
  event.preventDefault();
  const group = currentGroup(); if (!group) return;
  submitForm(event.currentTarget, `/api/groups/${encodeURIComponent(group.id)}/members`, data => ({ name: data.get('name') }), ui.memberDialog, null);
});

$('#addExpenseForm').addEventListener('submit', event => {
  event.preventDefault();
  const group = currentGroup(); if (!group) return;
  const mode = $('#splitMode').value;
  const payload = { description: $('#expenseDescription').value.trim(), amount: $('#expenseAmount').value, payerId: $('#expensePayer').value, splitMode: mode };
  if (mode === 'selected') payload.memberIds = [...document.querySelectorAll('.split-member-check:checked')].map(input => input.value);
  if (mode === 'exact') {
    payload.shares = {};
    document.querySelectorAll('.exact-share').forEach(input => { payload.shares[input.dataset.memberId] = input.value || '0'; });
  }
  submitForm(event.currentTarget, `/api/groups/${encodeURIComponent(group.id)}/expenses`, () => payload, ui.expenseDialog, null);
});

boot();
