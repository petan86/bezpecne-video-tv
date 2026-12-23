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
async function api(path, data) {
    const abort = new AbortController();
    const timeout = setTimeout(() => abort.abort(), 15000);
    try {
        const response = await fetch(path, {method: 'POST', headers: {
            'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token
        }, body: JSON.stringify(data), signal: abort.signal, cache: 'no-store'});
        const result = await response.json();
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
        byId('block').hidden = channel; byId('block').disabled = false;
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
byId('block').addEventListener('click', async () => {
    if (!selectedId || selectedType !== 'video') return;
    const profile = document.querySelector('input[name=profile]:checked').value;
    const targets = profile === 'both' ? ['matysek', 'filipek'] : [profile];
    byId('block').disabled = true; byId('add').disabled = true;
    message('Ukládám do TV…');
    try {
        for (const target of targets) await api('/api/block', {id: selectedId, title: byId('title').value.trim(), profile: target});
        message('✓ Video je skryté ' + (names[profile] || profile) + '. Na TV se už nezobrazí, ani když je jeho kanál povolený.', 'success');
        byId('another').hidden = false;
        loadManaged();
    } catch (error) {
        message(error.message, 'error'); byId('block').disabled = false; byId('add').disabled = false;
    }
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
    if ((type === 'video' || type === 'blocked' || type === 'channel-video') && /^[A-Za-z0-9_-]{11}$/.test(item.id)) {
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
function blockedRow(profile, item) {
    const tile = itemRow(profile, 'blocked', item);
    const remove = tile.querySelector('.remove');
    const name = item.title || item.id;
    const restore = remove.cloneNode(false); restore.textContent = '↩';
    restore.title = 'Znovu povolit'; restore.setAttribute('aria-label', 'Znovu povolit: ' + name);
    restore.addEventListener('click', async () => {
        if (!confirm('Znovu povolit „' + name + '“? Pokud je jeho kanál povolený, video se dětem zase zobrazí.')) return;
        restore.disabled = true; tile.classList.add('busy');
        try { await api('/api/remove', {profile, type: 'blocked', id: item.id}); await loadManaged(); }
        catch (error) { message(error.message, 'error'); restore.disabled = false; tile.classList.remove('busy'); }
    });
    remove.replaceWith(restore);
    return tile;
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
    const others = profiles.filter(([id]) => id !== profile);
    if (others.length) {
        const move = document.createElement('select'); move.className = 'move';
        move.title = 'Přesunout kanál do jiného profilu'; move.setAttribute('aria-label', 'Přesunout kanál ' + name);
        const placeholder = document.createElement('option'); placeholder.value = ''; placeholder.textContent = 'Přesunout k…';
        move.append(placeholder);
        for (const [id, label] of others) {
            const option = document.createElement('option'); option.value = id; option.textContent = label; move.append(option);
        }
        move.addEventListener('change', async () => {
            const target = move.value;
            if (!target) return;
            const label = others.find(([id]) => id === target)[1];
            if (!confirm('Přesunout kanál „' + name + '“ do profilu ' + label + '? V tomto profilu přestane být povolený.')) { move.value = ''; return; }
            move.disabled = true; card.classList.add('busy');
            try {
                await api('/api/channel/move', {profile, target, channel: item.id});
                message('✓ Kanál „' + name + '“ je přesunutý do profilu ' + label + '.', 'success');
                await loadManaged();
            } catch (error) { message(error.message, 'error'); move.disabled = false; move.value = ''; card.classList.remove('busy'); }
        });
        card.append(move);
    }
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
let managedData = null, selectedTab = '';
try { selectedTab = sessionStorage.getItem('profileTab') || ''; } catch (_) { }
/** Loaded pages of channel videos, kept while switching tabs: key "profile:channel". */
const channelPages = new Map();
function channelVideoTile(profile, item, blockedIds, onHidden) {
    const tile = itemRow(profile, 'channel-video', item);
    tile.draggable = false;
    const remove = tile.querySelector('.remove');
    const name = item.title || item.id;
    const hide = remove.cloneNode(false); hide.textContent = '🚫'; hide.classList.add('hide');
    hide.title = 'Skrýt toto video'; hide.setAttribute('aria-label', 'Skrýt video: ' + name);
    hide.addEventListener('click', async () => {
        if (!confirm('Skrýt „' + name + '“? Video se na TV přestane zobrazovat, i když je kanál povolený. Vrátit jde v části Skrytá videa.')) return;
        hide.disabled = true; tile.classList.add('busy');
        try { await api('/api/block', {id: item.id, title: name, profile}); blockedIds.add(item.id); onHidden(); }
        catch (error) { message(error.message, 'error'); hide.disabled = false; tile.classList.remove('busy'); }
    });
    remove.replaceWith(hide);
    return tile;
}
function channelVideosColumn(profile, channel, blockedIds) {
    const column = document.createElement('section'); column.className = 'category channel-videos';
    const header = document.createElement('div'); header.className = 'category-header';
    const heading = document.createElement('h5'); heading.textContent = '📺 ' + (channel.title || channel.id);
    const count = document.createElement('small'); heading.append(count);
    header.append(heading);
    const list = document.createElement('div'); list.className = 'profile-list category-videos';
    const more = document.createElement('button'); more.type = 'button'; more.className = 'more'; more.hidden = true;
    const key = profile + ':' + channel.id;
    const draw = () => {
        const page = channelPages.get(key);
        list.textContent = '';
        if (!page) { list.append(emptyNote('Načítám videa z kanálu…')); return; }
        const visible = page.videos.filter(video => !blockedIds.has(video.id));
        count.textContent = '(' + visible.length + (page.next ? '+' : '') + ' videí)';
        if (!visible.length) list.append(emptyNote(page.error || 'Kanál zatím nemá žádná veřejná videa.'));
        for (const video of visible) list.append(channelVideoTile(profile, video, blockedIds, draw));
        more.hidden = !page.next && !page.error;
        more.textContent = page.error ? 'Zkusit znovu' : 'Načíst další videa';
    };
    const load = async () => {
        const page = channelPages.get(key);
        more.disabled = true; more.textContent = 'Načítám…';
        try {
            const data = await api('/api/channel/videos', {profile, channel: channel.id, token: page && !page.error ? page.next : ''});
            const known = page && !page.error ? page.videos : [];
            const ids = new Set(known.map(video => video.id));
            channelPages.set(key, {videos: known.concat((data.videos || []).filter(video => !ids.has(video.id))), next: data.next || ''});
        } catch (error) {
            if (!page || page.error) channelPages.set(key, {videos: [], next: '', error: error.message});
            else message(error.message, 'error');
        } finally { more.disabled = false; draw(); }
    };
    more.addEventListener('click', load);
    column.append(header, list, more);
    draw();
    return {column, ready: channelPages.has(key) ? null : load};
}
function profileTabs(root) {
    const tabs = document.createElement('div'); tabs.className = 'tabs'; tabs.setAttribute('role', 'tablist');
    for (const [profile, name] of profiles) {
        const tab = document.createElement('button'); tab.type = 'button'; tab.className = 'tab';
        tab.setAttribute('role', 'tab'); tab.setAttribute('aria-selected', String(profile === selectedTab));
        const info = managedData[profile] || {};
        tab.textContent = name;
        const counts = document.createElement('small');
        counts.textContent = (info.videos || []).length + ' videí · ' + (info.channels || []).length + ' kanálů';
        tab.append(counts);
        tab.addEventListener('click', () => {
            selectedTab = profile;
            try { sessionStorage.setItem('profileTab', profile); } catch (_) { }
            renderManaged();
            document.querySelector('.tab[aria-selected=true]')?.focus();
        });
        tabs.append(tab);
    }
    root.append(tabs);
}
function renderManaged() {
    const root = byId('managed'); root.textContent = '';
    if (!managedData || !profiles.length) return;
    if (!profiles.some(([id]) => id === selectedTab)) selectedTab = profiles[0][0];
    profileTabs(root);
    const profile = selectedTab, name = profiles.find(([id]) => id === profile)[1];
    const data = managedData[profile] || {};
    const heading = document.createElement('h3'); heading.className = 'panel-title'; heading.textContent = name;
    if (customProfiles.has(profile)) heading.append(profileRemoveButton(profile, name));
    root.append(heading);
    const channels = data.channels || [], videos = data.videos || [], categories = data.categories || [];
    const blocked = data.blocked || [];
    root.append(subheading('Povolené kanály (' + channels.length + ')'));
    const channelList = document.createElement('div'); channelList.className = 'channel-list';
    if (!channels.length) channelList.append(emptyNote('Žádné povolené kanály.'));
    for (const item of channels) channelList.append(channelCard(profile, item));
    root.append(channelList);
    root.append(subheading('Ručně povolená videa (' + videos.length + ')'));
    root.append(categoryBoard(profile, categories, videos));
    if (channels.length) {
        root.append(subheading('Videa z povolených kanálů'));
        const board = document.createElement('div'); board.className = 'category-board';
        const blockedIds = new Set(blocked.map(item => item.id));
        const pending = [];
        for (const channel of channels) {
            const {column, ready} = channelVideosColumn(profile, channel, blockedIds);
            board.append(column);
            if (ready) pending.push(ready);
        }
        root.append(board);
        // One channel at a time: the TV answers only a few requests at once.
        (async () => { for (const load of pending) { if (selectedTab !== profile) return; await load(); } })();
    }
    if (blocked.length) {
        root.append(subheading('Skrytá videa (' + blocked.length + ')'));
        const blockedList = document.createElement('div'); blockedList.className = 'profile-list';
        for (const item of blocked) blockedList.append(blockedRow(profile, item));
        root.append(blockedList);
    }
}
async function loadManaged() {
    if (!token) return;
    byId('refresh').disabled = true;
    try {
        managedData = await api('/api/list', {});
        showProfiles(managedData.profiles);
        renderManaged();
    } catch (error) { message(error.message, 'error'); }
    finally { byId('refresh').disabled = false; }
}
byId('refresh').addEventListener('click', () => { channelPages.clear(); loadManaged(); });
if (!token) {
    byId('previewButton').disabled = true;
    message('Nejprve v rodičovské správě na TV otevři „Přidat video z mobilu“ a naskenuj QR kód.', 'error');
} else loadManaged();
