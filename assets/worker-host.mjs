// Route optional Android CPU ONNX requests from a dedicated speech worker to
// the native bridge. In browser tests the same worker uses local ORT WebAssembly.
const hosts=new Map();
globalThis.nanoOrtResponse=(owner,request,result)=>{
 const host=hosts.get(owner);
 if(host)host.postMessage({kind:'ort-response',request,result});
};
export function createSpeechWorker(){
 const w=new Worker(new URL('./tts-worker.mjs',import.meta.url),{type:'module'});
 const native=globalThis.NativeReader;
 const useNative=!!(native?.ortAvailable&&native?.ortRequest&&native?.ortCancel&&native.ortAvailable());
 const owner=crypto.randomUUID?.()||String(Date.now())+Math.random();
 if(useNative)hosts.set(owner,w);
 let handler=null,errors=null;
 w.onmessage=e=>{
  if(e.data?.kind==='ort-request'){
   if(useNative)native.ortRequest(owner,e.data.request,JSON.stringify(e.data.payload));
   else w.postMessage({kind:'ort-response',request:e.data.request,result:{error:'No native inference host'}});
  }else handler?.(e);
 };
 w.onerror=e=>errors?.(e);
 return {
  set onmessage(fn){handler=fn},get onmessage(){return handler},
  set onerror(fn){errors=fn},get onerror(){return errors},
  postMessage(data){w.postMessage({...data,nativeOrt:useNative})},
  terminate(){hosts.delete(owner);w.terminate();if(useNative)native.ortCancel(owner)}
 };
}
