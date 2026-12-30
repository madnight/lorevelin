import {segmentText} from './model.mjs';

const SAMPLES_PER_CHUNK=65536;
/** Encode bounded chunks of little-endian PCM16, not the entire article. */
export function* pcm16Chunks(samples){
 for(let offset=0;offset<samples.length;offset+=SAMPLES_PER_CHUNK){
  const count=Math.min(SAMPLES_PER_CHUNK,samples.length-offset), bytes=new Uint8Array(count*2),view=new DataView(bytes.buffer);
  for(let i=0;i<count;i++){
   let x=samples[offset+i];if(!Number.isFinite(x))x=0;
   x=Math.max(-1,Math.min(1,x));view.setInt16(i*2,Math.round(x<0?x*32768:x*32767),true);
  }
  // The byte-to-string calls stay small on Android WebView.
  let binary='';for(let i=0;i<bytes.length;i+=4096)binary+=String.fromCharCode(...bytes.subarray(i,i+4096));
  yield btoa(binary);
 }
}
/** One in-app conversion worker, separate from the streaming Listen worker. */
export function attachAudioExport({getDocument,getVoice=()=> 'mesmer',beforeStart=()=>{},native=globalThis.NativeReader,makeSegments=doc=>segmentText(doc.text),createWorker=()=>new Worker(new URL('./tts-worker.mjs',import.meta.url),{type:'module'})}){
 const $=id=>document.getElementById(id);
 const panel=$('export-panel'), button=$('export-download'), progress=$('export-progress'), status=$('export-status'), cancel=$('export-cancel'), save=$('export-save'), title=$('export-title');
 let job=null;
 const supported=!!(native?.exportBegin&&native?.exportAppend&&native?.exportFinish&&native?.exportCancel&&native?.exportChoose);
 button.hidden=!supported;
 const refresh=()=>{
  panel.hidden=!job;
  button.disabled=!!job&&!['saved','cancelled','error'].includes(job.state);
  if(!job)return;
  title.textContent='Audio export: '+job.title;
  progress.max=Math.max(1,job.total);progress.value=job.done;
  progress.hidden=['saved','cancelled','error'].includes(job.state);
  cancel.hidden=job.state==='saving';cancel.textContent=['saved','cancelled','error'].includes(job.state)?'Dismiss':job.state==='ready'?'Discard':'Cancel';
  save.hidden=job.state!=='ready';save.disabled=job.state!=='ready';
  if(job.state==='running')status.textContent='Converting '+job.done+' of '+job.total+' segments ('+Math.floor(job.done/job.total*100)+'%)… Keep the app open.';
  else if(job.state==='ready')status.textContent=job.detail||'Conversion complete. Choose where to save your WAV.';
  else if(job.state==='saving')status.textContent='Saving WAV…';
  else if(job.state==='saved')status.textContent='Audio file saved.';
  else if(job.state==='cancelled')status.textContent='Export cancelled.';
  else if(job.state==='error')status.textContent='Export failed: '+job.detail;
 };
 const release=j=>{j.worker?.terminate();j.worker=null};
 const checked=result=>{if(typeof result==='string'&&result)throw Error(result)};
 function abort(j,state,detail=''){
  if(j!==job)return;
  release(j);
  try{native.exportCancel(j.id)}catch{}
  j.state=state;j.detail=detail;j.segments=null;refresh();
 }
 function request(j){
  if(j!==job||j.state!=='running')return;
  try{
   if(j.done===j.total){checked(native.exportFinish(j.id));release(j);j.state='ready';j.segments=null;refresh();return}
   j.worker.postMessage({id:j.id,index:j.done,text:j.segments[j.done].text,voice:j.voice});
  }catch(e){abort(j,'error',String(e.message||e))}
 }
 function receive(j,data){
  if(j!==job||j.state!=='running'||data.id!==j.id||data.index!==j.done)return;
  try{
   if(data.error)throw Error(data.error);
   if(!(data.pcm instanceof Float32Array)||!data.pcm.length)throw Error('Empty synthesized audio');
   if(!Number.isInteger(data.sampleRate)||data.sampleRate<8000||data.sampleRate>192000)throw Error('Invalid sample rate');
   if(data.pcm.length>data.sampleRate*120)throw Error('Individual audio segment exceeds 120 seconds.');
   for(const chunk of pcm16Chunks(data.pcm))checked(native.exportAppend(j.id,data.sampleRate,chunk));
   j.done++;refresh();setTimeout(()=>request(j),0);
  }catch(e){abort(j,'error',String(e.message||e))}
 }
 button.onclick=()=>{
  if(!supported)return;
  if(job&&!['saved','cancelled','error'].includes(job.state))return;
  const doc=getDocument();if(!doc)return;
  const segments=makeSegments(doc);if(!segments.length)return;
  const j={id:crypto.randomUUID?.()||String(Date.now()),title:doc.title||'Article',voice:getVoice(doc),segments,total:segments.length,done:0,state:'running',worker:null,detail:''};
  job=j;refresh();panel.scrollIntoView({block:'nearest'});
  try{
   beforeStart();
   checked(native.exportBegin(j.id));
   j.worker=createWorker();j.worker.onmessage=({data})=>receive(j,data);
   j.worker.onerror=e=>abort(j,'error',e.message||'Audio engine failed.');
   request(j);
  }catch(e){abort(j,'error',String(e.message||e))}
 };
 cancel.onclick=()=>{
  if(!job)return;
  if(['saved','cancelled','error'].includes(job.state)){job=null;refresh();return}
  if(job.state==='running'||job.state==='ready')abort(job,'cancelled');
 };
 save.onclick=()=>{
  if(job?.state!=='ready')return;
  const j=job;j.state='saving';refresh();
  try{native.exportChoose(j.id,j.title)}catch(e){j.state='ready';j.detail='Could not open Save As: '+String(e.message||e);refresh()}
 };
 window.exportSaveResult=(id,result,detail)=>{
  if(job?.id!==id||job.state!=='saving')return;
  if(result==='saved'){job.state='saved';job.detail=''}
  else{job.state='ready';job.detail=detail||'Save cancelled. Your WAV is ready to save.'}
  refresh();
 };
 refresh();
 return {isRunning:()=>job?.state==='running',isBusy:()=>!!job&&['running','ready','saving'].includes(job.state)};
}
