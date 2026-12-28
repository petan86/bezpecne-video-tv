'use strict';
// Czech in a Czech browser, English elsewhere. Elements with data-en get their English text.
const CS = typeof navigator === 'undefined' || !navigator.language || /^cs\b/i.test(navigator.language);
function T(cs, en) { return CS ? cs : en; }
if (!CS && typeof document.querySelectorAll === 'function') {
    document.documentElement.lang = 'en';
    document.querySelectorAll('[data-en]').forEach(node => { node.innerHTML = node.getAttribute('data-en'); });
    document.querySelectorAll('[data-en-placeholder]').forEach(node => { node.placeholder = node.getAttribute('data-en-placeholder'); });
    document.querySelectorAll('[data-en-alt]').forEach(node => { node.alt = node.getAttribute('data-en-alt'); });
    if (document.title) document.title = document.querySelector('meta[name=title-en]')?.content || document.title;
}
const byId = id => document.getElementById(id);
const urlInput = byId('url'), preview = byId('preview'), status = byId('status');
const localSession = '__LAN_SESSION_TOKEN__';
const supplied = /^[A-Za-z0-9_-]{32}$/.test(localSession) ? localSession : location.hash.slice(1);
let token = /^[A-Za-z0-9_-]{32}$/.test(supplied) ? supplied : '';
try {
    if (token) sessionStorage.setItem('parentSession', token);
    else token = sessionStorage.getItem('parentSession') || '';
} catch (_) { }
history.replaceState(null, '', '/');
let selectedId = null, selectedType = 'video';
let profiles = [];
const names = {};
/** Rebuilds the recipient choice from the profiles the TV reports, keeping the current selection. */
let customProfiles = new Set();
function profileRemoveButton(profile, name) {
    const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove-profile';
    remove.textContent = T('Smazat profil', 'Delete profile');
    remove.addEventListener('click', async () => {
        if (!confirm(T('Smazat profil „', 'Delete profile “') + name + T('“? Smažou se i jeho povolená videa, kategorie a rozkoukaná videa. Nejde to vrátit.', '”? Its allowed videos, categories and watch progress are deleted too. This cannot be undone.'))) return;
        remove.disabled = true;
        try { await api('/api/profile/remove', {profile}); message(T('Profil „', 'Profile “') + name + T('“ je smazaný.', '” was deleted.'), 'success'); await loadManaged(); }
        catch (error) { message(error.message, 'error'); remove.disabled = false; }
    });
    return remove;
}
function showProfiles(list) {
    if (!Array.isArray(list)) return;
    customProfiles = new Set(list.filter(item => item.custom).map(item => item.id));
    profiles = list.filter(item => /^[a-z0-9]{1,24}$/.test(item.id)).map(item => [item.id, (item.emoji ? item.emoji + ' ' : '') + item.name]);
    for (const item of list) if (item.dative) names[item.id] = item.dative;
    const box = byId('profileChoices');
    if (!box) return;
    const current = document.querySelector('input[name=profile]:checked')?.value;
    box.textContent = '';
    const options = profiles.slice();
    if (!options.length) { box.textContent = T('V aplikaci zatím není žádný profil. Založ ho ve Správci (👤 Nový profil).', 'There is no profile in the app yet. Create one in the Parent area (👤 New profile).'); return; }
    options.forEach(([id, label], index) => {
        const wrapper = document.createElement('label');
        const input = document.createElement('input'); input.type = 'radio'; input.name = 'profile'; input.value = id;
        input.checked = current ? current === id : index === 0;
        const text = document.createElement('span'); text.textContent = label;
        wrapper.append(input, text); box.append(wrapper);
    });
    if (!document.querySelector('input[name=profile]:checked') && box.querySelector('input')) box.querySelector('input').checked = true;
}
function message(text, kind = '') { status.textContent = text; status.className = kind; }
function savedCode() { try { return localStorage.getItem('pairCode') || ''; } catch (_) { return ''; } }
/** Exchanges the code shown on the TV (Správce) for a session; the code is remembered in this browser. */
async function pairWith(code) {
    const response = await fetch('/api/pair', {method: 'POST', headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({code}), cache: 'no-store'});
    const result = await response.json();
    if (!response.ok) {
        if (response.status === 403) try { localStorage.removeItem('pairCode'); } catch (_) { }
        throw new Error(result.error || T('Kód nesouhlasí.', 'Wrong code.'));
    }
    token = result.token;
    try { sessionStorage.setItem('parentSession', token); localStorage.setItem('pairCode', code); } catch (_) { }
}
function showPairing(text) {
    const form = byId('pairing');
    if (!form) return false;
    form.hidden = false; byId('previewButton').disabled = true;
    message(text, 'error');
    return true;
}
async function api(path, data, retried = false) {
    const abort = new AbortController();
    const timeout = setTimeout(() => abort.abort(), 15000);
    try {
        const response = await fetch(path, {method: 'POST', headers: {
            'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token
        }, body: JSON.stringify(data), signal: abort.signal, cache: 'no-store'});
        const result = await response.json();
        if (response.status === 403 && byId('pairing')) {
            // The TV restarted (new session) or a new code was issued: pair again with the saved code once.
            token = '';
            try { sessionStorage.removeItem('parentSession'); } catch (_) { }
            const code = savedCode();
            if (!retried && code) {
                try { await pairWith(code); return await api(path, data, true); } catch (_) { }
            }
            showPairing(T('Zadej kód z TV (Správce, dole „Kód pro telefon a PC“).', 'Enter the code from the app (Parent area, at the bottom: “Code for phone and PC”).'));
            throw new Error(result.error || T('Je potřeba kód z TV.', 'The code from the app is needed.'));
        }
        if (!response.ok) throw new Error(result.error || T('Požadavek se nepodařilo dokončit.', 'The request could not be completed.'));
        return result;
    } catch (error) {
        if (error instanceof TypeError || error.name === 'AbortError')
            throw new Error(T('TV neodpovídá. Zkontroluj domácí síť a spuštěnou aplikaci v TV. Potom obnov tuto stránku.', 'The app is not responding. Check the home network and that the app is open, then reload this page.'));
        throw error;
    } finally { clearTimeout(timeout); }
}
byId('lookup').addEventListener('submit', async event => {
    event.preventDefault();
    if (!token) return;
    preview.hidden = true; selectedId = null;
    byId('previewButton').disabled = true; urlInput.disabled = true;
    message(T('Načítám…', 'Loading…'));
    try {
        const data = await api('/api/preview', {url: urlInput.value.trim()});
        selectedId = data.id;
        selectedType = data.type === 'channel' ? 'channel' : 'video';
        const channel = selectedType === 'channel';
        byId('thumbnail').hidden = channel;
        if (!channel) byId('thumbnail').src = 'https://i.ytimg.com/vi/' + selectedId + '/mqdefault.jpg';
        byId('title').value = data.title || '';
        byId('title').disabled = false; byId('recipients').disabled = false;
        byId('author').textContent = channel ? '📺 Celý kanál – povolí se i všechna jeho budoucí videa.' : (data.author || '');
        byId('titleLabel').textContent = channel ? 'Název kanálu' : T('Název videa', 'Video title');
        byId('recipientsLegend').textContent = channel ? 'Komu kanál povolit?' : T('Komu video povolit?', 'Who may watch it?');
        byId('add').textContent = channel ? 'Povolit celý kanál' : T('Povolit video', 'Allow video');
        byId('add').disabled = false; byId('another').hidden = true;
        preview.hidden = false;
        message(data.warning || (channel ? 'Zkontroluj kanál a vyber, komu ho chceš povolit.'
            : T('Zkontroluj video a vyber, komu ho chceš povolit.', 'Check the video and choose who may watch it.')), data.unplayable ? 'error' : '');
        preview.scrollIntoView({behavior: 'smooth', block: 'start'});
    } catch (error) { message(error.message, 'error'); }
    finally { byId('previewButton').disabled = false; urlInput.disabled = false; }
});
urlInput.addEventListener('input', () => { selectedId = null; preview.hidden = true; message(''); });
byId('add').addEventListener('click', async () => {
    if (!selectedId) return;
    const chosen = document.querySelector('input[name=profile]:checked');
    if (!chosen) { message(T('Nejdřív založ profil ve Správci aplikace.', 'First create a profile in the app\'s Parent area.'), 'error'); return; }
    const profile = chosen.value;
    byId('add').disabled = true; byId('previewButton').disabled = true; urlInput.disabled = true;
    byId('title').disabled = true; byId('recipients').disabled = true;
    message(T('Ukládám do TV…', 'Saving…'));
    try {
        await api('/api/add', {id: selectedId, type: selectedType, title: byId('title').value.trim(), profile});
        message(selectedType === 'channel'
            ? '✓ Celý kanál je povolený ' + (names[profile] || profile) + '.\nNa TV otevři znovu profil – videa z kanálu se načtou mezi ostatními.'
            : T('✓ Video je povolené ', '✓ The video is allowed ') + (names[profile] || profile) + T('.\nNa TV otevři znovu profil dítěte. Video najdeš v kategorii Vše.', '.\nOpen the child\'s profile again in the app. The video is in the All category.'), 'success');
        byId('another').hidden = false;
        loadManaged();
    } catch (error) {
        message(error.message, 'error'); byId('add').disabled = false;
        byId('title').disabled = false; byId('recipients').disabled = false;
    }
    finally { byId('previewButton').disabled = false; urlInput.disabled = false; }
});
byId('another').addEventListener('click', () => {
    selectedId = null; preview.hidden = true; urlInput.value = ''; message(''); urlInput.focus();
});
function itemRow(profile, type, item) {
    const tile = document.createElement('div'); tile.className = 'tile';
    if (type === 'video') {
        tile.draggable = true;
        tile.addEventListener('dragstart', event => {
            event.dataTransfer.effectAllowed = 'move';
            event.dataTransfer.setData('text/plain', item.id);
            tile.classList.add('dragging');
        });
        tile.addEventListener('dragend', () => tile.classList.remove('dragging'));
    }
    const name = item.title || item.id;
    let thumb;
    if (type === 'video' && /^[A-Za-z0-9_-]{11}$/.test(item.id)) {
        thumb = document.createElement('img');
        thumb.src = 'https://i.ytimg.com/vi/' + item.id + '/mqdefault.jpg';
        thumb.alt = ''; thumb.loading = 'lazy'; thumb.referrerPolicy = 'no-referrer';
    } else {
        thumb = document.createElement('div'); thumb.className = 'thumb'; thumb.textContent = '📺';
    }
    tile.append(thumb);
    if (type === 'channel') {
        const kind = document.createElement('span'); kind.className = 'kind'; kind.textContent = 'Kanál';
        tile.append(kind);
    }
    const label = document.createElement('div'); label.className = 'name'; label.title = name;
    const text = document.createElement('span'); text.textContent = name; label.append(text);
    const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove';
    remove.textContent = '×'; remove.setAttribute('aria-label', T('Odebrat: ', 'Remove: ') + name); remove.title = T('Odebrat', 'Remove');
    remove.addEventListener('click', async () => {
        if (!confirm(T('Odebrat „', 'Remove “') + name + '“?')) return;
        remove.disabled = true; tile.classList.add('busy');
        try { await api('/api/remove', {profile, type, id: item.id}); await loadManaged(); }
        catch (error) { message(error.message, 'error'); remove.disabled = false; tile.classList.remove('busy'); }
    });
    tile.append(label, remove); return tile;
}
function subheading(text) { const h = document.createElement('h4'); h.textContent = text; return h; }
function emptyNote(text) { const p = document.createElement('p'); p.className = 'empty'; p.textContent = text; return p; }
// Colours and pictures a tab may have (sent by the app with the list).
let tabColors = [], tabEmoji = [];
/** Inline editor for a coloured tab: name, colour and picture, like in the app. */
function tabEditor(profile, category, onClose) {
    const panel = document.createElement('div'); panel.className = 'tab-editor';
    const name = document.createElement('input'); name.type = 'text'; name.maxLength = 30;
    name.placeholder = T('Název (např. Auta)', 'Name (e.g. Cars)'); name.value = category?.title || '';
    let color = category?.color || tabColors[0] || '#E53935', emoji = category?.emoji || tabEmoji[1] || '⭐';
    const preview = document.createElement('div'); preview.className = 'tab-preview';
    const colorRow = document.createElement('div'); colorRow.className = 'tab-choices';
    const emojiRow = document.createElement('div'); emojiRow.className = 'tab-choices';
    const redraw = () => {
        preview.textContent = emoji + '  ' + (name.value.trim() || T('Záložka', 'Tab'));
        if (preview.style) preview.style.background = color;
        for (const button of colorRow.children) button.classList.toggle('chosen', button.dataset.value === color);
        for (const button of emojiRow.children) button.classList.toggle('chosen', button.dataset.value === emoji);
    };
    for (const value of tabColors) {
        const dot = document.createElement('button'); dot.type = 'button'; dot.className = 'tab-color';
        dot.dataset.value = value; if (dot.style) dot.style.background = value; dot.setAttribute('aria-label', value);
        dot.addEventListener('click', () => { color = value; redraw(); }); colorRow.append(dot);
    }
    for (const value of tabEmoji) {
        const pick = document.createElement('button'); pick.type = 'button'; pick.className = 'tab-emoji';
        pick.dataset.value = value; pick.textContent = value;
        pick.addEventListener('click', () => { emoji = value; redraw(); }); emojiRow.append(pick);
    }
    name.addEventListener('input', redraw);
    const actions = document.createElement('div'); actions.className = 'tab-actions';
    const save = document.createElement('button'); save.type = 'button'; save.textContent = T('Uložit', 'Save');
    const cancel = document.createElement('button'); cancel.type = 'button'; cancel.className = 'secondary'; cancel.textContent = T('Zrušit', 'Cancel');
    save.addEventListener('click', async () => {
        const title = name.value.trim();
        if (!title) { message(T('Zadejte název záložky.', 'Enter a tab name.'), 'error'); return; }
        try {
            if (category) await api('/api/category/edit', {profile, id: category.id, title, emoji, color});
            else await api('/api/category/create', {profile, title, emoji, color});
            await loadManaged();
        } catch (error) { message(error.message, 'error'); }
    });
    cancel.addEventListener('click', onClose);
    actions.append(save, cancel);
    panel.append(preview, name, colorRow, emojiRow, actions); redraw(); return panel;
}
function categoryColumn(profile, category, videos) {
    const column = document.createElement('section'); column.className = 'category';
    if (category?.color && column.style) column.style.borderTop = '8px solid ' + category.color;
    const header = document.createElement('div'); header.className = 'category-header';
    const heading = document.createElement('h5');
    heading.textContent = category ? (category.emoji ? category.emoji + '  ' : '') + category.title : T('Bez kategorie', 'No category');
    if (category?.color) { heading.className = 'tab-label'; if (heading.style) heading.style.background = category.color; }
    header.append(heading);
    if (category) {
        const change = document.createElement('button'); change.type = 'button'; change.className = 'category-remove';
        change.textContent = '✎'; change.title = T('Upravit záložku', 'Edit tab'); change.setAttribute('aria-label', T('Upravit záložku ', 'Edit tab ') + category.title);
        change.addEventListener('click', () => {
            const open = column.querySelector ? column.querySelector('.tab-editor') : null;
            if (open) { open.remove(); return; }
            const editor = tabEditor(profile, category, () => editor.remove());
            header.after ? header.after(editor) : column.append(editor);
        });
        header.append(change);
        const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'category-remove';
        remove.textContent = '×'; remove.title = T('Smazat kategorii', 'Delete category'); remove.setAttribute('aria-label', T('Smazat kategorii ', 'Delete category ') + category.title);
        remove.addEventListener('click', async () => {
            if (!confirm(T('Smazat kategorii „', 'Delete category “') + category.title + T('“? Videa zůstanou povolená a přesunou se do „Bez kategorie“.', '”? The videos stay allowed and move to “No category”.'))) return;
            try { await api('/api/category/remove', {profile, id: category.id}); await loadManaged(); }
            catch (error) { message(error.message, 'error'); }
        });
        header.append(remove);
    }
    const list = document.createElement('div'); list.className = 'profile-list category-videos';
    if (!videos.length) list.append(emptyNote(T('Sem přetáhněte video.', 'Drag a video here.')));
    for (const item of videos) list.append(itemRow(profile, 'video', item));
    const acceptDrop = event => { event.preventDefault(); column.classList.add('drop-target'); if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'; };
    column.addEventListener('dragenter', acceptDrop); column.addEventListener('dragover', acceptDrop);
    column.addEventListener('dragleave', event => { if (!column.contains(event.relatedTarget)) column.classList.remove('drop-target'); });
    column.addEventListener('drop', async event => {
        event.preventDefault(); column.classList.remove('drop-target');
        const id = event.dataTransfer.getData('text/plain');
        if (!/^[A-Za-z0-9_-]{11}$/.test(id)) return;
        try { await api('/api/category/move', {profile, id, category: category?.id || ''}); await loadManaged(); }
        catch (error) { message(error.message, 'error'); }
    });
    column.append(header, list); return column;
}
function categoryBoard(profile, categories, videos) {
    const wrapper = document.createElement('div');
    const toolbar = document.createElement('div'); toolbar.className = 'category-toolbar';
    const add = document.createElement('button'); add.type = 'button'; add.className = 'add-category'; add.textContent = T('+  Nová záložka', '+  New tab');
    let editor = null;
    add.addEventListener('click', () => {
        if (editor) { editor.remove(); editor = null; return; }
        editor = tabEditor(profile, null, () => { editor.remove(); editor = null; });
        toolbar.after ? toolbar.after(editor) : wrapper.append(editor);
    });
    const help = document.createElement('span'); help.textContent = T('Videa přesouvejte přetažením myší. Barva a obrázek záložky pomůže dětem, které ještě nečtou.', 'Move videos by dragging them with the mouse. A tab\'s colour and picture help children who cannot read yet.');
    toolbar.append(add, help); wrapper.append(toolbar);
    const board = document.createElement('div'); board.className = 'category-board';
    for (const category of categories) board.append(categoryColumn(profile, category, videos.filter(video => video.category === category.id)));
    board.append(categoryColumn(profile, null, videos.filter(video => !video.category || !categories.some(category => category.id === video.category))));
    wrapper.append(board); return wrapper;
}
function channelCard(profile, item) {
    const card = document.createElement('div'); card.className = 'channel';
    const name = item.title || item.id;
    const icon = document.createElement('span'); icon.className = 'icon'; icon.textContent = '📺';
    const info = document.createElement('div'); info.className = 'info';
    const title = document.createElement('div'); title.className = 'title'; title.textContent = name; title.title = name;
    info.append(title);
    if (/^UC[A-Za-z0-9_-]{22}$/.test(item.id)) {
        const link = document.createElement('a'); link.href = 'https://www.youtube.com/channel/' + item.id;
        link.target = '_blank'; link.rel = 'noopener noreferrer'; link.textContent = 'Otevřít na YouTube';
        info.append(link);
    }
    card.append(icon, info);
    {
        const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove';
        remove.textContent = '×'; remove.setAttribute('aria-label', 'Odebrat kanál: ' + name); remove.title = 'Odebrat kanál';
        remove.addEventListener('click', async () => {
            if (!confirm('Odebrat kanál „' + name + '“? Videa z tohoto kanálu se přestanou dětem nabízet.')) return;
            remove.disabled = true; card.classList.add('busy');
            try { await api('/api/remove', {profile, type: 'channel', id: item.id}); await loadManaged(); }
            catch (error) { message(error.message, 'error'); remove.disabled = false; card.classList.remove('busy'); }
        });
        card.append(remove);
    }
    return card;
}
async function loadManaged() {
    if (!token) return;
    const root = byId('managed'); byId('refresh').disabled = true;
    try {
        const data = await api('/api/list', {}); root.textContent = '';
        tabColors = data.tabColors || []; tabEmoji = data.tabEmoji || [];
        showProfiles(data.profiles);
        for (const [profile, name] of profiles) {
            const heading = document.createElement('h3'); heading.textContent = name;
            if (customProfiles.has(profile)) heading.append(profileRemoveButton(profile, name));
            root.append(heading);
            const videos = data[profile]?.videos || [], categories = data[profile]?.categories || [];
            root.append(subheading(T('Povolená videa (', 'Allowed videos (') + videos.length + ')'));
            root.append(categoryBoard(profile, categories, videos));
        }
    } catch (error) { message(error.message, 'error'); }
    finally { byId('refresh').disabled = false; }
}
byId('refresh').addEventListener('click', loadManaged);
// Fill this TV's address into the sharing instructions.
if (typeof document.querySelectorAll === 'function')
    document.querySelectorAll('.origin').forEach(node => { node.textContent = location.origin; });
const pairingForm = byId('pairing');
if (pairingForm) pairingForm.addEventListener('submit', async event => {
    event.preventDefault();
    try {
        await pairWith(byId('pairCode').value.replace(/\s/g, ''));
        pairingForm.hidden = true; byId('previewButton').disabled = false;
        message(T('✓ Spárováno. Tento prohlížeč si kód pamatuje.', '✓ Paired. This browser remembers the code.'), 'success');
        loadManaged();
    } catch (error) { message(error.message, 'error'); }
});
async function start() {
    if (!token && savedCode()) { try { await pairWith(savedCode()); } catch (_) { } }
    if (token) { loadManaged(); return; }
    if (showPairing(T('Zadej kód z TV. Najdeš ho ve Správci dole („Kód pro telefon a PC“). Zadává se jen jednou.', 'Enter the code from the app. It is at the bottom of the Parent area (“Code for phone and PC”). You enter it only once.'))) return;
    byId('previewButton').disabled = true;
    message(T('Nejprve v rodičovské správě na TV otevři „Přidat video z mobilu“ a naskenuj QR kód.', 'First open the Parent area in the app and scan the QR code.'), 'error');
}
start();
