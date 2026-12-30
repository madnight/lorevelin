package org.beuke.localreader;

import java.io.*;

/** Single incremental mono PCM16 WAV export, staged only in the app's private cache. */
public final class WavExport implements Closeable {
    private static final long MAX_DATA = (0xffffffffL - 36) & ~1L;
    static final int MAX_CHUNK_BYTES = 128 * 1024;
    private static final long STALE_MS = 24L * 60 * 60 * 1000;
    private final File directory;
    private File file;
    private RandomAccessFile output;
    private String token;
    private int sampleRate;
    private long bytes;
    private boolean ready;

    public WavExport(File directory) throws IOException {
        this.directory=directory;
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create private export cache");
        // Crash leftovers, never another live export or user files.
        File[] old=directory.listFiles();
        if(old!=null)for(File f:old)if(f.isFile()&&f.getName().startsWith("wav-")&&f.getName().endsWith(".tmp")
                &&System.currentTimeMillis()-f.lastModified()>STALE_MS)f.delete();
    }
    public synchronized void begin(String id)throws IOException {
        if(id==null||!id.matches("[A-Za-z0-9._-]{1,128}"))throw new IOException("Invalid export ID");
        if(token!=null)throw new IOException("Another export is active. Cancel or save it first.");
        File candidate=File.createTempFile("wav-",".tmp",directory);
        try{
            output=new RandomAccessFile(candidate,"rw");
            output.setLength(44);output.seek(44);
            file=candidate;token=id;sampleRate=0;bytes=0;ready=false;
        }catch(IOException e){if(output!=null)try{output.close();}catch(IOException ignored){}output=null;candidate.delete();throw e;}
    }
    private void require(String id)throws IOException{
        if(token==null||!token.equals(id))throw new IOException("Export is no longer active");
    }
    public synchronized void append(String id,int rate,byte[] pcm)throws IOException {
        require(id);
        if(ready||output==null)throw new IOException("Export is already complete");
        if(rate<8000||rate>192000||(sampleRate!=0&&rate!=sampleRate))throw new IOException("Invalid or changing audio sample rate");
        if(pcm==null||pcm.length==0||(pcm.length&1)!=0||pcm.length>MAX_CHUNK_BYTES)throw new IOException("Invalid PCM16 audio chunk");
        if(bytes+pcm.length>MAX_DATA)throw new IOException("Audio export exceeds the WAV size limit (~4 GiB RIFF limit).");
        if(directory.getUsableSpace()<16L*1024*1024+pcm.length)throw new IOException("Not enough private cache storage for audio export");
        output.write(pcm);bytes+=pcm.length;sampleRate=rate;
    }
    private void ascii(String value)throws IOException{output.writeBytes(value);}
    private void le16(int n)throws IOException{output.write(n&255);output.write((n>>>8)&255);}
    private void le32(long n)throws IOException{for(int i=0;i<4;i++)output.write((int)(n>>>(8*i))&255);}
    public synchronized void finish(String id)throws IOException {
        require(id);
        if(ready||output==null||bytes==0)throw new IOException("No complete audio to export");
        output.seek(0);
        ascii("RIFF");le32(36+bytes);ascii("WAVE");ascii("fmt ");le32(16);
        le16(1);le16(1);le32(sampleRate);le32(sampleRate*2L);le16(2);le16(16);
        ascii("data");le32(bytes);
        output.close();output=null;ready=true;
    }
    public synchronized boolean isReady(String id){return token!=null&&token.equals(id)&&ready;}
    /** Open under the lock. Copying is outside it; cancelling never blocks on a provider. */
    public synchronized InputStream openReady(String id)throws IOException{
        require(id);if(!ready)throw new IOException("Audio conversion is not complete");
        return new BufferedInputStream(new FileInputStream(file));
    }
    public synchronized void cancel(String id)throws IOException{
        require(id);clear();
    }
    private void clear()throws IOException {
        try{if(output!=null)output.close();}finally{
            output=null;if(file!=null)file.delete();file=null;token=null;ready=false;sampleRate=0;bytes=0;
        }
    }
    @Override public synchronized void close()throws IOException{clear();}
}
