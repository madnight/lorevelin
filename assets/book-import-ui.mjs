import {extractEpub,extractPdf,MAX_BOOK_BYTES} from './book-import.mjs';
/** A single cancellable file import, with persistence delegated to the library. */
export function attachBookImport({addDoc,beforeStart=()=>true,afterFinish=()=>{},native=globalThis.NativeReader}){
 const $=id=>document.getElementById(id);
 const dialog=$('add-dialog'), choose=$('choose-book'), cancel=$('cancel-book'), status=$('import-status'), bar=$('book-progress');
 let job=null;
 const supported=!!(native?.pickBook&&native?.releaseBook);
 $('book-tab').hidden=!supported;
 function refresh(running){choose.disabled=running;cancel.hidden=!running;bar.hidden=!running;if(!running)bar.value=0;}
 function finish(token){
  if(!job||token!==job.token)return false;
  native?.releaseBook(token);job=null;refresh(false);afterFinish();return true;
 }
 function abort(message='Book import cancelled.'){
  if(!job)return;
  const token=job.token;job.controller.abort();finish(token);status.textContent=message;
 }
 function start(){
  if(!supported||job)return;
  try{if(beforeStart()===false)return;}catch(e){status.textContent=String(e?.message||e);return;}
  const token=crypto.randomUUID?.()||('book-'+Date.now()+Math.random()).replace('.','-');
  job={token,controller:new AbortController()};refresh(true);
  status.textContent='Choose a PDF or EPUB…';bar.removeAttribute('value');
  native.pickBook(token);
 }
 choose.onclick=start; cancel.onclick=()=>abort();
 dialog.addEventListener('close',()=>abort());
 window.bookStageResult=async(token,metadata,error)=>{
  if(!job||token!==job.token){native?.releaseBook(token);return;}
  if(error){if(finish(token))status.textContent=error;return;}
  const signal=job.controller.signal;
  try{
   if(!metadata||!['PDF','EPUB'].includes(metadata.format)||!Number.isSafeInteger(metadata.bytes)||metadata.bytes>MAX_BOOK_BYTES)throw Error('Invalid local book selection.');
   const expected='https://appassets.androidplatform.net/app/book-import/'+token;
   if(metadata.url!==expected)throw Error('Invalid local book resource.');
   status.textContent='Reading selected file…';
   const response=await fetch(metadata.url,{signal});
   if(!response.ok)throw Error('Unable to access the selected book.');
   const blob=await response.blob();if(blob.size!==metadata.bytes||blob.size>MAX_BOOK_BYTES)throw Error('Book size changed or exceeds the input limit.');
   const update=p=>{
    if(!job||job.token!==token)return;
    const percent=(p.done+(p.stage==='ocr'?Math.max(0,Math.min(1,p.ocr||0)):0))/Math.max(1,p.total);
    bar.value=Math.max(0,Math.min(1,percent));
    status.textContent=p.stage==='ocr'?'Running local OCR on page '+(p.done+1)+' of '+p.total+'…':(p.stage==='chapter'?'Extracting EPUB chapters ':'Extracting PDF pages ')+p.done+' / '+p.total;
   };
   const parsed=await (metadata.format==='PDF'?extractPdf:extractEpub)(blob,{name:metadata.title,signal,progress:update});
   if(signal.aborted||!job||job.token!==token)return;
   finish(token);
   addDoc(parsed);dialog.close();
   status.textContent='';
   if(parsed.warnings&&$('player-status'))$('player-status').textContent='Book imported with warnings: '+parsed.warnings;
  }catch(e){if(finish(token))status.textContent=String(e?.message||e);}
 };
 refresh(false);return {isRunning:()=>!!job,cancel:abort};
}
