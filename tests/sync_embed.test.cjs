const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const source=()=>fs.readFileSync(path.join(__dirname,'../app/src/main/assets/sync_embed.js'),'utf8').replace('__NOVA_START_MS__','30000').replace('__NOVA_SYNC_GENERATION__','8').replace('__NOVA_RUNTIME_MS__','3600000');
function fixture({nested=false,seekable=true,initialTime=0,duration=3600}={}){
 const sent=[];const events={};let tick;
 const video={isConnected:true,srcObject:null,clientWidth:800,clientHeight:450,duration,readyState:4,
   seekable:{length:seekable?1:0,start:()=>0,end:()=>duration},currentTime:initialTime,paused:false,seeking:false,ended:false,playbackRate:1,
   pause(){this.paused=true},play(){this.paused=false;return Promise.resolve()}};
 const parent={postMessage:(m,o)=>sent.push({...m,origin:o})};const window={parent,top:nested?{}:parent,addEventListener:(n,fn)=>events[n]=fn};
 const ctx={window,parent,document:{querySelectorAll:()=>[video]}, innerWidth:1000,innerHeight:700,setInterval:fn=>(tick=fn,1),clearInterval(){},Number,Math,Promise};
 vm.runInNewContext(source(),ctx);
 return {video,sent,tick:()=>tick?.(),cmd:(cmd,time=0,origin='https://appassets.androidplatform.net',sender=parent,generation=8)=>events.message?.({origin,source:sender,data:{novaSyncCommand:cmd,generation,ms:time}})};
}
test('waits at actual group position before ready; zero is a valid seek',()=>{
 const f=fixture();f.tick();assert.equal(f.video.paused,true);assert.equal(f.video.currentTime,30);
 f.tick();assert.equal(f.sent.at(-1).ready,true);assert.equal(f.sent.at(-1).time,30);
 f.cmd('seek',0);f.tick();assert.equal(f.video.currentTime,0);assert.equal(f.sent.at(-1).time,0);
});
test('play and pause commands operate the selected real video, not another frame',()=>{
 const f=fixture();f.tick();f.tick();f.cmd('play');f.tick();assert.equal(f.video.paused,false);
 f.cmd('pause',0,'https://evil.example');f.tick();assert.equal(f.video.paused,false);
 f.cmd('pause',0,'https://appassets.androidplatform.net',{},8);f.tick();assert.equal(f.video.paused,false);
 f.cmd('pause',0,'https://appassets.androidplatform.net',undefined,7);f.tick();assert.equal(f.video.paused,false);
 f.cmd('pause');f.tick();assert.equal(f.video.paused,true);
});
test('does not claim readiness for unavailable seek or nested frame',()=>{
 const a=fixture({seekable:false});a.tick();assert.equal(a.sent.at(-1).ready,false);
 const b=fixture({nested:true});b.tick();assert.equal(b.sent.length,0);
 const c=fixture({duration:10});c.tick();assert.equal(c.sent.length,0);
});
test('reports buffering and real completion; never invents position',()=>{
 const f=fixture();f.tick();f.tick();f.cmd('play');f.tick();
 f.video.readyState=2;f.tick();assert.equal(f.sent.at(-1).ready,false);
 f.video.readyState=4;f.video.currentTime=40.5;f.tick();assert.equal(f.sent.at(-1).time,40.5);
 f.video.ended=true;f.video.paused=true;f.tick();assert.equal(f.sent.at(-1).ended,true);
});
test('two participants obey the same group seek, pause and unpause',()=>{
 const a=fixture({initialTime:2}), b=fixture({initialTime:18});
 for(const f of [a,b]){f.tick();f.tick();assert.equal(f.video.currentTime,30);f.cmd('seek',125000);f.tick();f.tick();assert.equal(f.sent.at(-1).ready,true);}
 for(const f of [a,b]){f.cmd('play');f.tick();assert.equal(f.video.paused,false);}
 a.video.currentTime=132;b.video.currentTime=130;
 for(const f of [a,b]){f.cmd('pause');f.cmd('seek',133000);f.tick();f.tick();assert.equal(f.video.paused,true);assert.equal(f.video.currentTime,133);}
});
test('duration mismatch cannot make a short unrelated video ready',()=>{
 const a=fixture({duration:120});a.tick();assert.equal(a.sent.length,0);
});
test('already selected video remains synchronized when fullscreen changes its layout size',()=>{
 const f=fixture();f.tick();f.tick();f.cmd('play');f.tick();
 const previous=f.sent.length;
 f.video.clientWidth=0;f.video.clientHeight=0;f.video.currentTime=33;
 f.tick();assert.equal(f.sent.length,previous+1);assert.equal(f.sent.at(-1).time,33);assert.equal(f.sent.at(-1).ready,true);
 f.cmd('pause');assert.equal(f.video.paused,true);
});
test('group controls overlay the video and custom fullscreen is permitted',()=>{
 const s=fs.readFileSync(path.join(__dirname,'../app/src/main/java/org/phoenicx/nova/player/WebPlaybackActivity.kt'),'utf8');
 assert.match(s,/root\.addView\(groupToolbarHost/);
 assert.doesNotMatch(s,/if \(groupMode \|\| fullscreenView != null/);
 assert.match(s,/override fun dispatchTouchEvent\(event: MotionEvent\)/);
 assert.match(s,/groupToolbarHost\?\.bringToFront\(\)/);
 assert.match(s,/if \(!groupTouchActive\) toolbar\.postDelayed\(hideToolbar, CONTROLS_IDLE_MS\)/);
 assert.match(s,/groupToolbarHost\?\.visibility = View\.GONE/);
});

test('subtitle panel is anchored to the player and keeps controls scrollable without modal dim',()=>{
 const s=fs.readFileSync(path.join(__dirname,'../app/src/main/java/org/phoenicx/nova/player/VidoraCaptions.kt'),'utf8');
 assert.match(s,/PopupWindow\(shell,/);
 assert.match(s,/showAtLocation\(root,Gravity.TOP or Gravity.END/);
 assert.match(s,/ScrollView\(activity\)/);
 assert.match(s,/setOnDismissListener\{panel=null;refresh=null\}/);
 assert.match(s,/isOutsideTouchable=true/);
 assert.doesNotMatch(s,/AlertDialog\.Builder/);
});
