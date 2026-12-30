from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
from functools import partial
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright,expect
import os,base64,io,wave,array
root=Path(__file__).resolve().parents[1]
class Handler(SimpleHTTPRequestHandler):
 def end_headers(self):
  self.send_header("Content-Security-Policy","default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'")
  super().end_headers()
s=ThreadingHTTPServer(('127.0.0.1',0),partial(Handler,directory=root/'assets'))
Thread(target=s.serve_forever,daemon=True).start()
try:
 with sync_playwright() as p:
  executable=os.environ.get("CHROMIUM_EXECUTABLE")
  b=p.chromium.launch(executable_path=executable,args=["--no-sandbox"]) if executable else p.firefox.launch()
  page=b.new_page(viewport={'width':430,'height':880})
  page.on('pageerror',lambda e: print('PAGE ERROR',e))
  # Only disk/picker bridge is mocked; actual dedicated TTS Worker and WASM inference.
  page.add_init_script("""(() => {
    window.jobs={};window.requests=[];window.saved=null;window.saveCalls=0;window.cancellations=0;
    const Original=window.Worker;
    window.Worker=function(...args){
      const worker=new Original(...args),post=worker.postMessage.bind(worker);
      worker.postMessage=(data,...rest)=>{window.requests.push(data);post(data,...rest)};return worker;
    };
    window.NativeReader={
      load:()=>localStorage.getItem('reader.library')||'[]',
      save:(json)=>{localStorage.setItem('reader.library',json);return true},
      keepAwake:()=>{},
      exportBegin:(id)=>{window.jobs[id]={rate:0,chunks:[],complete:false};return ''},
      exportAppend:(id,rate,chunk)=>{const j=window.jobs[id];if(!j||j.complete)return 'Invalid export';if(j.rate&&j.rate!==rate)return 'Rate changed';j.rate=rate;j.chunks.push(chunk);return ''},
      exportFinish:(id)=>{const j=window.jobs[id];if(!j.chunks.length)return 'Empty';j.complete=true;return ''},
      exportCancel:(id)=>{delete window.jobs[id];window.cancellations++;return ''},
      exportChoose:(id,title)=>{
        window.saveCalls++;
        if(window.saveCalls===1){window.exportSaveResult(id,'cancelled','');return}
        window.saved={...window.jobs[id],title};delete window.jobs[id];window.exportSaveResult(id,'saved','');
      }
    };
  })()""")
  page.goto(f'http://127.0.0.1:{s.server_port}/index.html')
  page.locator('#empty-add').click();page.locator('#text-tab').click();page.locator('#title').fill('Audio article')
  sentences=['General relativity describes the geometry of spacetime.','The second sentence introduces a different idea.','The final paragraph discusses another example.']
  page.locator('#paste').fill(' '.join(sentences))
  page.locator('#save').click()
  # Cancel an in-flight job, then restart.
  page.locator('#export-download').click()
  expect(page.locator('#export-panel')).to_be_visible()
  page.locator('#export-cancel').click()
  expect(page.locator('#export-status')).to_have_text('Export cancelled.')
  assert page.evaluate('window.cancellations')==1
  assert page.evaluate('Object.keys(window.jobs).length')==0
  page.locator('#export-download').click()
  page.locator('#back').click()
  # Progress and completion remain visible while browsing the library.
  expect(page.locator('#export-panel')).to_be_visible()
  expect(page.locator('#export-save')).to_be_visible(timeout=60000)
  expect(page.locator('#export-progress')).to_have_attribute('value','3')
  # A cancelled picker keeps the WAV ready rather than regenerating or deleting it.
  page.locator('#export-save').click()
  expect(page.locator('#export-status')).to_contain_text('Save cancelled.')
  page.locator('#export-save').click()
  expect(page.locator('#export-status')).to_have_text('Audio file saved.')
  job=page.evaluate('window.saved')
  requests=page.evaluate('window.requests')
  final_id=requests[-1]['id']; final_requests=[r for r in requests if r['id']==final_id]
  assert [r['index'] for r in final_requests]==[0,1,2],final_requests
  assert [r['text'] for r in final_requests]==sentences,final_requests
  assert all(r['voice'] for r in final_requests)
  assert job['rate']==24000 and job['complete']
  pcm=b''.join(base64.b64decode(chunk) for chunk in job['chunks'])
  samples=array.array('h');samples.frombytes(pcm)
  assert len(samples)>24000 and max(map(abs,samples))>300, (len(samples),max(map(abs,samples)))
  # The native Java unit test writes the production WAV header; verify real generated PCM is compatible.
  out=io.BytesIO()
  with wave.open(out,'wb') as w: w.setnchannels(1);w.setsampwidth(2);w.setframerate(job['rate']);w.writeframes(pcm)
  with wave.open(io.BytesIO(out.getvalue()),'rb') as w:
   assert w.getnframes()==len(samples) and w.getframerate()==24000
  assert job['title']=='Audio article' and page.evaluate('Object.keys(window.jobs).length')==0
  assert page.evaluate("JSON.parse(localStorage.getItem('reader.library'))[0]['index']")==0
  print(f"PASS: actual WASM full-article PCM ({len(samples)/24000:.2f} seconds); streaming progress, cancel/restart, library navigation, Save As cancellation/retry, listening position untouched")
  b.close()
finally:s.shutdown()
