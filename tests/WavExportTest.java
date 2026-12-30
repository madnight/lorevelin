package org.beuke.localreader;

import java.io.*;
import java.nio.file.*;
import java.nio.*;
import java.util.Arrays;

public final class WavExportTest {
    private static void check(boolean value,String what){if(!value)throw new AssertionError(what);}
    private interface Checked {void run()throws Exception;}
    private static void fails(Checked call)throws Exception{
        try{call.run();throw new AssertionError("Invalid operation succeeded");}catch(IOException expected){}
    }
    private static byte[] read(InputStream input)throws Exception{
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[128];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);return out.toByteArray();
        }
    }
    public static void main(String[] args)throws Exception{
        File directory=Files.createTempDirectory("wav-export-test-").toFile();
        try(WavExport export=new WavExport(directory)){
            fails(()->export.begin("../outside"));
            export.begin("one");fails(()->export.begin("other"));fails(()->export.finish("one"));
            fails(()->export.append("wrong",24000,new byte[]{1,2}));
            fails(()->export.append("one",24000,new byte[]{1}));
            fails(()->export.append("one",24000,new byte[WavExport.MAX_CHUNK_BYTES+2]));
            fails(()->export.openReady("one"));
            export.append("one",24000,new byte[]{0,0,(byte)255,127});
            fails(()->export.append("one",22050,new byte[]{0,0}));
            export.append("one",24000,new byte[]{0,(byte)128,1,0});export.finish("one");
            check(export.isReady("one"),"ready");
            byte[] wav=read(export.openReady("one"));
            check(wav.length==52,"exact WAV length");
            check("RIFF".equals(new String(wav,0,4,"US-ASCII")),"RIFF");
            check("WAVEfmt ".equals(new String(wav,8,8,"US-ASCII")),"WAVE format");
            check("data".equals(new String(wav,36,4,"US-ASCII")),"data marker");
            ByteBuffer b=ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
            check(b.getInt(4)==44&&b.getInt(16)==16,"RIFF + format chunk sizes");
            check(b.getShort(20)==1&&b.getShort(22)==1,"PCM mono");
            check(b.getInt(24)==24000&&b.getInt(28)==48000,"sample and byte rates");
            check(b.getShort(32)==2&&b.getShort(34)==16&&b.getInt(40)==8,"block alignment + PCM16 data size");
            check(Arrays.equals(Arrays.copyOfRange(wav,44,52),new byte[]{0,0,(byte)255,127,0,(byte)128,1,0}),"exact incremental samples");
            fails(()->export.append("one",24000,new byte[]{0,0}));
            export.cancel("one");check(directory.list().length==0,"saved/discard temp removed");
            export.begin("two");export.append("two",24000,new byte[]{3,0});
            export.cancel("two");check(directory.list().length==0,"cancel incomplete temp removed");
            fails(()->export.openReady("two"));
            // 128 MiB at 24 kHz, with constant Java heap and one reusable 128 KiB chunk.
            export.begin("long-book");
            byte[] chunk=new byte[WavExport.MAX_CHUNK_BYTES];
            for(int i=0;i<1024;i++){chunk[0]=(byte)i; export.append("long-book",24000,chunk);}
            export.finish("long-book");
            File[] files=directory.listFiles();
            long expectedBytes=(long)chunk.length*1024;
            check(files.length==1&&files[0].length()==44+expectedBytes,"incremental large export disk size");
            try(RandomAccessFile staged=new RandomAccessFile(files[0],"r")){
                byte[] header=new byte[44];staged.readFully(header);
                check(ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(40)==expectedBytes,"large WAV data size");
                staged.seek(44+expectedBytes-chunk.length);check(staged.readUnsignedByte()==255,"last chunk preserved");
            }
            export.cancel("long-book");check(directory.list().length==0,"large export cleanup");
            export.begin("three");export.append("three",24000,new byte[]{3,0});export.finish("three");
        }finally{
            File[] leftovers=directory.listFiles();if(leftovers==null||leftovers.length!=0)throw new AssertionError("close leaked temp files");
            directory.delete();
        }
        System.out.println("PASS: WAV RIFF mono PCM16 header and exact streamed bytes, invalid operations, cancel and lifecycle cleanup; 128 MiB WAV streamed using a reusable 128 KiB chunk");
    }
}
