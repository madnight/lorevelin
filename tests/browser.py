from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
from functools import partial
from threading import Thread
from pathlib import Path
from playwright.sync_api import sync_playwright,expect
import time, json, os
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
  b=p.chromium.launch(executable_path=executable, args=["--no-sandbox"]) if executable else p.firefox.launch()
  page=b.new_page(viewport={'width':430,'height':880},device_scale_factor=1)
  page.on('pageerror',lambda e: print('PAGE ERROR',e))
  # The host has no usable audio device. Keep actual WASM synthesis in the
  # browser worker; substitute only the output clock and device-facing node.
  page.add_init_script("""(() => {
    window.pcmPeak=0;
    class Clock {
      constructor(){this.t=0;this.started=0;this.running=false;this.destination={};}
      get currentTime(){return this.t+(this.running?(performance.now()-this.started)/1000:0)}
      async resume(){if(!this.running){this.started=performance.now();this.running=true}}
      async suspend(){this.t=this.currentTime;this.running=false}
      createBuffer(c,n,r){return {duration:n/r,copyToChannel(pcm){let peak=0;for(let i=0;i<pcm.length;i++)peak=Math.max(peak,Math.abs(pcm[i]));window.pcmPeak=Math.max(window.pcmPeak,peak)}}}
      createBufferSource(){let timer;const clock=this;return {buffer:null,onended:null,connect(){},disconnect(){},start(at,offset){timer=setInterval(()=>{if(clock.currentTime>=at+this.buffer.duration-offset){clearInterval(timer);this.onended?.()}},20)},stop(){clearInterval(timer)}}}
    }
    window.AudioContext=Clock;
  })()""")
  page.goto(f'http://127.0.0.1:{s.server_port}/index.html')
  page.locator('#empty-add').click();page.locator('#text-tab').click();page.locator('#title').fill('Test article')
  page.locator('#paste').fill('General relativity describes the geometry of spacetime. It is an important scientific theory. This sentence is another example.\n\nHere is a final paragraph.')
  page.locator('#save').click()
  assert page.locator('#reader-title').inner_text()=='Test article'
  page.locator('#play').click()
  expect(page.locator('#player-status')).to_have_text('Playing offline',timeout=20000)
  page.wait_for_timeout(1600)
  page.locator('#play').click()
  expect(page.locator('#player-status')).to_have_text('Paused')
  data=page.evaluate("JSON.parse(localStorage.getItem('reader.library'))")[0]
  assert data['fraction']>0 or data['index']>0,data
  assert page.evaluate('window.pcmPeak')>.01
  print('PAUSE saved',data['index'],data['fraction'],'PCM peak',page.evaluate('window.pcmPeak'))
  page.screenshot(path=str(root/'dist/playback.png'))
  page.locator('#seek').evaluate("(slider)=>{slider.value=600;slider.dispatchEvent(new Event('input'));slider.dispatchEvent(new Event('change'));}")
  expect(page.locator('#progress-label')).to_have_text('60% listened')
  assert page.evaluate("JSON.parse(localStorage.getItem('reader.library'))")[0]['index']>=1
  page.reload()
  page.get_by_role('button',name='Test article',exact=False).click()
  assert 'Resume' in page.locator('#play').inner_text()
  page.locator('#play').click();expect(page.locator('#player-status')).to_have_text('Playing offline',timeout=20000)
  page.locator('#next').click();expect(page.locator('#player-status')).to_have_text('Playing offline',timeout=20000)
  page.locator('#mark').click()
  assert page.locator('#progress-label').inner_text()=='Completed'
  page.locator('#back').click();page.locator('#add').click();page.locator('#text-tab').click();page.locator('#title').fill('Second article');page.locator('#paste').fill('Another separate article to keep in the library.');page.locator('#save').click();page.locator('#back').click()
  assert page.locator('.card').count()==2
  page.screenshot(path=str(root/'dist/library.png'))
  page.locator('[data-filter=complete]').click()
  assert page.locator('.card').count()==1
  assert 'Test article' in page.locator('.card').inner_text()
  page.locator('[data-filter=active]').click()
  assert page.locator('.card').count()==1
  assert 'Second article' in page.locator('.card').inner_text()
  page.locator('[data-filter=all]').click()
  assert page.locator('.card').count()==2
  page.get_by_role('button',name='Second article',exact=False).click()
  page.once('dialog',lambda dialog:dialog.accept())
  page.locator('#delete').click();assert page.locator('.card').count()==1
  page.reload();assert page.locator('.card').count()==1
  print('PASS: add, actual offline WASM non-silent PCM (simulated audio output clock), pause, reopen, resume, next, complete, multiple articles, delete, persistence')
  b.close()
finally:s.shutdown()
