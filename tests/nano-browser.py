"""Actual offline Nano inference in a browser worker; no audio-output device required."""
import json, os, time
from pathlib import Path
from threading import Thread, Event
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from functools import partial
from playwright.sync_api import sync_playwright
try:
    import psutil
except ImportError:
    psutil = None
root=Path(__file__).resolve().parents[1]
class Handler(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Content-Security-Policy","default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'")
        super().end_headers()
    def log_message(self,*args): pass
server=ThreadingHTTPServer(('127.0.0.1',0),partial(Handler,directory=root/'assets'))
Thread(target=server.serve_forever,daemon=True).start()
stop=Event()
peak=[0]
def monitor():
    if not psutil:return
    parent=psutil.Process(os.getpid())
    while not stop.wait(.25):
        total=0
        for proc in [parent]+parent.children(recursive=True):
            try:total+=proc.memory_info().rss
            except (psutil.NoSuchProcess,psutil.AccessDenied):pass
        peak[0]=max(total,peak[0])
Thread(target=monitor,daemon=True).start()
samples=[
 ('nano:de:paul','Guten Morgen. Dies ist ein Test der deutschen Sprachausgabe.'),
 ('nano:en:eleanor','The earth revolves around the sun.'),
 ('nano:es:sofia','Buenos días. Esta es una prueba de voz en español.'),
 ('nano:it:francesca','Buongiorno. Questa è una prova della voce italiana.'),
 ('nano:pt:juliana','Bom dia. Este é um teste da voz em português.'),
 ('nano:ru:olga','Доброе утро. Это проверка русского голоса.'),
 ('nano:hi:priya','नमस्ते। यह हिंदी आवाज़ का परीक्षण है।'),
 ('nano:fr:juliette','Bonjour. Ceci est un essai de la voix française.'),
]
try:
    with sync_playwright() as p:
        executable=os.getenv('CHROMIUM_EXECUTABLE')
        browser=p.chromium.launch(executable_path=executable,args=['--no-sandbox']) if executable else p.firefox.launch()
        page=browser.new_page(viewport={'width':430,'height':880})
        external=[]
        def route(r):
            if r.request.url.startswith(f'http://127.0.0.1:{server.server_port}/'):r.continue_()
            else:external.append(r.request.url);r.abort()
        page.route('**/*',route)
        page.goto(f'http://127.0.0.1:{server.server_port}/index.html')
        for voice,text in samples:
            result=page.evaluate("""async ({voice,text})=>{
              const worker=new Worker('./tts-worker.mjs',{type:'module'});
              const one=async (index)=>{const time=performance.now();const data=await new Promise((ok,fail)=>{
                const timer=setTimeout(()=>fail(Error('Nano timed out: '+voice)),150000);
                worker.onmessage=e=>{clearTimeout(timer);ok(e.data)};
                worker.onerror=e=>{clearTimeout(timer);fail(Error(e.message))};
                worker.postMessage({id:42,index,voice,text});
              });if(data.error)throw Error(data.error);
              let peak=0,sum=0;for(const x of data.pcm){if(!Number.isFinite(x))throw Error('Nonfinite PCM');peak=Math.max(peak,Math.abs(x));sum+=x*x}
              return {voice,seconds:data.pcm.length/data.sampleRate,rate:data.sampleRate,peak,rms:Math.sqrt(sum/data.pcm.length),ms:performance.now()-time};};
              try {return [await one(0),...(voice==='nano:de:paul'?[await one(1),await one(2)]:[])];}finally{worker.terminate()}
            }""",{'voice':voice,'text':text})
            for row in result:
                assert row['rate']==24000 and row['seconds']>0.2 and row['rms']>0.001,row
                print(json.dumps(row),flush=True)
        assert not external,external
        browser.close()
    print('PASS: all eight Nano languages, real PCM, bounded worker lifetime, no external requests',flush=True)
finally:
    stop.set();server.shutdown()
    if peak[0]:print('Peak combined browser/test RSS (shared pages may be double-counted):',round(peak[0]/1024/1024),'MiB',flush=True)
