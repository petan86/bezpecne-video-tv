const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const html = fs.readFileSync('app/src/main/assets/phone.html', 'utf8');
const script = fs.readFileSync('app/src/main/assets/phone.js', 'utf8');
function setup(hasToken = true, direct = false, list = null) {
    const nodes = new Map([...html.matchAll(/id="([^"]+)"/g)].map(match => [match[1], {
        value: '', hidden: true, disabled: false, events: {},
        addEventListener(event, fn) { this.events[event] = fn; }, append(...children) { this.children = (this.children || []).concat(children); },
        scrollIntoView() {}, focus() {}
    }]));
    const selectedProfile = {value: 'filipek'}, requests = [], stored = new Map(), kept = new Map();
    let fail = false;
    const context = vm.createContext({document: {getElementById: id => nodes.get(id), querySelector: () => selectedProfile,
        createElement: () => ({events: {}, addEventListener(event, fn) { this.events[event] = fn; }, append(...children) { this.children = children; }})},
        location: {hash: hasToken ? '#' + 'a'.repeat(32) : ''}, history: {replaceState() {}},
        sessionStorage: {setItem: (k, v) => stored.set(k, v), getItem: k => stored.get(k), removeItem: k => stored.delete(k)},
        localStorage: {setItem: (k, v) => kept.set(k, v), getItem: k => kept.get(k), removeItem: k => kept.delete(k)},
        setTimeout, clearTimeout, AbortController, TypeError, Set, confirm: () => true,
        fetch: async (path, options) => {
            requests.push({path, ...options});
            if (fail) throw new TypeError('network');
            if (path === '/api/pair') return {ok: true, status: 200, json: async () => ({token: 'c'.repeat(32)})};
            return {ok: true, json: async () => path.endsWith('preview')
                ? (JSON.parse(options.body).url.includes('/channel/')
                    ? {type: 'channel', id: 'UCzkzjvNIraULEHRBseee5cQ', title: 'Test channel'}
                    : {id: '16LuvR2CARA', title: 'Test title', author: '<script>not executed</script>'})
                : path.endsWith('list') ? (list || {matysek: {videos: [], channels: []}, filipek: {videos: [], channels: []}}) : {ok: true}};
        }
    });
    vm.runInContext(direct ? script.replaceAll('__LAN_SESSION_TOKEN__', 'b'.repeat(32)) : script, context);
    return {nodes, requests, fail: () => fail = true, context, kept};
}
(async () => {
    const t = setup();
    t.nodes.get('url').value = 'https://youtu.be/16LuvR2CARA';
    await t.nodes.get('lookup').events.submit({preventDefault() {}});
    assert.equal(t.nodes.get('preview').hidden, false);
    assert.equal(t.nodes.get('title').value, 'Test title');
    assert.equal(t.nodes.get('author').textContent, '<script>not executed</script>');
    const previewRequest = t.requests.find(request => request.path.endsWith('/preview'));
    assert.equal(previewRequest.headers.Authorization, 'Bearer ' + 'a'.repeat(32));
    await t.nodes.get('add').events.click();
    const addRequest = t.requests.find(request => request.path.endsWith('/add'));
    assert.equal(JSON.parse(addRequest.body).profile, 'filipek');
    assert.match(t.nodes.get('status').textContent, /Filípkovi/);
    t.nodes.get('another').events.click();
    assert.equal(t.nodes.get('url').value, '');
    assert.equal(t.nodes.get('preview').hidden, true);
    await t.nodes.get('add').events.click();
    assert.equal(t.requests.filter(request => request.path.endsWith('/add')).length, 1, 'reset must not submit previous video');
    const channel = setup();
    channel.nodes.get('url').value = 'https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ';
    await channel.nodes.get('lookup').events.submit({preventDefault() {}});
    assert.equal(channel.nodes.get('preview').hidden, false);
    assert.equal(channel.nodes.get('thumbnail').hidden, true);
    assert.equal(channel.nodes.get('title').value, 'Test channel');
    assert.match(channel.nodes.get('author').textContent, /Celý kanál/);
    await channel.nodes.get('add').events.click();
    const channelAdd = JSON.parse(channel.requests.find(r => r.path.endsWith('/add')).body);
    assert.equal(channelAdd.type, 'channel'); assert.equal(channelAdd.id, 'UCzkzjvNIraULEHRBseee5cQ');
    assert.match(channel.nodes.get('status').textContent, /Celý kanál je povolený Filípkovi/);
    const missing = setup(false);
    assert.equal(missing.nodes.get('previewButton').disabled, true);
    const direct = setup(false, true);
    direct.nodes.get('url').value = 'https://youtu.be/16LuvR2CARA';
    await direct.nodes.get('lookup').events.submit({preventDefault() {}});
    await direct.nodes.get('add').events.click();
    assert.equal(direct.requests.find(r => r.path.endsWith('/add')).headers.Authorization, 'Bearer ' + 'b'.repeat(32));
    const offline = setup(); offline.fail();
    await offline.nodes.get('lookup').events.submit({preventDefault() {}});
    assert.match(offline.nodes.get('status').textContent, /TV neodpovídá/);
    assert.equal(offline.nodes.get('previewButton').disabled, false);
    const custom = setup(true, false, {profiles: [{id: 'matysek', name: 'Matýsek', emoji: '🦊'},
        {id: 'p0a1b2c3d4e5f', name: 'Anička', emoji: '🦄', custom: true}], matysek: {}, p0a1b2c3d4e5f: {}});
    await new Promise(resolve => setTimeout(resolve, 0));
    const headings = (custom.nodes.get('managed').children || []).filter(node => node.textContent && node.textContent.includes(' '));
    const buttons = headings.flatMap(node => node.children || []).filter(node => node.textContent === 'Smazat profil');
    assert.equal(buttons.length, 1, 'only the profile created on the TV can be deleted');
    await buttons[0].events.click();
    const removal = custom.requests.find(request => request.path === '/api/profile/remove');
    assert.equal(JSON.parse(removal.body).profile, 'p0a1b2c3d4e5f');
    const pairing = setup(false);
    assert.equal(pairing.nodes.get('pairing').hidden, false, 'without a session the page asks for the TV code');
    assert.equal(pairing.nodes.get('previewButton').disabled, true);
    pairing.nodes.get('pairCode').value = '123 456';
    await pairing.nodes.get('pairing').events.submit({preventDefault() {}});
    assert.equal(JSON.parse(pairing.requests.find(r => r.path === '/api/pair').body).code, '123456');
    assert.equal(pairing.kept.get('pairCode'), '123456', 'the code is remembered for the next visit');
    assert.equal(pairing.nodes.get('previewButton').disabled, false);
    pairing.nodes.get('url').value = 'https://youtu.be/16LuvR2CARA';
    await pairing.nodes.get('lookup').events.submit({preventDefault() {}});
    assert.equal(pairing.requests.find(r => r.path.endsWith('/preview')).headers.Authorization, 'Bearer ' + 'c'.repeat(32));
    console.log('Phone UI tests passed: pairing, profile removal, preview, channel link, explicit profile, authorization, reset, missing session, network error.');
})().catch(error => { console.error(error); process.exitCode = 1; });
