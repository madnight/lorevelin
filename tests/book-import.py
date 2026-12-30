"""Generate entirely synthetic fixtures; exercise actual offline PDF/EPUB/OCR in Firefox."""
from pathlib import Path
from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
from functools import partial
from threading import Thread
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED
from PIL import Image,ImageDraw,ImageFont
from reportlab.pdfgen import canvas
from reportlab.lib.utils import ImageReader
from playwright.sync_api import sync_playwright,expect
import shutil,json,os

root=Path(__file__).resolve().parents[1]
def fixture_epub(path,invalid=False):
    with ZipFile(path,'w') as z:
        z.writestr('mimetype','application/epub+zip',compress_type=ZIP_STORED)
        z.writestr('META-INF/container.xml','<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',compress_type=ZIP_DEFLATED)
        z.writestr('OPS/package.opf','''<package xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Fixture title</dc:title><dc:language>de</dc:language></metadata><manifest><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/><item id="one" href="first%20chapter.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="one"/><itemref idref="nav" linear="no"/><itemref idref="two"/></spine></package>''')
        z.writestr('OPS/two.xhtml','<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Second chapter follows the first.</p></body></html>')
        z.writestr('OPS/first chapter.xhtml','<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>First chapter</h1><p>Dies ist ein Test.</p><script>NEVERREADTHIS</script><nav>SKIPNAVIGATION</nav><p>First paragraph continues.</p></body></html>')
        z.writestr('OPS/nav.xhtml','<html><body>NEVERREADNAV</body></html>')
        if invalid:z.writestr('../escape.xhtml','unsafe')
def fixture_pdf(path):
    c=canvas.Canvas(str(path),pagesize=(612,792));c.setTitle('Synthetic mixed PDF')
    c.setFont('Helvetica',18);c.drawString(55,700,'Embedded text is selected before OCR.');c.drawString(55,665,'This is a genuine PDF text layer.');c.showPage()
    # Synthetic scanned pages are raster images, not text layers.
    fontpath='/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf'
    font=ImageFont.truetype(fontpath,46)
    for lines in [('Offline optical character recognition','The quick brown fox jumps over the lazy dog.'),('Guten Morgen, Deutschland!','Über sieben Brücken gehen wir heute.')]:
        im=Image.new('RGB',(1400,600),'white');d=ImageDraw.Draw(im)
        for i,line in enumerate(lines):d.text((55,75+i*110),line,font=font,fill='black')
        c.drawImage(ImageReader(im),35,430,width=542,height=232);c.showPage()
    c.save()

class Handler(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header('Content-Security-Policy',"default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'")
        super().end_headers()

with TemporaryDirectory() as tmp:
    path=Path(tmp);(path/'assets').symlink_to(root/'assets',target_is_directory=True)
    (path/'index.html').write_text('<!doctype html><title>Synthetic fixture runner</title>')
    fixture_epub(path/'book.epub');fixture_epub(path/'invalid.epub',True);fixture_pdf(path/'book.pdf')
    s=ThreadingHTTPServer(('127.0.0.1',0),partial(Handler,directory=path))
    Thread(target=s.serve_forever,daemon=True).start()
    try:
        with sync_playwright() as p:
            executable=os.environ.get('CHROMIUM_EXECUTABLE')
            b=p.chromium.launch(executable_path=executable,args=['--no-sandbox']) if executable else p.firefox.launch()
            page=b.new_page()
            page.on('console',lambda m:print('CONSOLE',m.type,m.text,flush=True) if m.type in ('error','warning') else None)
            page.on('pageerror',lambda e:print('PAGE ERROR',e,flush=True))
            base=f'http://127.0.0.1:{s.server_port}'
            external=[]
            page.route('**/*',lambda route:route.continue_() if route.request.url.startswith(base+'/') else (external.append(route.request.url),route.abort()))
            page.goto(base+'/index.html')
            result=page.evaluate("""async()=>{const m=await import('/assets/book-import.mjs'),events=[];const epub=await m.extractEpub(await(await fetch('/book.epub')).blob(),{progress:p=>events.push(p)});let error='';try{await m.extractEpub(await(await fetch('/invalid.epub')).blob())}catch(e){error=e.message}let cancelled='';const signal=new AbortController();signal.abort();try{await m.extractEpub(new Blob(['bad']),{signal:signal.signal})}catch(e){cancelled=e.name}return{epub,events,error,cancelled}}""")
            epub=result['epub'];print('EPUB',json.dumps(result,ensure_ascii=False),flush=True)
            assert epub['title']=='Fixture title' and epub['lang']=='de' and epub['fileType']=='EPUB'
            assert epub['text'].index('First chapter')<epub['text'].index('Second chapter')
            assert 'NEVERREAD' not in epub['text'] and 'SKIPNAVIGATION' not in epub['text']
            assert 'unsafe' in result['error'].lower() and result['cancelled']=='AbortError'
            result=page.evaluate("""async()=>{const m=await import('/assets/book-import.mjs'),events=[];const pdf=await m.extractPdf(await(await fetch('/book.pdf')).blob(),{progress:p=>events.push(p)});return{pdf,events}}""")
            pdf=result['pdf'];print('PDF',json.dumps(result,ensure_ascii=False),flush=True)
            assert pdf['title']=='Synthetic mixed PDF'
            assert 'Embedded text is selected before OCR.' in pdf['text']
            assert 'quick brown fox' in pdf['text'].lower()
            assert 'guten morgen, deutschland' in pdf['text'].lower()
            assert 'sieben brücken' in pdf['text'].lower() and ('über' in pdf['text'].lower() or 'uber' in pdf['text'].lower())
            assert pdf['ocrPages']==2 and not pdf['warnings'],pdf
            assert not any(e['stage']=='ocr' and e['done']==0 for e in result['events'])
            assert not external,external
            print('PASS: offline ZIP/spine order, markup filtering, malformed archive, cancellation, PDF text-first, real English + German local Tesseract OCR, no network requests',flush=True)
            # Exercise the actual Add dialog, persistence, staging callback and release
            # against the same Android synthetic HTTPS origin (only SAF is simulated).
            import mimetypes
            ui=b.new_page()
            ui.add_init_script("""window.fixture='book.epub';window.released=[];window.NativeReader={
              load(){return localStorage.getItem('reader.library')||'[]'},
              save(json){localStorage.setItem('reader.library',json);return true},
              keepAwake(){},
              pickBook(token){const chosen=window.fixture;setTimeout(async()=>{
                if(chosen==='cancel')return;
                const f=await fetch('https://appassets.androidplatform.net/app/_fixtures/'+chosen);
                const bytes=(await f.blob()).size;
                window.selectedToken=token;window.bookStageResult(token,{title:chosen,format:chosen.endsWith('.pdf')?'PDF':'EPUB',bytes,url:'https://appassets.androidplatform.net/app/book-import/'+token},null);
              },30)},
              releaseBook(token){window.released.push(token)}
            }""")
            csp="default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'"
            def mock_android(route):
                url=route.request.url
                origin='https://appassets.androidplatform.net/app/'
                if not url.startswith(origin):external.append(url);route.abort();return
                asset=url[len(origin):]
                if asset.startswith('_fixtures/'): f=path/asset[len('_fixtures/'):]
                elif asset.startswith('book-import/'): f=path/'book.epub'
                else: f=root/'assets'/asset
                if not f.is_file():route.fulfill(status=404,body='not found');return
                mime='text/javascript' if f.suffix in ('.js','.mjs') else ('application/wasm' if f.suffix=='.wasm' else (mimetypes.guess_type(str(f))[0] or 'application/octet-stream'))
                route.fulfill(status=200,body=f.read_bytes(),headers={'Content-Type':mime,'Content-Security-Policy':csp,'Cache-Control':'no-store'})
            ui.route('**/*',mock_android)
            ui.goto('https://appassets.androidplatform.net/app/index.html')
            ui.locator('#empty-add').click();ui.locator('#book-tab').click();ui.locator('#choose-book').click()
            expect(ui.locator("#reader-title")).to_have_text("Fixture title",timeout=30000)
            data=ui.evaluate("JSON.parse(localStorage.getItem('reader.library'))")
            assert len(data)==1 and data[0]['fileType']=='EPUB' and data[0]['lang']=='de' and ui.evaluate('window.released.length')==1
            ui.reload();ui.locator('.card').first.click();assert ui.locator('#reader-title').inner_text()=='Fixture title'
            ui.locator('#back').click();ui.locator('#add').click();ui.locator('#book-tab').click();ui.evaluate("window.fixture='cancel'");ui.locator('#choose-book').click();ui.locator('#cancel-book').click()
            assert 'cancelled' in ui.locator('#import-status').inner_text().lower()
            assert len(ui.evaluate("JSON.parse(localStorage.getItem('reader.library'))"))==1
            assert not external,external
            print('PASS: book Add dialog, simulated SAF staging + release, native-library persistence model, cancellation',flush=True)
            b.close()
    finally:s.shutdown()
