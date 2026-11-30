'use strict';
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
let profiles = [['matysek', 'Matýsek'], ['filipek', 'Filípek'], ['hudba', 'Hudba']];
const names = {matysek: 'Matýskovi', filipek: 'Filípkovi', hudba: 'v Hudbě', both: 'Matýskovi i Filípkovi'};
/** Rebuilds the recipient choice from the profiles the TV reports, keeping the current selection. */
let customProfiles = new Set();
function profileRemoveButton(profile, name) {
    const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove-profile';
    remove.textContent = 'Smazat profil';
    remove.addEventListener('click', async () => {
        if (!confirm('Smazat profil „' + name + '“? Smažou se i jeho povolená videa, kanály, kategorie a rozkoukaná videa. Nejde to vrátit.')) return;
        remove.disabled = true;
        try { await api('/api/profile/remove', {profile}); message('Profil „' + name + '“ je smazaný.', 'success'); await loadManaged(); }
        catch (error) { message(error.message, 'error'); remove.disabled = false; }
    });
    return remove;
}
function showProfiles(list) {
    if (!Array.isArray(list) || !list.length) return;
    customProfiles = new Set(list.filter(item => item.custom).map(item => item.id));
    profiles = list.filter(item => /^[a-z0-9]{1,24}$/.test(item.id)).map(item => [item.id, (item.emoji ? item.emoji + ' ' : '') + item.name]);
    for (const item of list) if (item.dative) names[item.id] = item.dative;
    const box = byId('profileChoices');
    if (!box) return;
    const current = document.querySelector('input[name=profile]:checked')?.value;
    box.textContent = '';
    const options = profiles.slice();
    if (options.some(([id]) => id === 'matysek') && options.some(([id]) => id === 'filipek')) options.push(['both', 'Matýskovi i Filípkovi']);
    options.forEach(([id, label], index) => {
        const wrapper = document.createElement('label');
        const input = document.createElement('input'); input.type = 'radio'; input.name = 'profile'; input.value = id;
        input.checked = current ? current === id : index === 0;
        const text = document.createElement('span'); text.textContent = label;
        wrapper.append(input, text); box.append(wrapper);
    });
    if (!document.querySelector('input[name=profile]:checked')) box.querySelector('input').checked = true;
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
        throw new Error(result.error || 'Kód nesouhlasí.');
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
            showPairing('Zadej kód z TV (Správce, dole „Kód pro telefon a PC“).');
            throw new Error(result.error || 'Je potřeba kód z TV.');
        }
        if (!response.ok) throw new Error(result.error || 'Požadavek se nepodařilo dokončit.');
        return result;
    } catch (error) {
        if (error instanceof TypeError || error.name === 'AbortError')
            throw new Error('TV neodpovídá. Zkontroluj domácí síť a spuštěnou aplikaci v TV. Potom obnov tuto stránku.');
        throw error;
    } finally { clearTimeout(timeout); }
}
byId('lookup').addEventListener('submit', async event => {
    event.preventDefault();
    if (!token) return;
    preview.hidden = true; selectedId = null;
    byId('previewButton').disabled = true; urlInput.disabled = true;
    message('Načítám…');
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
        byId('titleLabel').textContent = channel ? 'Název kanálu' : 'Název videa';
        byId('recipientsLegend').textContent = channel ? 'Komu kanál povolit?' : 'Komu video povolit?';
        byId('add').textContent = channel ? 'Povolit celý kanál' : 'Povolit video';
        byId('add').disabled = false; byId('another').hidden = true;
        preview.hidden = false;
        message(data.warning || (channel ? 'Zkontroluj kanál a vyber, komu ho chceš povolit.'
            : 'Zkontroluj video a vyber, komu ho chceš povolit.'));
        preview.scrollIntoView({behavior: 'smooth', block: 'start'});
    } catch (error) { message(error.message, 'error'); }
    finally { byId('previewButton').disabled = false; urlInput.disabled = false; }
});
urlInput.addEventListener('input', () => { selectedId = null; preview.hidden = true; message(''); });
byId('add').addEventListener('click', async () => {
    if (!selectedId) return;
    const profile = document.querySelector('input[name=profile]:checked').value;
    byId('add').disabled = true; byId('previewButton').disabled = true; urlInput.disabled = true;
    byId('title').disabled = true; byId('recipients').disabled = true;
    message('Ukládám do TV…');
    try {
        await api('/api/add', {id: selectedId, type: selectedType, title: byId('title').value.trim(), profile});
        message(selectedType === 'channel'
            ? '✓ Celý kanál je povolený ' + (names[profile] || profile) + '.\nNa TV otevři znovu profil – videa z kanálu se načtou mezi ostatními.'
            : '✓ Video je povolené ' + (names[profile] || profile) + '.\nNa TV otevři znovu profil dítěte. Video najdeš v kategorii Vše.', 'success');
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
    remove.textContent = '×'; remove.setAttribute('aria-label', 'Odebrat: ' + name); remove.title = 'Odebrat';
    remove.addEventListener('click', async () => {
        if (!confirm('Odebrat „' + name + '“?')) return;
        remove.disabled = true; tile.classList.add('busy');
        try { await api('/api/remove', {profile, type, id: item.id}); await loadManaged(); }
        catch (error) { message(error.message, 'error'); remove.disabled = false; tile.classList.remove('busy'); }
    });
    tile.append(label, remove); return tile;
}
function subheading(text) { const h = document.createElement('h4'); h.textContent = text; return h; }
function emptyNote(text) { const p = document.createElement('p'); p.className = 'empty'; p.textContent = text; return p; }
function categoryColumn(profile, category, videos) {
    const column = document.createElement('section'); column.className = 'category';
    const header = document.createElement('div'); header.className = 'category-header';
    const heading = document.createElement('h5'); heading.textContent = category?.title || 'Bez kategorie';
    header.append(heading);
    if (category) {
        const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'category-remove';
        remove.textContent = '×'; remove.title = 'Smazat kategorii'; remove.setAttribute('aria-label', 'Smazat kategorii ' + category.title);
        remove.addEventListener('click', async () => {
            if (!confirm('Smazat kategorii „' + category.title + '“? Videa zůstanou povolená a přesunou se do „Bez kategorie“.')) return;
            try { await api('/api/category/remove', {profile, id: category.id}); await loadManaged(); }
            catch (error) { message(error.message, 'error'); }
        });
        header.append(remove);
    }
    const list = document.createElement('div'); list.className = 'profile-list category-videos';
    if (!videos.length) list.append(emptyNote('Sem přetáhněte video.'));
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
    const add = document.createElement('button'); add.type = 'button'; add.className = 'add-category'; add.textContent = '+  Nová kategorie';
    add.addEventListener('click', async () => {
        const title = prompt('Název nové kategorie:');
        if (!title || !title.trim()) return;
        try { await api('/api/category/create', {profile, title: title.trim()}); await loadManaged(); }
        catch (error) { message(error.message, 'error'); }
    });
    const help = document.createElement('span'); help.textContent = 'Videa přesouvejte přetažením myší.';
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
        showProfiles(data.profiles);
        for (const [profile, name] of profiles) {
            const heading = document.createElement('h3'); heading.textContent = name;
            if (customProfiles.has(profile)) heading.append(profileRemoveButton(profile, name));
            root.append(heading);
            const channels = data[profile]?.channels || [], videos = data[profile]?.videos || [], categories = data[profile]?.categories || [];
            root.append(subheading('Povolené kanály (' + channels.length + ')'));
            const channelList = document.createElement('div'); channelList.className = 'channel-list';
            if (!channels.length) channelList.append(emptyNote('Žádné povolené kanály.'));
            for (const item of channels) channelList.append(channelCard(profile, item));
            root.append(channelList);
            root.append(subheading('Povolená videa (' + videos.length + ')'));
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
        message('✓ Spárováno. Tento prohlížeč si kód pamatuje.', 'success');
        loadManaged();
    } catch (error) { message(error.message, 'error'); }
});
async function start() {
    if (!token && savedCode()) { try { await pairWith(savedCode()); } catch (_) { } }
    if (token) { loadManaged(); return; }
    if (showPairing('Zadej kód z TV. Najdeš ho ve Správci dole („Kód pro telefon a PC“). Zadává se jen jednou.')) return;
    byId('previewButton').disabled = true;
    message('Nejprve v rodičovské správě na TV otevři „Přidat video z mobilu“ a naskenuj QR kód.', 'error');
}
start();
