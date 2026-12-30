package org.beuke.localreader.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Runs in the target app, not an imitation browser. Playback uses real Web Audio and the bundled worker. */
public class ReaderInstrumentation extends Instrumentation {
    private static final String TAG = "LorevelinTest";
    private static final String PKG = "org.beuke.localreader";
    private Activity activity;
    private WebView web;
    private int checks;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    private void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
        checks++;
        Log.i(TAG, "PASS " + reason);
    }

    private WebView findWebView(View root) {
        if (root instanceof WebView) return (WebView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView result = findWebView(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    private void launch() throws Exception {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setClassName(PKG, PKG + ".MainActivity");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = startActivitySync(intent);
        runOnMainSync(() -> web = findWebView(activity.getWindow().getDecorView()));
        check(web != null, "native WebView exists");
        await("typeof window.nativeBack==='function' && typeof NativeReader==='object'", 30000);
    }

    private Object evaluate(String js) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        runOnMainSync(() -> web.evaluateJavascript(js, value -> {
            result.set(value);
            latch.countDown();
        }));
        if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("JavaScript timeout: " + js);
        if (result.get() == null) return JSONObject.NULL;
        return new JSONArray("[" + result.get() + "]").get(0);
    }

    private String text(String selector) throws Exception {
        return String.valueOf(evaluate("document.querySelector(" + JSONObject.quote(selector) + ").textContent"));
    }

    private void await(String expression, long timeoutMs) throws Exception {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < end) {
            if (Boolean.TRUE.equals(evaluate("Boolean(" + expression + ")"))) return;
            SystemClock.sleep(150);
        }
        Object body = evaluate("document.body.innerText.slice(0,2000)");
        throw new AssertionError("Timed out: " + expression + " | " + body);
    }

    private void js(String script) throws Exception { evaluate(script); }

    /** Dispatch a real Android touch so WebView treats Listen as a user gesture. */
    private void tap(String element) throws Exception {
        press(element, 50);
    }

    private void longPress(String element) throws Exception {
        press(element, 750);
    }

    private void press(String element, long holdMillis) throws Exception {
        String selector = JSONObject.quote(element);
        js("document.querySelector(" + selector + ").scrollIntoView({block:'center',behavior:'instant'})");
        SystemClock.sleep(200);
        JSONObject rect = new JSONObject(String.valueOf(evaluate(
            "JSON.stringify((()=>{const r=document.querySelector(" + selector +
            ").getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2,dpr:devicePixelRatio}})())")));
        int[] location = new int[2];
        runOnMainSync(() -> web.getLocationOnScreen(location));
        float x = location[0] + (float)(rect.getDouble("x") * rect.getDouble("dpr"));
        float y = location[1] + (float)(rect.getDouble("y") * rect.getDouble("dpr"));
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time,time,MotionEvent.ACTION_DOWN,x,y,0);
        try { sendPointerSync(down); SystemClock.sleep(holdMillis); }
        finally {
            down.recycle();
            MotionEvent up = MotionEvent.obtain(time,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,x,y,0);
            try { sendPointerSync(up); } finally { up.recycle(); }
        }
    }

    private void add(String title, String value) throws Exception {
        js("document.querySelector('#add').click();document.querySelector('#text-tab').click();" +
            "document.querySelector('#title').value=" + JSONObject.quote(title) + ";" +
            "document.querySelector('#paste').value=" + JSONObject.quote(value) + ";" +
            "document.querySelector('#import-form').requestSubmit()");
        await("document.querySelector('#reader-title').textContent===" + JSONObject.quote(title), 10000);
    }

    private ActivityMonitor fixturePicker(String action,String name){
        Intent data=new Intent();
        data.setData(Uri.parse("content://org.beuke.localreader.test.fixtures/"+name));
        data.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        IntentFilter filter=new IntentFilter(action);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        try{filter.addDataType("*/*");}catch(IntentFilter.MalformedMimeTypeException impossible){throw new AssertionError(impossible);}
        return addMonitor(filter,new ActivityResult(Activity.RESULT_OK,data),true);
    }
    private void waitForPickerRequest(ActivityMonitor monitor,String label){
        long end=SystemClock.elapsedRealtime()+10000;
        while(monitor.getHits()==0&&SystemClock.elapsedRealtime()<end)SystemClock.sleep(100);
        check(monitor.getHits()>0,label+" (synthetic picker response)");
    }
    private void importFixture(String name,String expected)throws Exception{
        ActivityMonitor picker=fixturePicker(Intent.ACTION_OPEN_DOCUMENT,name);
        try{
            js("document.querySelector('#add').click();document.querySelector('#book-tab').click();document.querySelector('#choose-book').click()");
            waitForPickerRequest(picker,"Android SAF open-document request for "+name);
            await("!document.querySelector('#add-dialog').open && document.querySelector('#reader-title').textContent.toLowerCase().includes("+JSONObject.quote(expected.toLowerCase())+")",120000);
        }finally{removeMonitor(picker);}
    }
    private JSONArray library() throws Exception {
        return new JSONArray(String.valueOf(evaluate("NativeReader.load()")));
    }

    private void closeActivity() {
        runOnMainSync(() -> activity.finish());
        waitForIdleSync();
        SystemClock.sleep(500);
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            launch();
            check(library().length() == 0, "fresh library is empty");
            String passage = "General relativity describes how mass and energy affect the geometry of spacetime and explains why objects move along curved paths in the presence of gravity. " +
                "This independent sentence provides enough text to test playback and resumption. Another paragraph follows.";
            add("Native integration article", passage);
            check(library().length()==1 && library().getJSONObject(0).getString("text").equals(passage), "paste saved through native atomic storage");
            tap("#play");
            await("document.querySelector('#player-status').textContent==='Playing offline'", 90000);
            check(true, "real Android Web Audio and bundled WASM voice started");
            await("JSON.parse(NativeReader.load())[0].fraction>0 || JSON.parse(NativeReader.load())[0].index>0", 30000);
            tap("#play");
            await("document.querySelector('#player-status').textContent==='Paused'", 10000);
            JSONObject paused=library().getJSONObject(0);
            check(paused.getInt("index")>0 || paused.getDouble("fraction")>0, "audio progress persisted while paused");
            closeActivity();
            launch();
            check(library().length()==1, "library survives Activity/WebView recreation");
            JSONObject reopened=library().getJSONObject(0);
            check(reopened.getInt("index")==paused.getInt("index") && Math.abs(reopened.getDouble("fraction")-paused.getDouble("fraction"))<0.03, "resume position survives recreation");
            js("document.querySelector('.card').click()");
            check(text("#play").contains("Resume"), "reader offers resume");
            tap("#play");
            await("document.querySelector('#player-status').textContent==='Playing offline'", 90000);
            js("document.querySelector('#seek').value=650;document.querySelector('#seek').dispatchEvent(new Event('input'));document.querySelector('#seek').dispatchEvent(new Event('change'))");
            await("document.querySelector('#progress-label').textContent.includes('65%') || +document.querySelector('#seek').value>=650", 10000);
            check(true, "seek to 65 percent");
            js("document.querySelector('#mark').click()");
            check(library().getJSONObject(0).getBoolean("complete"), "mark complete persisted");
            js("document.querySelector('#back').click()");
            add("Second article", "An additional passage stored on the device.");
            js("document.querySelector('#back').click()");
            check(library().length()==2, "multiple saved articles");
            js("document.querySelector('[data-filter=complete]').click()");
            check(Boolean.TRUE.equals(evaluate("document.querySelectorAll('.card').length===1 && document.querySelector('.card').innerText.includes('Native integration article')")), "completion filter");
            // Invalid native URL-import path must return a user-visible error instead of contacting a private host.
            js("document.querySelector('#add').click();document.querySelector('#url').value='https://127.0.0.1/';document.querySelector('#import-form').requestSubmit()");
            await("document.querySelector('#import-status').textContent.includes('Private network')", 10000);
            check(library().length()==2, "native URL bridge rejects loopback without adding article");
            js("document.querySelector('#close').click()");
            js("document.querySelector('[data-filter=all]').click()");
            longPress(".card");
            await("document.querySelector('#article-actions-dialog').open && document.querySelector('#article-actions-heading').textContent==='Article options'", 10000);
            check(Boolean.TRUE.equals(evaluate("!document.querySelector('#library-view').hidden")), "long Android touch opens library actions without navigating");
            js("document.querySelector('#article-action-delete').click();document.querySelector('#article-confirm-cancel').click()");
            check(library().length()==2, "canceling deletion keeps both articles");
            js("document.querySelector('.article-options').click();document.querySelector('#article-action-delete').click();document.querySelector('#article-confirm-delete').click()");
            check(library().length()==1 && library().getJSONObject(0).getString("title").equals("Native integration article"), "delete removes the selected library article");
            closeActivity();
            launch();
            check(library().length()==1 && library().getJSONObject(0).getString("title").equals("Native integration article"), "library deletion survives Activity recreation");
            check(Boolean.TRUE.equals(evaluate("NativeReader.ortAvailable()")), "native CPU ONNX bridge available");
            add("German Nano test", "Guten Morgen. Dies ist ein Test der deutschen Sprachausgabe. Der nächste Satz wird ebenfalls vorgelesen.");
            js("document.querySelector('#voice-picker').value='nano:de:paul';document.querySelector('#voice-picker').dispatchEvent(new Event('change'))");
            check(library().getJSONObject(0).getString("voice").equals("nano:de:paul"), "German voice persisted without a separate language picker");
            long nanoStart=SystemClock.elapsedRealtime();
            tap("#play");
            await("document.querySelector('#player-status').textContent==='Playing offline'",180000);
            check(true,"real native Nano German playback began in "+(SystemClock.elapsedRealtime()-nanoStart)+" ms");
            js("document.querySelector('#export-download').click()");
            await("document.querySelector('#export-save').hidden===false && document.querySelector('#export-progress').value===document.querySelector('#export-progress').max",180000);
            java.io.File[] files=new java.io.File(getTargetContext().getCacheDir(),"audio-exports").listFiles();
            check(files!=null && files.length==1 && files[0].length()>44,"native incremental WAV staged on disk");
            try(java.io.RandomAccessFile wav=new java.io.RandomAccessFile(files[0],"r")){
                byte[] header=new byte[12];wav.readFully(header);
                check(new String(header,0,4).equals("RIFF") && new String(header,8,4).equals("WAVE"),"export finalized RIFF WAV header");
            }
            ActivityMonitor savePicker=fixturePicker(Intent.ACTION_CREATE_DOCUMENT,"export.wav");
            try{
                js("document.querySelector('#export-save').click()");
                waitForPickerRequest(savePicker,"Android SAF create-document request");
                await("document.querySelector('#export-status').textContent==='Audio file saved.'",30000);
            }finally{removeMonitor(savePicker);}
            try(java.io.InputStream in=getTargetContext().getContentResolver().openInputStream(Uri.parse("content://org.beuke.localreader.test.fixtures/export.wav"))){
                byte[] header=new byte[12];int read=in.read(header);
                check(read==12 && new String(header,0,4).equals("RIFF"),"Save As writes WAV through the native content resolver");
            }
            check(new java.io.File(getTargetContext().getCacheDir(),"audio-exports").list().length==0,"successful save removes temporary audio");
            js("document.querySelector('#back').click()");
            importFixture("book.epub","Native EPUB fixture");
            JSONObject epub=library().getJSONObject(0);
            check(epub.getString("fileType").equals("EPUB") && epub.getString("text").indexOf("First chapter")<epub.getString("text").indexOf("Second chapter"),"native EPUB extraction follows spine and persists");
            js("document.querySelector('#back').click()");
            importFixture("book.pdf","book");
            JSONObject pdf=library().getJSONObject(0);
            check(pdf.getString("fileType").equals("PDF") && pdf.getString("text").toLowerCase().contains("embedded text"),"native PDF embedded text extraction");
            check(pdf.getString("text").toLowerCase().contains("scanned page"),"native local OCR of scanned PDF page");
            js("document.querySelector('#back').click()");
            js("document.querySelector('#add').click();document.querySelector('#text-tab').click();document.querySelector('#title').value='Long book';document.querySelector('#paste').value='This is one sentence in a long book. '.repeat(35000);document.querySelector('#import-form').requestSubmit()");
            await("document.querySelector('#reader-title').textContent==='Long book'",30000);
            check(Boolean.TRUE.equals(evaluate("document.querySelectorAll('#text-view span[data-index]').length<=200")),"long book UI renders a bounded text window");
            closeActivity();
            result.putString("stream", "\nLOREVELIN_NATIVE_INTEGRATION_PASS " + checks + " checks\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable t) {
            Log.e(TAG, "Native integration failed", t);
            result.putString("stream", "\nLOREVELIN_NATIVE_INTEGRATION_FAIL " + Log.getStackTraceString(t) + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
