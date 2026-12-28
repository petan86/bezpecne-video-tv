// Runs inside the embedded YouTube player (see MainActivity.preferCzechAudio). The embed always starts
// with the original sound and its public API cannot change it, so a video that also has a Czech track
// is switched here. These are YouTube's internal functions: if they ever change, nothing happens and
// the video plays in the original language.
(function() {
    if (location.pathname.indexOf('/embed') !== 0) return;
    var MAX_TRIES = 10, listening = false, doneFor = null, triedFor = null, tries = 0;

    function trackId(track) {
        var info = track && track.getLanguageInfo && track.getLanguageInfo();
        return info && info.id ? String(info.id) : '';
    }

    // "cs.4" original, "cs.3" dubbed, "cs.2" description for the blind (only plays if chosen by hand).
    function isCzech(track) { return /^cs(-[A-Za-z]+)?(\.|$)/.test(trackId(track)) && !/\.2$/.test(trackId(track)); }

    function check() {
        try {
            var player = document.getElementById('movie_player');
            if (!player || !player.getAvailableAudioTracks || !player.setAudioTrack || !player.getAudioTrack) return;
            if (!listening) {
                listening = true;
                // -1: a video was loaded (again) and starts with the original sound.
                player.addEventListener('onStateChange', function(state) { if (state === -1) { doneFor = null; triedFor = null; } });
            }
            var data = player.getVideoData(), id = data && data.video_id;
            if (!id || id === doneFor) return;
            var state = player.getPlayerState();
            if (state !== 1 && state !== 2 && state !== 3) return;
            var tracks = player.getAvailableAudioTracks() || [];
            if (!tracks.length) return;
            if (triedFor !== id) { triedFor = id; tries = 0; }
            var czech = tracks.filter(isCzech)[0];
            // Once it plays in Czech (or cannot), leave it alone: someone may pick another track by hand.
            if (!czech || isCzech(player.getAudioTrack()) || tries >= MAX_TRIES) { doneFor = id; return; }
            tries++;
            player.setAudioTrack(czech);
        } catch (ignored) { }
    }
    setInterval(check, 500);
})();
