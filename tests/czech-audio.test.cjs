const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync('app/src/main/assets/czech-audio.js', 'utf8');
function setup(ids, path = '/embed/x') {
  const tracks = ids.map(id => ({getLanguageInfo: () => ({id})})), set = [];
  let current = tracks[0], tick, onState, state = 1, video = 'first', works = true;
  const player = {
    getAvailableAudioTracks: () => tracks, getAudioTrack: () => current, getPlayerState: () => state,
    getVideoData: () => ({video_id: video}), addEventListener: (_, fn) => onState = fn,
    setAudioTrack: t => { set.push(t.getLanguageInfo().id); if (works) current = t; }
  };
  vm.runInNewContext(script, {location: {pathname: path}, document: {getElementById: () => player}, setInterval: fn => tick = fn});
  return {set, tick: () => tick && tick(), state: v => state = v, broken: () => works = false,
    pick: i => current = tracks[i], load: v => { video = v; current = tracks[0]; onState(-1); }};
}
{
  const t = setup(['es.4', 'cs.3', 'en-US.3']);
  t.state(-1); t.tick(); assert.deepEqual(t.set, [], 'waits until the video starts');
  t.state(3); t.tick(); t.tick(); assert.deepEqual(t.set, ['cs.3'], 'switches once');
  t.pick(2); t.tick(); assert.equal(t.set.length, 1, 'a track chosen by hand stays');
  t.load('second'); t.tick(); assert.equal(t.set.length, 2, 'the next video is switched too');
  t.tick(); t.load('second'); t.tick(); assert.equal(t.set.length, 3, 'and the same one loaded again');
}
for (const ids of [['cs.4', 'en.3'], ['es.4', 'en.3'], ['es.4', 'cs.2'], ['es.4', 'csb.3'], []]) {
  const t = setup(ids); t.tick(); t.tick(); assert.deepEqual(t.set, [], 'left alone: ' + ids);
}
{ const t = setup(['es.4', 'cs.3']); t.broken(); for (let i = 0; i < 50; i++) t.tick(); assert.equal(t.set.length, 10, 'gives up'); }
{ const t = setup(['es.4', 'cs.3'], '/watch'); t.tick(); assert.deepEqual(t.set, [], 'only in the embedded player'); }
console.log('Czech audio tests passed.');
