package org.beuke.localreader;

import android.content.res.AssetManager;
import android.util.Base64;
import ai.onnxruntime.*;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;

/** Local CPU ONNX worker. One queue, only the active language, per-segment output files. */
final class NativeOrt implements Closeable {
    interface Callback { void reply(String owner, String request, JSONObject result); }
    private final AssetManager assets;
    private final File cache;
    private final Callback callback;
    private final ExecutorService queue=Executors.newSingleThreadExecutor();
    private final Map<String,SessionState> sessions=new HashMap<>();
    private final Set<String> cancelled=ConcurrentHashMap.newKeySet();
    private final Map<String,Output> outputs=new ConcurrentHashMap<>();
    private volatile boolean closed=false;
    private OrtEnvironment environment;
    private volatile OrtSession.RunOptions activeRun;
    private volatile String activeOwner;
    private static final long MODEL_CAP=40L*1024*1024, OUTPUT_CAP=16L*1024*1024;
    private static final class SessionState {
        final String owner;
        final OrtSession.SessionOptions options;
        final OrtSession session;
        SessionState(String owner,OrtSession.SessionOptions options,OrtSession session){this.owner=owner;this.options=options;this.session=session;}
        void close(){try{session.close();}catch(Exception ignored){}try{options.close();}catch(Exception ignored){}}
    }
    private static final class Output {
        final String owner;
        final File file;
        Output(String owner,File file){this.owner=owner;this.file=file;}
    }
    NativeOrt(AssetManager assets,File cache,Callback callback)throws IOException{
        this.assets=assets;this.cache=new File(cache,UUID.randomUUID().toString());this.callback=callback;
        if(!this.cache.isDirectory()&&!this.cache.mkdirs())throw new IOException("Cannot create inference cache");
        File[] old=cache.listFiles();if(old!=null)for(File f:old)if(f.isDirectory()&&!f.equals(this.cache)&&System.currentTimeMillis()-f.lastModified()>24L*60*60*1000){File[] stale=f.listFiles();if(stale!=null)for(File child:stale)if(child.isFile())child.delete();f.delete();}
    }
    private boolean token(String s){return s!=null&&s.matches("[A-Za-z0-9._-]{1,128}");}
    void request(String owner,String request,String json){
        if(closed||!token(owner)||!token(request)||json==null||json.length()>1024*1024)return;
        queue.execute(()->{
            if(closed||cancelled.contains(owner))return;
            JSONObject response;
            try{response=execute(owner,new JSONObject(json));}
            catch(Throwable error){response=new JSONObject();try{response.put("error",error.getMessage()==null?"Native ONNX inference failed":error.getMessage());}catch(JSONException ignored){}}
            if(!closed&&!cancelled.contains(owner))callback.reply(owner,request,response);
        });
    }
    private OrtEnvironment env(){if(environment==null)environment=OrtEnvironment.getEnvironment();return environment;}
    private String sessionKey(String owner,String id){return owner+":"+id;}
    private JSONObject execute(String owner,JSONObject req)throws Exception{
        String op=req.getString("op");
        if("create".equals(op))return create(owner,req.getString("path"));
        if("release".equals(op)){closeSession(sessionKey(owner,req.getString("session")));return new JSONObject();}
        if("drop".equals(op)){deleteOutput(owner,req.getString("file"));return new JSONObject();}
        if("run".equals(op))return run(owner,req.getString("session"),req.getJSONObject("feeds"));
        throw new IOException("Invalid ONNX request");
    }
    private JSONObject create(String owner,String path)throws Exception{
        if(!path.matches("nano/(model/kitten_tts_2_nano_(en|de|es|it|pt|ru|hi|fr)_int4\\.onnx|text/en/spacy-tagger\\.onnx)"))throw new IOException("Only bundled Nano ONNX models can be opened");
        if(sessions.size()>=2)throw new IOException("At most two Nano model sessions may be active");
        File model=File.createTempFile("model-",".onnx",cache);
        OrtSession.SessionOptions options=new OrtSession.SessionOptions();
        boolean registered=false;
        try{
            try(InputStream in=assets.open(path);OutputStream out=new FileOutputStream(model)){
                byte[] buffer=new byte[64*1024];long total=0;int n;
                while((n=in.read(buffer))!=-1){total+=n;if(total>MODEL_CAP)throw new IOException("Model exceeds size limit");out.write(buffer,0,n);}
            }
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setIntraOpNumThreads(Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors())));
            options.setInterOpNumThreads(1);
            long started=android.os.SystemClock.elapsedRealtime();
            OrtSession session=env().createSession(model.getAbsolutePath(),options);
            android.util.Log.i("LorevelinOrt","CPU model open "+path+" in "+(android.os.SystemClock.elapsedRealtime()-started)+" ms");
            String id=UUID.randomUUID().toString();
            sessions.put(sessionKey(owner,id),new SessionState(owner,options,session));registered=true;
            JSONArray names=new JSONArray();for(String n:session.getOutputNames())names.put(n);
            return new JSONObject().put("session",id).put("outputNames",names);
        }finally{
            model.delete();
            if(!registered)try{options.close();}catch(Exception ignored){}
        }
    }
    private OnnxTensor tensor(JSONObject data)throws Exception{
        String type=data.getString("type"),encoded=data.getString("data");
        if(encoded.length()>512*1024)throw new IOException("Tensor input too large");
        JSONArray dims=data.getJSONArray("dims");
        if(dims.length()>6)throw new IOException("Tensor rank too large");
        long count=1;long[] shape=new long[dims.length()];
        for(int i=0;i<shape.length;i++){long n=dims.getLong(i);if(n<1||n>65536||count>65536/n)throw new IOException("Tensor shape too large");shape[i]=n;count*=n;}
        int size=type.equals("int64")?8:4;
        byte[] raw=Base64.decode(encoded,Base64.DEFAULT);
        if(raw.length!=count*size)throw new IOException("Tensor byte count mismatch");
        ByteBuffer b=ByteBuffer.allocateDirect(raw.length).order(ByteOrder.LITTLE_ENDIAN);b.put(raw);b.flip();
        if("float32".equals(type))return OnnxTensor.createTensor(env(),b.asFloatBuffer(),shape);
        if("int64".equals(type))return OnnxTensor.createTensor(env(),b.asLongBuffer(),shape);
        if("int32".equals(type))return OnnxTensor.createTensor(env(),b.asIntBuffer(),shape);
        throw new IOException("Unsupported ONNX input type");
    }
    private JSONObject run(String owner,String id,JSONObject input)throws Exception{
        SessionState state=sessions.get(sessionKey(owner,id));
        if(state==null)throw new IOException("ONNX session no longer active");
        Map<String,OnnxTensor> feeds=new LinkedHashMap<>();
        List<String> generated=new ArrayList<>();
        try{
            Iterator<String> keys=input.keys();
            while(keys.hasNext()){String k=keys.next();if(feeds.size()>=8)throw new IOException("Too many inputs");feeds.put(k,tensor(input.getJSONObject(k)));}
            JSONObject outs=new JSONObject();
            long started=android.os.SystemClock.elapsedRealtime();
            try(OrtSession.RunOptions runOptions=new OrtSession.RunOptions()){
                activeOwner=owner;activeRun=runOptions;
                if(cancelled.contains(owner)||closed){activeRun=null;activeOwner=null;throw new IOException("Inference cancelled");}
                try(OrtSession.Result result=state.session.run(feeds,runOptions)){
                android.util.Log.i("LorevelinOrt","CPU inference in "+(android.os.SystemClock.elapsedRealtime()-started)+" ms");
                long sum=0;
                for(Map.Entry<String,OnnxValue> entry:result){
                    if(cancelled.contains(owner)||closed)throw new IOException("Inference cancelled");
                    if(!(entry.getValue() instanceof OnnxTensor))throw new IOException("Unexpected ONNX output");
                    OnnxTensor tensor=(OnnxTensor)entry.getValue();
                    TensorInfo info=tensor.getInfo();
                    String type;Buffer values;int size;
                    switch(info.type){
                        case FLOAT:type="float32";values=tensor.getFloatBuffer();size=4;break;
                        case INT64:type="int64";values=tensor.getLongBuffer();size=8;break;
                        case INT32:type="int32";values=tensor.getIntBuffer();size=4;break;
                        default:throw new IOException("Unsupported output type "+info.type);
                    }
                    int len=values.remaining();sum+=(long)len*size;
                    if(sum>OUTPUT_CAP)throw new IOException("Synthesized segment exceeds bounded output");
                    String fileId=UUID.randomUUID().toString();
                    File file=new File(cache,"out-"+fileId);
                    generated.add(fileId);outputs.put(fileId,new Output(owner,file));
                    try(OutputStream out=new BufferedOutputStream(new FileOutputStream(file))){
                        byte[] bytes=new byte[64*1024];ByteBuffer buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                        while(values.hasRemaining()){
                            buffer.clear();
                            while(values.hasRemaining()&&buffer.remaining()>=size){
                                if(values instanceof FloatBuffer)buffer.putFloat(((FloatBuffer)values).get());
                                else if(values instanceof LongBuffer)buffer.putLong(((LongBuffer)values).get());
                                else buffer.putInt(((IntBuffer)values).get());
                            }
                            out.write(bytes,0,buffer.position());
                        }
                    }
                    outs.put(entry.getKey(),new JSONObject().put("file",fileId).put("type",type).put("length",len));
                }
                }finally{activeRun=null;activeOwner=null;}
            }
            return new JSONObject().put("outputs",outs);
        }catch(Exception e){for(String f:generated)deleteOutput(owner,f);throw e;}
        finally{for(OnnxTensor t:feeds.values())try{t.close();}catch(Exception ignored){}}
    }
    /** A local request can only read a generated token, never an arbitrary path. */
    InputStream openOutput(String token)throws IOException{
        if(!token(token))throw new IOException("Invalid output token");
        Output out=outputs.get(token);if(out==null)throw new FileNotFoundException("No such inference output");
        return new BufferedInputStream(new FileInputStream(out.file));
    }
    private void closeSession(String key){SessionState state=sessions.remove(key);if(state!=null)state.close();}
    private void deleteOutput(String owner,String id){
        Output out=outputs.get(id);if(out!=null&&owner.equals(out.owner)&&outputs.remove(id,out))out.file.delete();
    }
    void cancel(String owner){
        if(!token(owner)||closed)return;
        cancelled.add(owner);
        if(owner.equals(activeOwner)){OrtSession.RunOptions run=activeRun;if(run!=null)try{run.setTerminate(true);}catch(Exception ignored){}}
        queue.execute(()->{
            for(String key:new ArrayList<>(sessions.keySet()))if(key.startsWith(owner+":"))closeSession(key);
            for(String id:new ArrayList<>(outputs.keySet()))deleteOutput(owner,id);
            cancelled.remove(owner);
        });
    }
    @Override public void close(){
        closed=true;
        OrtSession.RunOptions run=activeRun;if(run!=null)try{run.setTerminate(true);}catch(Exception ignored){}
        queue.execute(()->{
            for(String key:new ArrayList<>(sessions.keySet()))closeSession(key);
            for(Output o:outputs.values())o.file.delete();outputs.clear();cache.delete();
        });
        queue.shutdown();
    }
}
