import {segmentText,legacySegmentText,progress,seekTo,estimateListeningSeconds,formatListeningTime} from './model.mjs';
import {attachAudioExport} from './audio-export.mjs';
import {createSpeechWorker} from './worker-host.mjs';
import {attachBookImport} from './book-import-ui.mjs';
import {LANGUAGES,NANO_VOICES,VOICES,voiceLang,voiceLabel,documentLang,resolvedVoice} from './voices.mjs';
const $=id=>document.getElementById(id);
const native=globalThis.NativeReader;
const imported=new Map();
let docs=[],selected=null,segments=[],filter='all',mode='url',worker,context,session=null,seq=0;
try{docs=JSON.parse(native?native.load():localStorage.getItem('reader.library')||'[]');if(!Array.isArray(docs))docs=[];}catch{}
const make=(tag,cls,text)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(text!==undefined)e.textContent=text;return e};
const persist=()=>{try{if(selected&&segments.length)selected.progressEstimate=progress(selected,segments);if(native){if(!native.save(JSON.stringify(docs)))throw Error('Storage limit reached.')}else localStorage.setItem('reader.library',JSON.stringify(docs));return true;}catch(error){$('player-status').textContent='Could not save library: '+error.message;return false;}};
const id=()=>crypto.randomUUID?.()||String(Date.now())+Math.random();
const currentProgress=d=>d.complete?1:Number.isFinite(d.progressEstimate)?Math.max(0,Math.min(1,d.progressEstimate)):d.index||d.fraction?progress(d,d.segmentationVersion===2?segmentText(d.text,documentLang(d)):legacySegmentText(d.text)):0;
const pct=n=>Math.round(n*100)+'%';
const durationCache=new WeakMap();
function durationFor(d){
 if(!durationCache.has(d))durationCache.set(d,estimateListeningSeconds(d.text,documentLang(d)));
 return durationCache.get(d);
}
function showListeningTime(n){
 const total=durationFor(selected);
 $('listening-time').textContent='Est. '+formatListeningTime(total*n)+' / '+formatListeningTime(total);
}
const source=d=>{if(d.fileType)return d.fileType+' book';try{return new URL(d.url).hostname}catch{return 'Pasted text'}};
let actionDoc=null;
const actionDialog=$('article-actions-dialog');
function showArticleOptions(d,confirmDelete=false){
 if(actionDialog.open)return;
 actionDoc=d;$('article-actions-title').textContent=d.title;
 $('article-delete-error').hidden=true;$('article-delete-error').textContent='';
 $('article-actions-heading').textContent=confirmDelete?'Delete article?':'Article options';
 $('article-actions-menu').hidden=confirmDelete;$('article-delete-confirm').hidden=!confirmDelete;
 actionDialog.showModal();
 (confirmDelete?$('article-confirm-cancel'):$('article-action-delete')).focus();
}
function requestArticleDelete(){
 if(!actionDoc)return;
 $('article-actions-heading').textContent='Delete article?';$('article-actions-menu').hidden=true;$('article-delete-confirm').hidden=false;
 $('article-confirm-cancel').focus();
}
$('article-action-delete').onclick=requestArticleDelete;
$('article-actions-cancel').onclick=$('article-confirm-cancel').onclick=()=>actionDialog.close();
actionDialog.addEventListener('close',()=>{if(!actionDialog.open)actionDoc=null});
$('article-confirm-delete').onclick=()=>{
 if(!actionDoc||!docs.includes(actionDoc)){actionDialog.close();return}
 const target=actionDoc,before=docs;
 docs=docs.filter(d=>d!==target);
 if(!persist()){
  docs=before;$('article-delete-error').textContent='Could not remove this article. Please try again.';$('article-delete-error').hidden=false;return;
 }
 actionDialog.close();
 if(selected===target){stop(false);selected=null;library()}else{render()}
 ($('list').querySelector('.card')||$('add')).focus({preventScroll:true});
};
function installArticleActions(card,d){
 let timer=null,press=null,suppressClick=false;
 const cancelPress=()=>{clearTimeout(timer);timer=null;press=null};
 const openOptions=()=>{suppressClick=true;cancelPress();showArticleOptions(d)};
 card.addEventListener('pointerdown',event=>{
  if(!event.isPrimary||event.button!==0)return;
  suppressClick=false;cancelPress();press={id:event.pointerId,x:event.clientX,y:event.clientY};
  timer=setTimeout(()=>{if(press)openOptions()},550);
 });
 card.addEventListener('pointermove',event=>{
  if(press&&event.pointerId===press.id&&Math.hypot(event.clientX-press.x,event.clientY-press.y)>12){suppressClick=true;cancelPress()}
 });
 for(const type of ['pointerup','pointercancel','pointerleave','lostpointercapture'])card.addEventListener(type,cancelPress);
 card.addEventListener('contextmenu',event=>{event.preventDefault();openOptions()});
 card.addEventListener('keydown',event=>{
  if(event.key==='ContextMenu'||(event.shiftKey&&event.key==='F10')){event.preventDefault();openOptions()}
 });
 card.setAttribute('aria-keyshortcuts','Shift+F10');
 card.onclick=event=>{if(suppressClick&&event.detail!==0){suppressClick=false;return}openDoc(d)};
}
function render(){
 $('count').textContent=docs.length+' '+(docs.length===1?'article':'articles');
 $('list').replaceChildren();const visible=docs.filter(d=>filter==='all'||(filter==='complete'?d.complete:!d.complete));
 $('empty').hidden=docs.length>0;
 if(docs.length&&!visible.length)$('list').append(make('p','hint','No articles in this view.'));
 for(const d of visible){
  const n=currentProgress(d),card=make('button','card');card.type='button';
  const title=make('h3','',d.title);title.id='article-title-'+d.id;
  card.append(title,make('p','',source(d)),make('p','card-duration','Est. '+formatListeningTime(durationFor(d))+' total'));
  const bar=make('div','bar'),fill=make('span');fill.style.width=pct(n);bar.append(fill);
  const meta=make('div','card-meta');meta.append(make('span','',d.complete?'Completed':n?'In progress':'Unread'),make('span','',pct(n)));card.append(bar,meta);
  installArticleActions(card,d);
  const row=make('div','card-row'),options=make('button','article-options','⋮');options.type='button';options.setAttribute('aria-label','Article options');options.setAttribute('aria-describedby',title.id);options.setAttribute('aria-haspopup','dialog');options.onclick=()=>showArticleOptions(d);
  row.append(card,options);$('list').append(row);
 }
}
function addDoc(data){
 const duplicate=data.url&&docs.find(x=>x.url===data.url);
 if(duplicate){openDoc(duplicate);return}
 const d={id:id(),title:data.title||data.text.trim().slice(0,70),text:data.text.trim(),url:data.url||'',lang:data.lang||'',fileType:data.fileType||'',voice:'auto',segmentationVersion:2,index:0,fraction:0,complete:false};
 if(!d.text)throw Error('Enter some text.');
 docs.unshift(d);if(!persist()){docs.shift();throw Error('Not enough local storage.')}
 openDoc(d);
}
function displayMode(value){
 if(mode==='book'&&value!=='book')bookImport.cancel();mode=value;$('book-fields').hidden=mode!=='book';$('book-tab').classList.toggle('selected',mode==='book');$('save').hidden=mode==='book';$('url').disabled=mode!=='url';$('url-fields').hidden=mode!=='url';$('text-fields').hidden=mode!=='text';$('url-tab').classList.toggle('selected',mode==='url');$('text-tab').classList.toggle('selected',mode==='text');$('save').textContent=mode==='url'?'Import article':'Save text';$('import-status').textContent='';
}
function showAdd(value='url',text=''){
 displayMode(value);$('add-dialog').showModal();if(value==='url')$('url').value=text;else $('paste').value=text;
}
$('add').onclick=$('empty-add').onclick=()=>showAdd();
$('close').onclick=()=>{$('add-dialog').close()};
$('url-tab').onclick=()=>displayMode('url');$('text-tab').onclick=()=>displayMode('text');$('book-tab').onclick=()=>displayMode('book');
$('about').onclick=()=>$('about-dialog').showModal();$('about-close').onclick=()=>$('about-dialog').close();
$('import-form').onsubmit=event=>{
 event.preventDefault();try{
  if(mode==='book')return;
  if(mode==='text'){
   const t=$('paste').value.trim();if(t.length>2000000)throw Error('Pasted text exceeds the 2 million character limit.');if(!t)throw Error('Paste some text first.');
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
const TEXT_WINDOW=200;
let textWindowStart=-1;
function renderTextWindow(index){
 const start=segments.length<=TEXT_WINDOW?0:Math.floor(Math.min(index,Math.max(0,segments.length-1))/TEXT_WINDOW)*TEXT_WINDOW;
 if(start===textWindowStart)return;
 textWindowStart=start;
 const end=Math.min(start+TEXT_WINDOW,segments.length);
 $('text-window-controls').hidden=segments.length<=TEXT_WINDOW;
 $('text-window-label').textContent=(start+1)+'–'+end+' / '+segments.length+' sentences';
 $('text-window-prev').disabled=start===0;
 $('text-window-next').disabled=end===segments.length;
 $('text-view').replaceChildren();let p;
 for(let i=start;i<end;i++){
  const seg=segments[i];
  if(seg.paragraph||!p){p=make('p');$('text-view').append(p)}else p.append(' ');
  const span=make('span','',seg.text);span.dataset.index=i;span.onclick=()=>jump(i,0);p.append(span);
 }
}
$('text-window-prev').onclick=()=>jump(Math.max(0,textWindowStart-TEXT_WINDOW),0);
$('text-window-next').onclick=()=>jump(Math.min(segments.length-1,textWindowStart+TEXT_WINDOW),0);
function refreshReader(scroll=false){
 if(!selected)return;
 renderTextWindow(selected.index||0);
 const n=progress(selected,segments);
 $('seek').value=Math.round(n*1000);$('progress-label').textContent=selected.complete?'Completed':pct(n)+' listened';
 $('progress-pct').textContent=pct(n);showListeningTime(n);$('segment-label').textContent='Sentence '+Math.min(segments.length,selected.index+1)+' of '+segments.length;
 $('mark').textContent=selected.complete?'Mark unread':'Mark complete';
 $('text-view').querySelector('.current')?.classList.remove('current');
 const span=$('text-view').querySelector('[data-index="'+selected.index+'"]');if(span&&!selected.complete){span.classList.add('current');if(scroll)span.scrollIntoView({block:'nearest',behavior:'smooth'})}
 $('play').textContent=session?.paused?'▶ Resume':session?'Ⅱ Pause':selected.complete?'▶ Replay':n?'▶ Resume':'▶ Listen';
}
const voicePicker=$('voice-picker');
voicePicker.add(new Option('Automatic (article language)','auto'));
voicePicker.add(new Option('Mesmer Heart v3 (English)','mesmer'));
for(const [lang,names] of Object.entries(NANO_VOICES)){
 const group=document.createElement('optgroup');group.label='Kitten Nano · '+LANGUAGES[lang];
 for(const name of names)group.append(new Option(name,'nano:'+lang+':'+name.toLowerCase()));
 voicePicker.append(group);
}
function refreshVoice(){
 if(!selected)return;
 const lang=documentLang(selected),voice=resolvedVoice(selected);
 voicePicker.value=VOICES.includes(selected.voice)?selected.voice:'auto';
 $('voice-detail').textContent=voiceLabel(voice);
 $('lang-warning').hidden=LANGUAGES[lang]&&voiceLang(voice)===lang;
 $('lang-warning').textContent=LANGUAGES[lang]?'Article language: '+LANGUAGES[lang]+'. Select a matching voice for correct pronunciation.':'Article language '+lang+' is not supported. Select an available voice if appropriate.';
}
voicePicker.onchange=()=>{
 if(!selected)return;
 const active=!!session&&!session.paused;
 stop(true);selected.voice=voicePicker.value;persist();refreshVoice();refreshReader();
 $('player-status').textContent='Voice changed.';
 if(active)start();
};
function openDoc(d){
 stop(true);selected=d;segments=segmentText(d.text,documentLang(d));if(d.segmentationVersion!==2){if(d.complete){d.index=segments.length;d.fraction=0}else Object.assign(d,seekTo(segments,progress(d,legacySegmentText(d.text))));d.segmentationVersion=2;persist()}d.index=Math.min(d.index||0,segments.length);$('reader-title').textContent=d.title;$('reader-source').textContent=source(d);
 refreshVoice();
 textWindowStart=-1;renderTextWindow(d.index||0);
 $('library-view').hidden=true;$('reader-view').hidden=false;$('player-status').textContent='Ready to listen.';refreshReader();window.scrollTo(0,0);
}
function library(){stop(true);selected=null;$('reader-view').hidden=true;$('library-view').hidden=false;render();window.scrollTo(0,0)}
$('back').onclick=library;window.nativeBack=()=>{if(actionDialog.open)actionDialog.close();else if($('add-dialog').open)$('add-dialog').close();else if($('about-dialog').open)$('about-dialog').close();else if(selected)library()};
function savePosition(write=true){
 const s=session;
 if(s?.source&&s.activeDuration){const elapsed=Math.max(0,context.currentTime-s.startedAt);selected.fraction=Math.min(.999,(s.startOffset+elapsed)/s.activeDuration);}
 if(selected&&write)persist();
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
$('seek').oninput=()=>{if(selected){const n=$('seek').value/1000;$('progress-pct').textContent=pct(n);showListeningTime(n)}};
$('seek').onchange=()=>{if(selected){const pos=seekTo(segments,$('seek').value/1000);jump(pos.index,pos.fraction)}};
$('prev').onclick=()=>jump((selected?.index||0)-1,0);$('next').onclick=()=>jump((selected?.index||0)+1,0);
$('mark').onclick=()=>{if(!selected)return;stop(false);selected.complete=!selected.complete;selected.index=selected.complete?segments.length:0;selected.fraction=0;persist();refreshReader();$('player-status').textContent=selected.complete?'Marked complete.':'Marked unread.'};
$('delete').onclick=()=>{if(selected)showArticleOptions(selected,true)};
function ensureWorker(){
 if(!worker){worker=createSpeechWorker();worker.onmessage=receive;worker.onerror=e=>fail(e.message||'Audio engine failed.');}
}
function fail(error){stop(true);$('player-status').textContent='Playback failed: '+error;refreshReader()}
function request(s,index){if(index>=segments.length||s.requested.has(index))return;s.requested.add(index);worker.postMessage({id:s.id,index,text:segments[index].text,voice:s.voice})}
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
 if(bookImport.isRunning()){$('player-status').textContent='Wait for the book import or cancel it first.';return;}
 if(audioExport.isRunning()){$('player-status').textContent='Wait for audio export to finish or cancel it before listening.';return}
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
  const s={id:attempt,voice:resolvedVoice(selected),buffers:new Map(),requested:new Set(),paused:false,source:null,timer:null};
  session=s;native?.keepAwake(true);ensureWorker();s.ticks=0;s.timer=setInterval(()=>{if(session===s&&!s.paused){savePosition(false);refreshReader();if(++s.ticks>=5){persist();s.ticks=0;}}},1000);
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

const audioExport=attachAudioExport({getDocument:()=>selected,getVoice:doc=>resolvedVoice(doc),makeSegments:doc=>segmentText(doc.text,documentLang(doc)),createWorker:createSpeechWorker,beforeStart:()=>{if(bookImport.isRunning())throw Error('Finish or cancel the book import first.');stop(true);refreshReader();$('player-status').textContent='Audio export running.';}});
const bookImport=attachBookImport({addDoc,beforeStart:()=>{if(audioExport.isBusy())throw Error('Finish or discard the audio export before importing a book.');if(imported.size)throw Error('Finish the article import first.');stop(true);native?.keepAwake(true);return true;},afterFinish:()=>native?.keepAwake(false)});
