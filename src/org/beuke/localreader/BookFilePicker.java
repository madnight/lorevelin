package org.beuke.localreader;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.WebResourceResponse;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/** Android SAF picker and one bounded, private staging file for the local parsers. */
public final class BookFilePicker implements Closeable {
    private static final int REQUEST = 0x4B01;
    public static final long MAX_BYTES = 64L*1024L*1024L;
    private static final String PREFIX = "/app/book-import/";
    private final Activity activity;
    private final File cache;
    public interface Callback {void call(String script);}
    private final Callback callback;
    private String current;
    private File staged;
    private String mime;
    private boolean closed;
    public BookFilePicker(Activity activity, Callback callback) {
        this.activity=activity; this.callback=callback; cache=activity.getCacheDir();
        // Remove abandoned previous-process cache copies after 24 hours.
        File[] old=cache.listFiles();
        if(old!=null)for(File f:old)if(f.getName().startsWith("book-stage-")&&System.currentTimeMillis()-f.lastModified()>24L*60*60*1000)f.delete();
    }
    private static boolean valid(String token){return token!=null&&token.matches("[a-zA-Z0-9._-]{8,100}");}
    private void notifyResult(String token, JSONObject data, String error) {
        callback.call("window.bookStageResult("+JSONObject.quote(token)+","+
            (data==null?"null":data.toString())+","+(error==null?"null":JSONObject.quote(error))+")");
    }
    public void choose(String token) {
        if(!valid(token))return;
        activity.runOnUiThread(new Runnable(){public void run(){
            synchronized(BookFilePicker.this) {
                if(closed)return;
                if(current!=null){notifyResult(token,null,"Another book import is still running.");return;}
                current=token;
            }
            try {
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/pdf","application/epub+zip","application/octet-stream"});
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivityForResult(intent,REQUEST);
            } catch(Exception e) {finishError(token,"Unable to open Android's file picker.");}
        }});
    }
    public boolean onActivityResult(int requestCode,int resultCode,Intent data) {
        if(requestCode!=REQUEST)return false;
        final String token;
        synchronized(this){token=current;}
        if(token==null)return true;
        final Uri uri=data==null?null:data.getData();
        if(resultCode!=Activity.RESULT_OK||uri==null){finishError(token,"Book selection cancelled.");return true;}
        if(!"content".equals(uri.getScheme())){finishError(token,"Please choose a local PDF or EPUB through the file picker.");return true;}
        new Thread(new Runnable(){public void run(){stage(token,uri);}},"book-stage").start();return true;
    }
    private boolean active(String token) {synchronized(this){return !closed&&token.equals(current);}}
    private void stage(String token,Uri uri) {
        File temp=null;
        try {
            if(!active(token))return;
            String name="Imported book";
            long known=-1;
            try(Cursor c=activity.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)) {
                if(c!=null&&c.moveToFirst()){
                    int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=c.getColumnIndex(OpenableColumns.SIZE);
                    if(n>=0&&!c.isNull(n))name=c.getString(n);if(s>=0&&!c.isNull(s))known=c.getLong(s);
                }
            }catch(RuntimeException ignored){}
            if(known>MAX_BYTES)throw new IOException("Book exceeds the 64 MiB input limit.");
            if(name==null||name.trim().isEmpty())name="Imported book";
            name=name.replaceAll("[\\p{Cntrl}]+"," ").trim();if(name.length()>200)name=name.substring(0,200);
            temp=File.createTempFile("book-stage-",".tmp",cache);
            byte[] buffer=new byte[64*1024];long bytes=0;
            try(InputStream in=activity.getContentResolver().openInputStream(uri);OutputStream out=new BufferedOutputStream(new FileOutputStream(temp))) {
                if(in==null)throw new IOException("Unable to read the selected file.");
                int read;
                while((read=in.read(buffer))!=-1) {
                    if(!active(token))return;
                    bytes+=read;if(bytes>MAX_BYTES)throw new IOException("Book exceeds the 64 MiB input limit.");
                    out.write(buffer,0,read);
                }
            }
            if(bytes<4)throw new IOException("Selected file is empty or invalid.");
            String format=detectFormat(temp);
            synchronized(this){
                if(!active(token))return;
                staged=temp;temp=null;mime=format.equals("PDF")?"application/pdf":"application/epub+zip";
            }
            JSONObject j=new JSONObject();j.put("title",name);j.put("format",format);j.put("bytes",bytes);
            j.put("url","https://appassets.androidplatform.net"+PREFIX+token);notifyResult(token,j,null);
        }catch(Exception e){finishError(token,e.getMessage()==null?"Unable to read the selected book.":e.getMessage());}
        finally{if(temp!=null)temp.delete();}
    }
    /** Identify file by signature, not by an untrusted extension or provider MIME. */
    static String detectFormat(File file)throws IOException{
        byte[] head=new byte[1024];int count;
        try(InputStream in=new FileInputStream(file)){count=in.read(head);}
        if(count>=4&&head[0]=='P'&&head[1]=='K'&&head[2]==3&&head[3]==4)return "EPUB";
        for(int i=0;i+5<=count;i++)if(head[i]=='%'&&head[i+1]=='P'&&head[i+2]=='D'&&head[i+3]=='F'&&head[i+4]=='-')return "PDF";
        throw new IOException("Only PDF and EPUB files are supported.");
    }
    public synchronized WebResourceResponse intercept(String path,String method) {
        if(closed||staged==null||!path.equals(PREFIX+current)||!"GET".equals(method))return null;
        try {
            Map<String,String> headers=new HashMap<>();
            headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");
            headers.put("Content-Length",Long.toString(staged.length()));
            return new WebResourceResponse(mime,null,200,"OK",headers,new FileInputStream(staged));
        }catch(IOException e){return null;}
    }
    private void finishError(String token,String message){
        boolean report=active(token);release(token);
        if(report)notifyResult(token,null,message);
    }
    public synchronized void release(String token){
        if(token==null||!token.equals(current))return;
        current=null;mime=null;if(staged!=null){staged.delete();staged=null;}
    }
    @Override public synchronized void close(){closed=true;release(current);}
}
