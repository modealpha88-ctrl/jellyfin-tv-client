(() => {
  // A direct provider document only, never a nested or unrelated frame.
  if (window.parent === window || window.parent !== window.top) return;
  const host = 'https://appassets.androidplatform.net';
  const generation = __NOVA_SYNC_GENERATION__;
  const runtimeMs = __NOVA_RUNTIME_MS__;
  let wanted = false, pendingMs = __NOVA_START_MS__;
  let video = null, lastPlayAttempt = 0, playInFlight = false, lastMeasuredMs = pendingMs;
  const validTime = t => Number.isFinite(t) && t >= 0 && t <= 172800;
  function eligible(v, requireVisible = true) {
    return v.isConnected && !v.srcObject && Number.isFinite(v.duration) &&
      v.duration >= 60 && v.duration <= 172800 &&
      (runtimeMs < 600000 || Math.abs(v.duration*1000-runtimeMs) <= Math.max(180000,runtimeMs*.12)) &&
      (!requireVisible || (v.clientWidth >= innerWidth * .45 && v.clientHeight >= innerHeight * .25));
  }
  function select() {
    // Fullscreen custom views may temporarily have zero layout dimensions.
    // Keep the same, still connected and duration-validated video.
    if (video && eligible(video,false)) return video;
    if (video) { pendingMs=lastMeasuredMs; video=null; }
    const candidates = Array.from(document.querySelectorAll('video')).filter(v => eligible(v,true))
      .sort((a,b) => b.clientWidth*b.clientHeight-a.clientWidth*a.clientHeight);
    // Don't guess between two equally prominent videos.
    if (candidates.length > 1 && candidates[1].clientWidth*candidates[1].clientHeight >
        candidates[0].clientWidth*candidates[0].clientHeight*.8) return null;
    video = candidates[0] || null;
    return video;
  }
  function canSeek(v, t) {
    for (let i=0;i<v.seekable.length;i++) {
      if (t >= v.seekable.start(i) - .15 && t <= v.seekable.end(i) + .15) return true;
    }
    return false;
  }
  function sample() {
    const v = select();
    if (!v || !validTime(v.currentTime)) return;
    // Only standard HTMLMediaElement transport; never inspect media URLs, tokens or keys.
    if (v.playbackRate !== 1) v.playbackRate=1;
    if (!wanted && !v.paused) v.pause();
    if (pendingMs !== null && !v.seeking) {
      const target = pendingMs/1000;
      if (Math.abs(v.currentTime-target) <= .5 && canSeek(v,target)) {
        pendingMs=null;
      } else if (target < v.duration && canSeek(v,target)) {
        try { v.currentTime=target; } catch (_) {}
      }
    }
    const ready = pendingMs===null && !v.seeking && !v.ended &&
      v.readyState>=3 && v.seekable.length>0 && canSeek(v,v.currentTime);
    if (wanted && ready && v.paused && !playInFlight && Date.now()-lastPlayAttempt>1500) {
      lastPlayAttempt=Date.now();playInFlight=true;
      try {
        Promise.resolve(v.play()).catch(()=>{}).finally(()=>{playInFlight=false});
      } catch (_) { playInFlight=false; }
    }
    lastMeasuredMs = v.currentTime * 1000;
    parent.postMessage({novaSync:true,syncGeneration:generation,time:v.currentTime,duration:v.duration,
      ready:ready && (!wanted || !v.paused),paused:v.paused,ended:v.ended,seeking:v.seeking}, host);
  }
  window.addEventListener('message',e=>{
    if (e.source!==parent || e.origin!==host || !e.data || e.data.generation!==generation) return;
    switch(e.data.novaSyncCommand) {
      case 'pause':wanted=false;break;
      case 'play':wanted=true;lastPlayAttempt=0;break;
      case 'seek':
        if(!Number.isFinite(e.data.ms)||e.data.ms<0||e.data.ms>172800000)return;
        pendingMs=e.data.ms;break;
      default:return;
    }
    sample();
  });
  setInterval(sample,500);
})();
