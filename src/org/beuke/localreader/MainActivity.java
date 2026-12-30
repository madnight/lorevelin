package org.beuke.localreader;

import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.webkit.*;
import android.view.*;
import android.widget.FrameLayout;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String ORIGIN="https://appassets.androidplatform.net";
    private WebView web;
    private AtomicFile storage;
    private static final int EXPORT_CREATE_DOCUMENT=473;
    private WavExport audioExport;
    private NativeOrt nativeOrt;
    private BookFilePicker bookPicker;
    private String pendingExportSave;
    private boolean playbackAwake,exportAwake;
    private volatile boolean closed=false;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        storage=new AtomicFile(new File(getFilesDir(),"library.json"));
        bookPicker=new BookFilePicker(this,new BookFilePicker.Callback(){public void call(String script){MainActivity.this.call(script);}});
        try{nativeOrt=new NativeOrt(getAssets(),new File(getCacheDir(),"nano-ort"),(owner,request,result)->call("window.nanoOrtResponse("+JSONObject.quote(owner)+","+JSONObject.quote(request)+","+result.toString()+")"));}catch(IOException ignored){}
        try{audioExport=new WavExport(new File(getCacheDir(),"audio-exports"));}catch(IOException ignored){}
        web=new WebView(this);
        web.setBackgroundColor(0xff132b38);
        // Keep controls inside system insets, including Android 15 edge-to-edge.
        FrameLayout container=new FrameLayout(this);
        container.setBackgroundColor(0xff132b38);
        container.addView(web,new FrameLayout.LayoutParams(-1,-1));
        container.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener(){ public WindowInsets onApplyWindowInsets(View v, WindowInsets insets){
            v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            return insets;
        }});
        setContentView(container);
        container.requestApplyInsets();
        WebSettings settings=web.getSettings();
        settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(true);
        WebView.setWebContentsDebuggingEnabled(false);
        web.addJavascriptInterface(new Bridge(),"NativeReader");
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return !ORIGIN.equals(r.getUrl().getScheme()+"://"+r.getUrl().getHost());}
            @Override public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){
                android.net.Uri u=r.getUrl();
                String path=u.getPath();
                if(!"https".equals(u.getScheme())||!"appassets.androidplatform.net".equals(u.getHost())||path==null||!path.startsWith("/app/")||path.contains(".."))return denied();
                if(path.startsWith("/app/book-import/")&&bookPicker!=null){WebResourceResponse staged=bookPicker.intercept(path,r.getMethod());return staged==null?denied():staged;}
                String file=path.substring(5);
                try {
                    String mime=file.endsWith(".html")?"text/html":file.endsWith(".css")?"text/css":file.endsWith(".mjs")||file.endsWith(".js")?"text/javascript":file.endsWith(".wasm")?"application/wasm":file.endsWith(".json")?"application/json":"application/octet-stream";
                    Map<String,String> headers=new HashMap<>();
                    headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");
                    headers.put("Content-Security-Policy","default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'");
                    InputStream body=file.startsWith("nano-result/")&&nativeOrt!=null?nativeOrt.openOutput(file.substring("nano-result/".length())):getAssets().open(file);
                    return new WebResourceResponse(mime,mime.startsWith("text/")?"UTF-8":null,200,"OK",headers,body);
                }catch(IOException e){return denied();}
            }
            @Override public void onPageFinished(WebView w,String url){if(url.equals(ORIGIN+"/app/index.html")) share(getIntent());}
        });
        web.loadUrl(ORIGIN+"/app/index.html");
    }
    private WebResourceResponse denied(){return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);share(i);}
    void share(Intent i){if(i!=null&&Intent.ACTION_SEND.equals(i.getAction())){String t=i.getStringExtra(Intent.EXTRA_TEXT);i.setAction(null);if(t!=null)call("window.receiveShared("+JSONObject.quote(t)+")");}}
    void call(String js){runOnUiThread(new Runnable(){public void run(){if(!closed)web.evaluateJavascript(js,null);}});}
    @Override public void onBackPressed(){call("window.nativeBack()");}
    @Override protected void onPause(){super.onPause();call("window.persistPosition()");}
    @Override protected void onDestroy(){
        closed=true;if(bookPicker!=null)bookPicker.close();if(nativeOrt!=null)nativeOrt.close();if(audioExport!=null)try{audioExport.close();}catch(IOException ignored){}
        web.removeJavascriptInterface("NativeReader");web.destroy();super.onDestroy();
    }
    private void updateAwake(){
        if(playbackAwake||exportAwake)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void exportAwake(boolean awake){runOnUiThread(new Runnable(){public void run(){if(!closed){exportAwake=awake;updateAwake();}}});}
    private WavExport export()throws IOException{if(audioExport==null||closed)throw new IOException("Private export cache is unavailable");return audioExport;}
    private String error(Exception e){return e.getMessage()==null?"Audio export failed":e.getMessage();}
    private void exportResult(String token,String result,String detail){
        call("window.exportSaveResult("+JSONObject.quote(token)+","+JSONObject.quote(result)+","+JSONObject.quote(detail)+")");
    }
    private static String exportFilename(String title){
        String name=title==null?"":title.replaceAll("[^\\p{L}\\p{N}\\p{M} ._() -]","_").trim();
        if(name.isEmpty()||name.equals(".")||name.equals(".."))name="Article";
        if(name.length()>100)name=name.substring(0,100);
        return name+".wav";
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(bookPicker!=null&&bookPicker.onActivityResult(requestCode,resultCode,data))return;
        if(requestCode!=EXPORT_CREATE_DOCUMENT)return;
        final String token=pendingExportSave;pendingExportSave=null;
        if(token==null)return;
        if(resultCode!=RESULT_OK||data==null||data.getData()==null){exportResult(token,"cancelled","");return;}
        final android.net.Uri uri=data.getData();
        new Thread(new Runnable(){public void run(){
            try(InputStream in=export().openReady(token);OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new IOException("Could not open the selected destination");
                byte[] buffer=new byte[64*1024];int length;
                while((length=in.read(buffer))!=-1)out.write(buffer,0,length);
                out.flush();
            }catch(Exception e){exportResult(token,"error","Save failed. A partial target file may exist. "+error(e));return;}
            try{audioExport.cancel(token);}catch(IOException ignored){}
            exportResult(token,"saved","");
        }},"audio-export-save").start();
    }
    public final class Bridge{
        @JavascriptInterface public synchronized String load(){
            try{return new String(storage.readFully(),StandardCharsets.UTF_8);}catch(IOException e){return "[]";}
        }
        @JavascriptInterface public synchronized boolean save(String json){
            if(json.length()>15000000)return false;
            FileOutputStream out=null;try{out=storage.startWrite();out.write(json.getBytes(StandardCharsets.UTF_8));storage.finishWrite(out);return true;}
            catch(IOException e){if(out!=null)storage.failWrite(out);return false;}
        }
        @JavascriptInterface public void importUrl(String token,String url){
            new Thread(new Runnable(){public void run(){
                try{
                    ArticleExtractor.Article a=ArticleExtractor.fetch(url);
                    JSONObject j=new JSONObject();j.put("title",a.title);j.put("text",a.text);j.put("lang",a.lang);j.put("url",a.url);
                    call("window.importResult("+JSONObject.quote(token)+","+j.toString()+",null)");
                }catch(Exception e){call("window.importResult("+JSONObject.quote(token)+",null,"+JSONObject.quote(e.getMessage()==null?"Import failed":e.getMessage())+")");}
            }},"article-import").start();
        }
        @JavascriptInterface public void keepAwake(boolean awake){runOnUiThread(new Runnable(){public void run(){playbackAwake=awake;updateAwake();}});}
        @JavascriptInterface public void pickBook(String token){if(bookPicker!=null)bookPicker.choose(token);}
        @JavascriptInterface public void releaseBook(String token){if(bookPicker!=null)bookPicker.release(token);}
        @JavascriptInterface public boolean ortAvailable(){return nativeOrt!=null&&!closed;}
        @JavascriptInterface public void ortRequest(String owner,String request,String json){if(nativeOrt!=null)nativeOrt.request(owner,request,json);}
        @JavascriptInterface public void ortCancel(String owner){if(nativeOrt!=null)nativeOrt.cancel(owner);}
        @JavascriptInterface public String exportBegin(String token){
            try{export().begin(token);exportAwake(true);return "";}catch(Exception e){return error(e);}
        }
        @JavascriptInterface public String exportAppend(String token,int sampleRate,String encoded){
            try{
                if(encoded==null||encoded.length()>4*((WavExport.MAX_CHUNK_BYTES+2)/3))throw new IOException("Audio chunk exceeds size limit");
                export().append(token,sampleRate,java.util.Base64.getDecoder().decode(encoded));return "";
            }catch(Exception e){return error(e);}
        }
        @JavascriptInterface public String exportFinish(String token){
            try{export().finish(token);exportAwake(false);return "";}catch(Exception e){return error(e);}
        }
        @JavascriptInterface public String exportCancel(String token){
            try{export().cancel(token);exportAwake(false);return "";}catch(Exception e){return error(e);}
        }
        @JavascriptInterface public void exportChoose(final String token,final String title){
            runOnUiThread(new Runnable(){public void run(){
                if(closed)return;
                if(audioExport==null||!audioExport.isReady(token)){exportResult(token,"error","Audio conversion is not complete.");return;}
                if(pendingExportSave!=null){exportResult(token,"error","A Save As dialog is already open.");return;}
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("audio/wav");
                intent.putExtra(Intent.EXTRA_TITLE,exportFilename(title));
                pendingExportSave=token;
                try{startActivityForResult(intent,EXPORT_CREATE_DOCUMENT);}
                catch(Exception e){pendingExportSave=null;exportResult(token,"error","Could not open Save As: "+error(e));}
            }});
        }
    }
}
