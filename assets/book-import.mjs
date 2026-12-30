/* Local EPUB/PDF parsing. The picker stages a bounded file; no book content leaves the device. */
const vendor = new URL('./book-vendor/', import.meta.url);
export const MAX_BOOK_BYTES=64*1024*1024, MAX_BOOK_TEXT=2_000_000;
const MAX_ZIP_ENTRIES=10_000, MAX_CHAPTER_BYTES=8*1024*1024, MAX_EXPANDED_TEXT=64*1024*1024, MAX_PDF_PAGES=4000;
const MAX_OCR_PIXELS=4_000_000, MAX_OCR_EDGE=2600;
const aborted=() => new DOMException('Book import cancelled','AbortError');
function check(signal){if(signal?.aborted)throw aborted();}
function raceAbort(promise,signal){
 if(!signal)return promise;check(signal);
 return new Promise((resolve,reject)=>{
  const cancel=()=>reject(aborted());signal.addEventListener('abort',cancel,{once:true});
  Promise.resolve(promise).then(resolve,reject).finally(()=>signal.removeEventListener('abort',cancel));
 });
}
function str(value, fallback=''){return (String(value||'').trim()||fallback).slice(0,200);}
function uniqueTitle(name){return str(name,'Imported book').replace(/\.(epub|pdf)$/i,'');}
function collector(){let length=0;const parts=[];return{
 add(text){text=String(text||'').trim();if(!text)return;length+=text.length+2;if(length>MAX_BOOK_TEXT)throw Error('Book exceeds the 2 million character extraction limit; split it into smaller files.');parts.push(text);},
 result(){const text=parts.join('\n\n');if(!text.trim())throw Error('No readable text could be extracted.');return text;}
};}
function pathFor(ref,base=''){
 if(typeof ref!=='string'||ref.includes('\\')||ref.startsWith('/')||/^[a-z][a-z+.-]*:/i.test(ref))throw Error('Unsafe EPUB internal path');
 const stack=base?base.split('/').slice(0,-1):[];
 for(const raw of ref.split(/[?#]/,1)[0].split('/')){
  let piece;try{piece=decodeURIComponent(raw)}catch{throw Error('Invalid EPUB internal path')}
  if(!piece||piece==='.')continue;
  if(piece.includes('/')||piece.includes('\\')||piece.includes('\0'))throw Error('Unsafe EPUB internal path');
  if(piece==='..'){if(!stack.length)throw Error('EPUB path escapes archive');stack.pop();}else stack.push(piece);
 }
 if(!stack.length)throw Error('Empty EPUB internal path');
 return stack.join('/');
}
function xmlDocument(text,label){if(/<!\s*(DOCTYPE|ENTITY)\b/i.test(text))throw Error(label+' contains unsupported XML declarations.');const doc=new DOMParser().parseFromString(text,'application/xml');if(doc.getElementsByTagName('parsererror').length)throw Error(label+' is invalid XML.');return doc;}
const descendants=(doc,name)=>Array.from(doc.getElementsByTagNameNS('*',name));
const blockElements=new Set('article aside blockquote br dd div dl dt figcaption h1 h2 h3 h4 h5 h6 hr li main ol p pre section table td th tr ul'.split(' '));
const omitElements=new Set('script style noscript iframe object embed svg math nav audio video form canvas head template'.split(' '));
function chapterText(content){
 // XML first; EPUB content is XHTML. Inert HTML fallback for malformed legacy publications.
 let doc=new DOMParser().parseFromString(content,'application/xhtml+xml');
 if(doc.getElementsByTagName('parsererror').length)doc=new DOMParser().parseFromString(content,'text/html');
 const body=descendants(doc,'body')[0]||doc.body;
 if(!body)return '';
 const parts=[], nodes=[{node:body,end:false}];let length=0;
 while(nodes.length){
  const item=nodes.pop(), n=item.node;
  if(item.end){parts.push('\n\n');continue;}
  if(n.nodeType===3||n.nodeType===4){const t=n.nodeValue.replace(/\s+/gu,' ');length+=t.length;if(length>MAX_BOOK_TEXT)throw Error('EPUB chapter exceeds the text limit.');parts.push(t);continue;}
  if(n.nodeType!==1)continue;
  const name=(n.localName||'').toLowerCase();
  if(omitElements.has(name)||n.hasAttribute('hidden')||n.getAttribute('aria-hidden')==='true'||/display\s*:\s*none|visibility\s*:\s*hidden/i.test(n.getAttribute('style')||''))continue;
  if(blockElements.has(name)){parts.push('\n\n');nodes.push({node:n,end:true});}
  for(let child=n.lastChild;child;child=child.previousSibling)nodes.push({node:child,end:false});
 }
 return parts.join('').replace(/[ \t]+\n/g,'\n').replace(/\n[ \t]+/g,'\n').replace(/\n{3,}/g,'\n\n').trim();
}
async function zipLibrary(){
 if(!globalThis.zip)await import(new URL('zip/zip.min.js',vendor));
 const lib=globalThis.zip;if(!lib)throw Error('Local ZIP parser unavailable');
 lib.configure({useWebWorkers:false});return lib;
}
/** Read each EPUB spine document in reading order, never extracting arbitrary ZIP entries to disk. */
export async function extractEpub(blob,{name='Book.epub',signal,progress=()=>{}}={}){
 check(signal);if(!(blob instanceof Blob)||blob.size<4||blob.size>MAX_BOOK_BYTES)throw Error('EPUB size is invalid or exceeds 64 MiB.');
 const zip=await zipLibrary(), reader=new zip.ZipReader(new zip.BlobReader(blob),{useWebWorkers:false});
 try{
  const entries=new Map();let count=0,totalRead=0;
  for await(const entry of reader.getEntriesGenerator({signal})){
   check(signal);if(++count>MAX_ZIP_ENTRIES)throw Error('EPUB contains too many ZIP entries.');
   if(entry.directory)continue;
   const key=entry.filename;
   // No archive filesystem extraction; reject ambiguous or unsafe paths anyway.
   if(key.startsWith('/')||key.includes('\\')||key.split('/').some(x=>x==='..'||x==='.')||entries.has(key))throw Error('EPUB ZIP contains unsafe or duplicate paths.');
   entries.set(key,entry);
  }
  async function read(key){
   check(signal);const entry=entries.get(key);if(!entry||!entry.getData)throw Error('Missing EPUB entry: '+key.slice(0,100));
   const bytes=entry.uncompressedSize;
   if(entry.encrypted||!Number.isSafeInteger(bytes)||bytes<0||bytes>MAX_CHAPTER_BYTES||bytes+totalRead>MAX_EXPANDED_TEXT)throw Error('Encrypted or oversized EPUB text entry (DRM is unsupported).');
   const decoder=new TextDecoder('utf-8'), parts=[];let expanded=0;
   const writer=new WritableStream({write(chunk){check(signal);expanded+=chunk.length;if(expanded>MAX_CHAPTER_BYTES||totalRead+expanded>MAX_EXPANDED_TEXT)throw Error('EPUB exceeded the decompression limit.');parts.push(decoder.decode(chunk,{stream:true}));}});
   await entry.getData(writer,{signal,checkSignature:true,useWebWorkers:false});
   parts.push(decoder.decode());totalRead+=expanded;return parts.join('');
  }
  // EPUB mimetype and OPF path must identify a real EPUB, not an arbitrary ZIP.
  if((await read('mimetype')).trim()!=='application/epub+zip')throw Error('Not a valid EPUB book.');
  if(entries.has('META-INF/encryption.xml')){
   const encryption=xmlDocument(await read('META-INF/encryption.xml'),'EPUB encryption manifest');
   // EPUB font obfuscation is harmless, but encrypted chapter files are unsupported.
   const algs=descendants(encryption,'EncryptionMethod').map(n=>n.getAttribute('Algorithm'));
   if(!algs.length||algs.some(a=>!['http://www.idpf.org/2008/embedding','http://ns.adobe.com/pdf/enc#RC'].includes(a)))throw Error('Encrypted EPUB or DRM is unsupported.');
  }
  const container=xmlDocument(await read('META-INF/container.xml'),'EPUB container');
  const root=descendants(container,'rootfile').find(n=>n.getAttribute('media-type')==='application/oebps-package+xml')||descendants(container,'rootfile')[0];
  if(!root)throw Error('EPUB package manifest not found.');
  const opfPath=pathFor(root.getAttribute('full-path'));
  const opf=xmlDocument(await read(opfPath),'EPUB package');
  const metadata=descendants(opf,'metadata')[0];
  const title=str(metadata&&descendants(metadata,'title')[0]?.textContent,uniqueTitle(name));
  const lang=str(metadata&&descendants(metadata,'language')[0]?.textContent,'').slice(0,32);
  const items=new Map();
  for(const n of descendants(opf,'manifest')[0]?.children||[]){
   if(n.localName!=='item')continue;
   const itemId=n.getAttribute('id'),href=n.getAttribute('href'),media=n.getAttribute('media-type');
   if(itemId&&href&&['application/xhtml+xml','text/html'].includes(media)&&!String(n.getAttribute('properties')||'').split(/\s+/).includes('nav'))items.set(itemId,pathFor(href,opfPath));
  }
  const spine=descendants(opf,'spine')[0];
  const chapters=Array.from(spine?.children||[]).filter(n=>n.localName==='itemref'&&n.getAttribute('linear')!=='no').map(n=>items.get(n.getAttribute('idref'))).filter(Boolean);
  if(!chapters.length)throw Error('EPUB contains no readable spine chapters.');
  const out=collector();
  for(let i=0;i<chapters.length;i++){check(signal);progress({stage:'chapter',done:i,total:chapters.length});out.add(chapterText(await read(chapters[i])));progress({stage:'chapter',done:i+1,total:chapters.length});}
  check(signal);return {title,lang,text:out.result(),fileType:'EPUB',url:'',warnings:''};
 }finally{await reader.close();}
}
function embeddedPage(items){
 let output='';
 for(const item of items){if(typeof item.str==='string'){output+=item.str+(item.hasEOL?'\n':' ');if(output.length>MAX_BOOK_TEXT)throw Error('PDF page exceeds extraction limit.');}}
 return output.replace(/[ \t]+\n/g,'\n').replace(/\n{3,}/g,'\n\n').trim();
}
function meaningful(text){return (String(text).match(/[\p{L}\p{N}]/gu)||[]).length;}
function usable(text){const n=meaningful(text);return n>=24&&!((text.match(/\uFFFD/g)||[]).length>n*.1);}
async function ocrFactory(progress){
 const {default:Tesseract}=await import(new URL('ocr/tesseract.esm.min.js',vendor));
 return Tesseract.createWorker(['deu','eng'],Tesseract.OEM.LSTM_ONLY,{
  workerPath:new URL('ocr/worker.min.js',vendor).href,
  corePath:new URL('ocr/core/',vendor).href,
  langPath:new URL('ocr/lang/',vendor).href.replace(/\/$/,''),
  workerBlobURL:false,cacheMethod:'none',gzip:true,logger:m=>{if(m.status==='recognizing text')progress(m.progress)}
 });
}
async function rasterPage(page, signal){
 check(signal);const orig=page.getViewport({scale:1});
 if(!Number.isFinite(orig.width)||!Number.isFinite(orig.height)||orig.width<=0||orig.height<=0)throw Error('Invalid PDF page dimensions.');
 const scale=Math.min(2.5,MAX_OCR_EDGE/Math.max(orig.width,orig.height),Math.sqrt(MAX_OCR_PIXELS/(orig.width*orig.height)));
 const viewport=page.getViewport({scale}), canvas=document.createElement('canvas');
 canvas.width=Math.max(1,Math.floor(viewport.width));canvas.height=Math.max(1,Math.floor(viewport.height));
 const context=canvas.getContext('2d',{alpha:false});
 if(!context)throw Error('Unable to allocate bounded OCR canvas.');
 const render=page.render({canvasContext:context,viewport,background:'white'});
 const cancel=()=>render.cancel();signal?.addEventListener('abort',cancel,{once:true});
 try{await render.promise;check(signal);return canvas;}catch(e){canvas.width=canvas.height=0;throw e;}finally{signal?.removeEventListener('abort',cancel);}
}
/** PDF.js first; OCR only when a page lacks usable text. Process and dispose pages one by one. */
export async function extractPdf(blob,{name='Book.pdf',signal,progress=()=>{}}={}){
 check(signal);if(!(blob instanceof Blob)||blob.size<5||blob.size>MAX_BOOK_BYTES)throw Error('PDF size is invalid or exceeds 64 MiB.');
 const pdfjs=await import(new URL('pdf/pdf.min.mjs',vendor));
 pdfjs.GlobalWorkerOptions.workerSrc=new URL('pdf/pdf.worker.min.mjs',vendor).href;
 // PDF.js transfers the ArrayBuffer to its worker. No complete page raster or PCM list is retained.
 const data=new Uint8Array(await blob.arrayBuffer());check(signal);
 const task=pdfjs.getDocument({data,isEvalSupported:false,useSystemFonts:true,disableFontFace:true,
  cMapUrl:new URL('pdf/cmaps/',vendor).href,cMapPacked:true,
  standardFontDataUrl:new URL('pdf/standard_fonts/',vendor).href,
  maxImageSize:16_000_000,canvasMaxAreaInBytes:64*1024*1024,enableXfa:false,
  stopAtErrors:true,isOffscreenCanvasSupported:false});
 let engine=null, ocrInit=null, destroyed=false,pdf=null,ocrPage=0,scanned=0,warnings=[];
 const destroy=()=>{if(destroyed)return;destroyed=true;task.destroy().catch(()=>{});if(engine)engine.terminate().catch(()=>{});};
 signal?.addEventListener('abort',destroy,{once:true});
 try{
  pdf=await task.promise;check(signal);
  if(pdf.numPages<1||pdf.numPages>MAX_PDF_PAGES)throw Error('PDF page count exceeds the 4,000-page limit.');
  let title=uniqueTitle(name),lang='';
  try{const meta=await pdf.getMetadata();title=str(meta?.info?.Title,title);lang=str(meta?.metadata?.get('dc:language'),'').slice(0,32);}catch{}
  const out=collector();
  for(let i=1;i<=pdf.numPages;i++){
   check(signal);progress({stage:'page',done:i-1,total:pdf.numPages});
   let page=null, canvas=null, plain='';
   try{
    page=await pdf.getPage(i);
    try{plain=embeddedPage((await page.getTextContent()).items);}catch(e){check(signal);if(String(e?.message||e).includes('extraction limit'))throw e;warnings.push('Page '+i+': embedded text unreadable.');}
    check(signal);
    if(!usable(plain)){
     try{
      ocrPage=i;progress({stage:'ocr',done:i-1,total:pdf.numPages,ocr:0});
      if(!engine){ocrInit??=ocrFactory(p=>progress({stage:'ocr',done:ocrPage-1,total:pdf.numPages,ocr:p})).then(async w=>{if(signal?.aborted){await w.terminate();throw aborted();}return w;});engine=await raceAbort(ocrInit,signal);}
      canvas=await rasterPage(page,signal);check(signal);
      const result=await raceAbort(engine.recognize(canvas),signal);check(signal);
      const ocr=String(result?.data?.text||'').trim();
      if(meaningful(ocr)>meaningful(plain))plain=ocr;
      scanned++;
     }catch(e){check(signal);warnings.push('Page '+i+': OCR unavailable ('+String(e?.message||e).slice(0,120)+').');}
    }
    out.add(plain);
   }finally{if(canvas){canvas.width=0;canvas.height=0;}page?.cleanup();}
   progress({stage:'page',done:i,total:pdf.numPages});
  }
  check(signal);
  return {title,lang,text:out.result(),fileType:'PDF',url:'',ocrPages:scanned,warnings:warnings.length?warnings.slice(0,5).join(' ')+(warnings.length>5?' '+(warnings.length-5)+' more warning(s).':''):''};
 }finally{
  signal?.removeEventListener('abort',destroy);
  if(!destroyed){destroyed=true;if(engine)await engine.terminate().catch(()=>{});await task.destroy().catch(()=>{});}
 }
}
