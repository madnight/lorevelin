package org.beuke.localreader.test;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.zip.*;

/** Synthetic integration fixtures only; this provider is never shipped in the app APK. */
public class BookFixtureProvider extends ContentProvider {
    static final String AUTHORITY="org.beuke.localreader.test.fixtures";
    @Override public boolean onCreate(){
        try{
            try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file("book.epub")))){
                entry(out,"mimetype","application/epub+zip");
                entry(out,"META-INF/container.xml","<?xml version=\"1.0\"?><container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\"><rootfiles><rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>");
                entry(out,"OPS/book.opf","<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Native EPUB fixture</dc:title><dc:language>en</dc:language></metadata><manifest><item id=\"b\" href=\"b.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"a\" href=\"a.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>");
                entry(out,"OPS/b.xhtml","<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Second chapter goes after the first.</p></body></html>");
                entry(out,"OPS/a.xhtml","<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><h1>First chapter</h1><p>This is native EPUB extraction.</p></body></html>");
            }
            PdfDocument pdf=new PdfDocument();
            Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.BLACK);paint.setTextSize(26f);
            PdfDocument.Page p=pdf.startPage(new PdfDocument.PageInfo.Builder(595,842,1).create());
            p.getCanvas().drawColor(Color.WHITE);
            p.getCanvas().drawText("Embedded text in the first PDF page.",35,80,paint);
            p.getCanvas().drawText("Text extraction should come first.",35,125,paint);
            pdf.finishPage(p);
            Bitmap image=Bitmap.createBitmap(1190,1684,Bitmap.Config.ARGB_8888);
            try{
                Canvas c=new Canvas(image);c.drawColor(Color.WHITE);paint.setTextSize(65f);
                c.drawText("Scanned page with local OCR",60,150,paint);
                c.drawText("English text is recognized.",60,255,paint);
                p=pdf.startPage(new PdfDocument.PageInfo.Builder(595,842,2).create());
                p.getCanvas().drawBitmap(image,null,new Rect(0,0,595,842),paint);pdf.finishPage(p);
            }finally{image.recycle();}
            try(OutputStream out=new FileOutputStream(file("book.pdf"))){pdf.writeTo(out);}finally{pdf.close();}
            return true;
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    private void entry(ZipOutputStream out,String n,String text)throws IOException{out.putNextEntry(new ZipEntry(n));out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();}
    private File file(String n){return new File(getContext().getCacheDir(),n);}
    private String name(Uri uri){String n=uri.getLastPathSegment();if(!"book.epub".equals(n)&&!"book.pdf".equals(n)&&!"export.wav".equals(n))throw new IllegalArgumentException("Invalid fixture");return n;}
    @Override public String getType(Uri uri){String n=name(uri);return n.endsWith(".epub")?"application/epub+zip":n.endsWith(".pdf")?"application/pdf":"audio/wav";}
    @Override public Cursor query(Uri uri,String[] projection,String sel,String[] args,String sort){
        if(projection==null)projection=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        String n=name(uri);Object[] row=new Object[projection.length];
        for(int i=0;i<row.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(projection[i]))row[i]=n;else if(OpenableColumns.SIZE.equals(projection[i]))row[i]=file(n).length();}
        MatrixCursor cursor=new MatrixCursor(projection);cursor.addRow(row);return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        String n=name(uri);if("export.wav".equals(n)&&mode.contains("w"))return ParcelFileDescriptor.open(file(n),ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE);
        return ParcelFileDescriptor.open(file(n),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String sel,String[] args){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String sel,String[] args){throw new UnsupportedOperationException();}
}
