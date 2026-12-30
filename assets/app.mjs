import {segmentText,progress,seekTo} from './model.mjs';
const $=id=>document.getElementById(id);
const native=globalThis.NativeReader;
const imported=new Map();
let docs=[],selected=null,segments=[],filter='all',mode='url',worker,context,session=null,seq=0;
try{docs=JSON.parse(native?native.load():localStorage.getItem('reader.library')||'[]');if(!Array.isArray(docs))docs=[];}catch{}
const make=(tag,cls,text)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(text!==undefined)e.textContent=text;return e};
const persist=()=>{try{if(native){if(!native.save(JSON.stringify(docs)))throw Error('Storage limit reached.')}else localStorage.setItem('reader.library',JSON.stringify(docs));return true;}catch(error){$('player-status').textContent='Could not save library: '+error.message;return false;}};
const id=()=>crypto.randomUUID?.()||String(Date.now())+Math.random();
const currentProgress=d=>progress(d,segmentText(d.text));
const pct=n=>Math.round(n*100)+'%';
const source=d=>{try{return new URL(d.url).hostname}catch{return 'Pasted text'}};
function render(){
 $('count').textContent=docs.length+' '+(docs.length===1?'article':'articles');
 $('list').replaceChildren();const visible=docs.filter(d=>filter==='all'||(filter==='complete'?d.complete:!d.complete));
 $('empty').hidden=docs.length>0;
 if(docs.length&&!visible.length)$('list').append(make('p','hint','No articles in this view.'));
 for(const d of visible){
  const n=currentProgress(d),card=make('button','card');card.type='button';
  card.append(make('h3','',d.title),make('p','',source(d)));
  const bar=make('div','bar'),fill=make('span');fill.style.width=pct(n);bar.append(fill);
  const meta=make('div','card-meta');meta.append(make('span','',d.complete?'Completed':n?'In progress':'Unread'),make('span','',pct(n)));card.append(bar,meta);
  card.onclick=()=>openDoc(d);$('list').append(card);
 }
}
function addDoc(data){
 const duplicate=data.url&&docs.find(x=>x.url===data.url);
 if(duplicate){openDoc(duplicate);return}
 const d={id:id(),title:data.title||data.text.trim().slice(0,70),text:data.text.trim(),url:data.url||'',lang:data.lang||'',index:0,fraction:0,complete:false};
 if(!d.text)throw Error('Enter some text.');
 docs.unshift(d);if(!persist()){docs.shift();throw Error('Not enough local storage.')}
 openDoc(d);
}
function displayMode(value){
 mode=value;$('url').disabled=mode!=='url';$('url-fields').hidden=mode!=='url';$('text-fields').hidden=mode!=='text';$('url-tab').classList.toggle('selected',mode==='url');$('text-tab').classList.toggle('selected',mode==='text');$('save').textContent=mode==='url'?'Import article':'Save text';$('import-status').textContent='';
}
function showAdd(value='url',text=''){
 displayMode(value);$('add-dialog').showModal();if(value==='url')$('url').value=text;else $('paste').value=text;
}
$('add').onclick=$('empty-add').onclick=()=>showAdd();
$('close').onclick=()=>{$('add-dialog').close()};
$('url-tab').onclick=()=>displayMode('url');$('text-tab').onclick=()=>displayMode('text');
$('about').onclick=()=>$('about-dialog').showModal();$('about-close').onclick=()=>$('about-dialog').close();
$('import-form').onsubmit=event=>{
 event.preventDefault();try{
  if(mode==='text'){
   const t=$('paste').value.trim();if(t.length>750000)throw Error('Text is too long.');if(!t)throw Error('Paste some text first.');
   addDoc({text:t,title:$('title').value.trim(),url:'',lang:''});$('add-dialog').close();$('paste').value=$('title').value='';
  }else{
   const url=$('url').value.trim();if(!url.startsWith('https://'))throw Error('Enter an HTTPS URL.');
   if(!native)throw Error('URL import is only available in the Android app.');
   const token=id();imported.set(token,true);$('save').disabled=true;$('import-status').textContent='Extracting article…';native.importUrl(token,url);
  }
 }catch(e){$('import-status').textContent=e.message}
};
window.importResult=(token,data,error)=>{
 if(!imported.delete(token))return;$('save').disabled=false;
 if(error){$('import-status').textContent=error;return}
 try{addDoc(data);$('add-dialog').close();$('url').value='';$('import-status').textContent='';}catch(e){$('import-status').textContent=e.message;}
};
window.receiveShared=t=>{showAdd(/^https:\/\/\S+$/.test(t.trim())?'url':'text',t)};
document.querySelectorAll('[data-filter]').forEach(b=>b.onclick=()=>{filter=b.dataset.filter;document.querySelectorAll('[data-filter]').forEach(a=>a.classList.toggle('selected',a===b));render()});
function refreshReader(scroll=false){
 if(!selected)return;
 const n=progress(selected,segments);
 $('seek').value=Math.round(n*1000);$('progress-label').textContent=selected.complete?'Completed':pct(n)+' listened';
 $('progress-pct').textContent=pct(n);$('segment-label').textContent='Sentence '+Math.min(segments.length,selected.index+1)+' of '+segments.length;
 $('mark').textContent=selected.complete?'Mark unread':'Mark complete';
 $('text-view').querySelector('.current')?.classList.remove('current');
 const span=$('text-view').querySelector('[data-index="'+selected.index+'"]');if(span&&!selected.complete){span.classList.add('current');if(scroll)span.scrollIntoView({block:'nearest',behavior:'smooth'})}
 $('play').textContent=session?.paused?'▶ Resume':session?'Ⅱ Pause':selected.complete?'▶ Replay':n?'▶ Resume':'▶ Listen';
}
function openDoc(d){
 stop(true);selected=d;segments=segmentText(d.text);d.index=Math.min(d.index||0,segments.length);$('reader-title').textContent=d.title;$('reader-source').textContent=source(d);
 $('lang-warning').hidden=!d.lang||d.lang.toLowerCase().startsWith('en');
 $('lang-warning').textContent='Detected language: '+d.lang+'. Mesmer uses an English voice; pronunciation of other languages is not supported.';
 $('text-view').replaceChildren();let p;
 segments.forEach((s,i)=>{if(s.paragraph||!p){p=make('p');$('text-view').append(p)}else p.append(' ');const span=make('span','',s.text);span.dataset.index=i;span.onclick=()=>jump(i,0);p.append(span)});
 $('library-view').hidden=true;$('reader-view').hidden=false;$('player-status').textContent='Ready to listen.';refreshReader();window.scrollTo(0,0);
}
function library(){stop(true);selected=null;$('reader-view').hidden=true;$('library-view').hidden=false;render();window.scrollTo(0,0)}
$('back').onclick=library;window.nativeBack=()=>{if($('add-dialog').open)$('add-dialog').close();else if($('about-dialog').open)$('about-dialog').close();else if(selected)library()};
function savePosition(){
 const s=session;
 if(s?.source&&s.activeDuration){const elapsed=Math.max(0,context.currentTime-s.startedAt);selected.fraction=Math.min(.999,(s.startOffset+elapsed)/s.activeDuration);}
 if(selected)persist();
}
window.persistPosition=savePosition;
document.addEventListener('visibilitychange',()=>{if(document.hidden)savePosition()});
function stop(save){
 if(save)savePosition();const s=session;session=null;seq++;$('play').disabled=false;
 if(s){s.source&&(s.source.onended=null);try{s.source?.stop()}catch{}clearInterval(s.timer)}
 worker?.terminate();worker=undefined;native?.keepAwake(false);
}
function jump(index,fraction){
 if(!selected||!segments.length)return;
 const playing=!!session&&!session.paused;stop(false);selected.complete=false;selected.index=Math.max(0,Math.min(segments.length-1,index));selected.fraction=fraction;persist();refreshReader(true);$('player-status').textContent='Position saved.';if(playing)start();
}
$('seek').oninput=()=>{$('progress-pct').textContent=pct($('seek').value/1000)};
$('seek').onchange=()=>{if(selected){const pos=seekTo(segments,$('seek').value/1000);jump(pos.index,pos.fraction)}};
$('prev').onclick=()=>jump((selected?.index||0)-1,0);$('next').onclick=()=>jump((selected?.index||0)+1,0);
$('mark').onclick=()=>{if(!selected)return;stop(false);selected.complete=!selected.complete;selected.index=selected.complete?segments.length:0;selected.fraction=0;persist();refreshReader();$('player-status').textContent=selected.complete?'Marked complete.':'Marked unread.'};
$('delete').onclick=()=>{if(selected&&confirm('Remove this article from the library?')){stop(false);docs=docs.filter(d=>d!==selected);selected=null;persist();library()}};
function ensureWorker(){
 if(!worker){worker=new Worker(new URL('./tts-worker.mjs',import.meta.url),{type:'module'});worker.onmessage=receive;worker.onerror=e=>fail(e.message||'Audio engine failed.');}
}
function fail(error){stop(true);$('player-status').textContent='Playback failed: '+error;refreshReader()}
function request(s,index){if(index>=segments.length||s.requested.has(index))return;s.requested.add(index);worker.postMessage({id:s.id,index,text:segments[index].text})}
function receive({data}){
 const s=session;if(!s||data.id!==s.id)return;
 if(data.error){fail(data.error);return}
 try{if(data.pcm.length===0)throw Error('Empty synthesized audio.');const buffer=context.createBuffer(1,data.pcm.length,data.sampleRate);buffer.copyToChannel(data.pcm,0);s.buffers.set(data.index,buffer);if(!s.paused&&!s.source)playCurrent(s)}catch(e){fail(e.message)}
}
function playCurrent(s){
 if(session!==s||s.paused||s.source)return;
 const buffer=s.buffers.get(selected.index);if(!buffer){$('player-status').textContent='Preparing audio…';request(s,selected.index);return}
 s.buffers.delete(selected.index);const source=context.createBufferSource();source.buffer=buffer;source.connect(context.destination);
 s.source=source;s.activeDuration=buffer.duration;s.startOffset=Math.min(buffer.duration*.999,buffer.duration*(selected.fraction||0));s.startedAt=context.currentTime+0.03;
 source.onended=()=>{
  source.disconnect();if(session!==s)return;s.source=null;s.activeDuration=0;selected.index++;selected.fraction=0;
  if(selected.index>=segments.length){selected.complete=true;persist();stop(false);refreshReader();$('player-status').textContent='Article completed.';return}
  persist();refreshReader();playCurrent(s);
 };
 source.start(s.startedAt,s.startOffset);$('player-status').textContent='Playing offline';
 request(s,selected.index+1);
}
async function start(){
 if(!selected||!segments.length)return;
 if(selected.complete||selected.index>=segments.length){selected.complete=false;selected.index=0;selected.fraction=0;persist()}
 try{
  const attempt=++seq;
  $('play').disabled=true;$('player-status').textContent='Starting audio…';
  context??=new AudioContext();
  let deadline;
  try {await Promise.race([context.resume(),new Promise((_,reject)=>{deadline=setTimeout(()=>reject(Error('Audio output did not start. Tap Listen to retry.')),10000)})]);}
  finally {clearTimeout(deadline)}
  if(attempt!==seq)return;
  $('play').disabled=false;
  const s={id:attempt,buffers:new Map(),requested:new Set(),paused:false,source:null,timer:null};
  session=s;native?.keepAwake(true);ensureWorker();s.timer=setInterval(()=>{if(session===s&&!s.paused){savePosition();refreshReader()}},1000);
  refreshReader();$('player-status').textContent='Loading offline voice…';request(s,selected.index);
 }catch(e){try{await context?.close()}catch{}context=undefined;fail(e.message)}
}
$('play').onclick=async()=>{
 if(!selected)return;
 if(!session){await start();return}
 const s=session;
 try{
  if(s.paused){await context.resume();s.paused=false;native?.keepAwake(true);playCurrent(s);$('player-status').textContent='Playing offline'}
  else{await context.suspend();savePosition();s.paused=true;native?.keepAwake(false);$('player-status').textContent='Paused'}
  refreshReader();
 }catch(e){fail(e.message)}
};
render();
