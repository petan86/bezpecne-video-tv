var player, ready = false, wanted = null, startAt = 0, session = 0;
var loadedSession = -1, played = false, finished = false, suspended = false;
var bufferingSince = 0, recoveryCount = 0;
// Only the allowed video may play: a tap on a suggestion, card or end screen inside the YouTube
// player switches it to another video, which is sent straight back to the allowed one.
var lastGoodPosition = 0, foreignBlocks = 0, MAX_FOREIGN_BLOCKS = 5;
// Smooth start: the first frames of a freshly loaded video are held (muted, paused) until a few
// seconds are buffered ahead, so playback does not stutter while the stream warms up.
var PRIME_AHEAD_SECONDS = 5, PRIME_MAX_WAIT_MS = 4000, PRIME_POLL_MS = 250;
var primed = true, priming = false, primeStart = 0;

function showWaiting(visible) {
    if (typeof document === 'undefined') return;
    var element = document.getElementById('wait');
    if (element) element.style.display = visible ? 'flex' : 'none';
}

function startLoad(seconds) {
    primed = false;
    priming = false;
    showWaiting(true);
    player.mute();
    player.loadVideoById({videoId: wanted, startSeconds: seconds});
}

function loadWanted() {
    if (!ready || !wanted || suspended || loadedSession === session) return;
    loadedSession = session;
    played = false;
    finished = false;
    bufferingSince = 0;
    recoveryCount = 0;
    lastGoodPosition = startAt;
    foreignBlocks = 0;
    startLoad(startAt);
}

function bufferedAhead() {
    var fraction = player.getVideoLoadedFraction(), duration = player.getDuration(),
        position = player.getCurrentTime();
    if (!isFinite(fraction) || !isFinite(duration) || duration <= 0 || !isFinite(position)) return 0;
    if (fraction >= 0.999) return Infinity;
    return fraction * duration - position;
}

function finishPriming(play) {
    if (!priming) return;
    priming = false;
    showWaiting(false);
    player.unMute();
    if (play && !suspended) player.playVideo();
}

function checkPriming(now) {
    if (!priming) return false;
    if (suspended) { finishPriming(false); return true; }
    if (bufferedAhead() >= PRIME_AHEAD_SECONDS || now - primeStart >= PRIME_MAX_WAIT_MS) {
        finishPriming(true);
        return true;
    }
    setTimeout(function() { checkPriming(Date.now()); }, PRIME_POLL_MS);
    return false;
}

function selectVideo(id, seconds, generation) {
    wanted = id;
    startAt = Math.max(0, Number(seconds) || 0);
    session = generation;
    suspended = false;
    if (!id) { if (ready) { finishPriming(false); player.stopVideo(); } return; }
    loadWanted();
}

function playbackSnapshot(pause) {
    if (pause) suspended = true;
    if (!ready) return null;
    recoverStalledPlayback(Date.now());
    var data = player.getVideoData(), result = null;
    if (played && data && data.video_id === wanted && !data.isLive) {
        var position = player.getCurrentTime(), duration = player.getDuration();
        if (isFinite(position) && isFinite(duration) && duration > 0) {
            lastGoodPosition = position;
            result = {id: wanted, session: session, position: position, duration: duration, ended: finished};
        }
    }
    if (pause) { finishPriming(false); player.pauseVideo(); }
    return result;
}

// Android TV WebView can occasionally remain in BUFFERING even after the
// connection has recovered. Retry once from the last known position instead
// of leaving the child on a permanently spinning player.
function recoverStalledPlayback(now) {
    if (!ready || suspended || !wanted || !bufferingSince || recoveryCount >= 1
            || now - bufferingSince < 15000) return false;
    var data = player.getVideoData(), position = player.getCurrentTime();
    if (!data || data.video_id !== wanted || !isFinite(position)) return false;
    recoveryCount++;
    bufferingSince = 0;
    startLoad(Math.max(0, position - 2));
    return true;
}

function resumeTracking() { suspended = false; }

// Remote control: the app forwards D-pad keys here, the YouTube player itself is never covered.
function togglePlayback() {
    if (!ready) return;
    if (priming) { finishPriming(true); return; }
    if (player.getPlayerState() === 1) player.pauseVideo(); else player.playVideo();
}

function seekBy(seconds) {
    if (!ready) return;
    var position = player.getCurrentTime(), duration = player.getDuration();
    if (!isFinite(position)) return;
    var target = Math.max(0, position + seconds);
    if (isFinite(duration) && duration > 0) target = Math.min(target, Math.max(0, duration - 1));
    player.seekTo(target, true);
}

/** Another video got into the player: go back to the allowed one (or stop it after the end). */
function blockForeignVideo() {
    foreignBlocks++;
    if (foreignBlocks > MAX_FOREIGN_BLOCKS) {
        // Something keeps switching the video: stop and let the app close the player.
        finishPriming(false);
        player.stopVideo();
        notifyApp('error', 0);
        return;
    }
    if (finished) {
        // The end screen was tapped: show the allowed video again, but do not play it.
        finishPriming(false);
        player.cueVideoById({videoId: wanted, startSeconds: 0});
        return;
    }
    startLoad(lastGoodPosition);
}

function notifyApp(method, value) {
    if (typeof BVPlayer !== 'undefined' && typeof BVPlayer[method] === 'function') BVPlayer[method](session, value === undefined ? 0 : value);
}

function onYouTubeIframeAPIReady() {
    player = new YT.Player('player', {
        width: '100%', height: '100%',
        // Režim se zvýšenou ochranou soukromí (aplikace pro děti).
        host: 'https://www.youtube-nocookie.com',
        playerVars: {playsinline: 1, rel: 0, hl: 'cs', cc_load_policy: 0, iv_load_policy: 3,
            origin: 'https://cz.petr.bezpecnevideo.app'},
        events: {
            onReady: function() { ready = true; loadWanted(); },
            onError: function(event) { if (wanted) { finishPriming(false); notifyApp('error', event.data); } },
            onStateChange: function(event) {
                if (event.data === 1 && suspended) { player.pauseVideo(); return; }
                var data = player.getVideoData();
                if (data && wanted && data.video_id && data.video_id !== wanted && !suspended
                        && (event.data === 1 || event.data === 3 || event.data === -1)) {
                    blockForeignVideo();
                    return;
                }
                if (!data || data.video_id !== wanted) return;
                if (event.data === 1) { played = true; finished = false; }
                if (event.data === 1) bufferingSince = 0;
                if (event.data === 3 && !bufferingSince) bufferingSince = Date.now();
                if (event.data === 0 && played) { finished = true; notifyApp('ended'); }
                if (event.data === 1 && !primed) {
                    // First frame of a fresh load: hold it until enough is buffered ahead.
                    primed = true;
                    priming = true;
                    primeStart = Date.now();
                    player.pauseVideo();
                    checkPriming(primeStart);
                }
            }
        }
    });
}
