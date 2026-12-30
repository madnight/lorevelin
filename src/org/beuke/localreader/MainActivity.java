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
    private volatile boolean closed=false;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        storage=new AtomicFile(new File(getFilesDir(),"library.json"));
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
                String file=path.substring(5);
                try {
                    String mime=file.endsWith(".html")?"text/html":file.endsWith(".css")?"text/css":file.endsWith(".mjs")||file.endsWith(".js")?"text/javascript":file.endsWith(".wasm")?"application/wasm":file.endsWith(".json")?"application/json":"application/octet-stream";
                    Map<String,String> headers=new HashMap<>();
                    headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");
                    headers.put("Content-Security-Policy","default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' data:; object-src 'none'; base-uri 'none'");
                    return new WebResourceResponse(mime,mime.startsWith("text/")?"UTF-8":null,200,"OK",headers,getAssets().open(file));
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
    @Override protected void onDestroy(){closed=true;web.removeJavascriptInterface("NativeReader");web.destroy();super.onDestroy();}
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
        @JavascriptInterface public void keepAwake(boolean awake){runOnUiThread(new Runnable(){public void run(){if(awake)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);}});}
    }
}
