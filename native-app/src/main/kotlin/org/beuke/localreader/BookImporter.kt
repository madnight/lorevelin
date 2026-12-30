package org.beuke.localreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.ZipFile
import kotlin.math.min
import kotlin.math.sqrt

class BookImporter(private val context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) {
    companion object { const val MAX_FILE=64L*1024*1024; const val MAX_PIXELS=4_000_000L }
    private fun title(uri: Uri): String {
        context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { c ->
            if(c.moveToFirst()) return c.getString(0)?.take(512) ?: "Imported book"
        }
        return "Imported book"
    }
    suspend fun import(uri: Uri, onProgress: (Int,Int)->Unit): ImportedArticle = withContext(io) {
        val name=title(uri)
        val type=context.contentResolver.getType(uri).orEmpty()
        val file=File.createTempFile("book-", ".import",context.cacheDir)
        try {
            val stream=context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open selected file")
            stream.use { input -> file.outputStream().use { out ->
                var bytes=0L;val buffer=ByteArray(65536)
                while(true) {
                    ensureActive()
                    val n=input.read(buffer);if(n<0)break
                    bytes+=n;if(bytes>MAX_FILE)throw IOException("Document exceeds 64 MiB limit")
                    out.write(buffer,0,n)
                }
            } }
            parse(file,name,type,onProgress)
        } finally { file.delete() }
    }
    internal suspend fun parse(file:File,name:String,type:String,onProgress:(Int,Int)->Unit):ImportedArticle {
        require(file.length() in 1..MAX_FILE)
        val result=when {
            name.endsWith(".epub",true)||type=="application/epub+zip" -> epub(file,name,onProgress)
            name.endsWith(".pdf",true)||type=="application/pdf" -> pdf(file,name,onProgress)
            else -> throw IOException("Select a PDF or EPUB file")
        }
        if(result.text.isBlank()) throw IOException("No readable text")
        return result
    }
    private fun append(out:StringBuilder,value:String) {
        val part=value.trim()
        if(part.isBlank())return
        if(out.length+part.length+2>ReadingPlan.MAX_TEXT)throw IOException("Book text exceeds the two-million-character limit")
        if(out.isNotEmpty())out.append("\n\n")
        out.append(part)
    }
    private fun epubEntry(zip: ZipFile,path:String): String {
        require(path.isNotBlank() && !path.startsWith('/') && path.split('/').none { it==".." }) { "Invalid EPUB path" }
        val e=zip.getEntry(path) ?: throw IOException("EPUB entry not found")
        require(e.size in 0..(8L*1024*1024)) { "EPUB section exceeds limit" }
        return zip.getInputStream(e).use { stream ->
            val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(32768)
            while(true) { val n=stream.read(buf); if(n<0)break; require(out.size()+n<=e.size); out.write(buf,0,n) }
            val bytes=out.toByteArray()
            require(bytes.size.toLong()==e.size)
            bytes.toString(Charsets.UTF_8)
        }
    }
    private suspend fun epub(file:File,name:String,progress:(Int,Int)->Unit):ImportedArticle = withContext(io) {
        ZipFile(file).use { zip ->
            require(zip.size()<=10000) { "Too many EPUB entries" }
            val container=Jsoup.parse(epubEntry(zip,"META-INF/container.xml"),"",Parser.xmlParser())
            val root=container.selectFirst("rootfile")?.attr("full-path")?.takeIf(String::isNotBlank) ?: throw IOException("No EPUB package")
            val opf=Jsoup.parse(epubEntry(zip,root),"",Parser.xmlParser())
            val metadataTitle=opf.selectFirst("dc|title")?.text()?.takeIf(String::isNotBlank) ?: name.substringBeforeLast('.')
            val lang=opf.selectFirst("dc|language")?.text().orEmpty()
            val manifest=opf.select("manifest > item").associate { it.attr("id") to it.attr("href") }
            val spine=opf.select("spine > itemref").filter { it.attr("linear")!="no" }
            require(spine.isNotEmpty()&&spine.size<=10000) { "Invalid EPUB reading order" }
            val out=StringBuilder()
            val base=URI("https://epub.invalid/"+root)
            for((i,ref) in spine.withIndex()) {
                ensureActive()
                val href=manifest[ref.attr("idref")] ?: throw IOException("Missing EPUB section")
                val uri=base.resolve(href)
                require(uri.host=="epub.invalid" && uri.scheme=="https") { "External EPUB content not supported" }
                val path=uri.path.removePrefix("/")
                val html=Jsoup.parse(epubEntry(zip,path))
                html.select("script,style,svg,nav,header,footer,aside,figure,table,.footnote,[role=doc-noteref],[role=doc-footnote],sup").remove()
                val blocks=html.body().select("h1,h2,h3,h4,h5,h6,p,li,blockquote").filter { e ->
                    generateSequence(e.parent()){it.parent()}.none { it.tagName() in setOf("p","li","blockquote") }
                }
                append(out,if(blocks.isEmpty())html.body().text() else blocks.joinToString("\n\n"){it.text()})
                progress(i+1,spine.size)
            }
            val text=out.toString()
            ImportedArticle(metadataTitle,text,if(lang.isBlank()) VoiceLanguage.detect(text) else VoiceLanguage.fromTag(lang))
        }
    }
    private fun ocrData(): File {
        val root=File(context.filesDir,"ocr-v1")
        val dir=File(root,"tessdata").apply { mkdirs() }
        for(lang in listOf("eng","deu")) {
            val out=File(dir,"$lang.traineddata")
            if(!out.isFile) {
                val tmp=File(dir,"$lang.part")
                context.assets.open("tessdata/$lang.traineddata").use { input -> tmp.outputStream().use { input.copyTo(it,65536) } }
                if(!tmp.renameTo(out))throw IOException("Unable to stage local OCR")
            }
        }
        return root
    }
    private suspend fun pdf(file:File,name:String,progress:(Int,Int)->Unit):ImportedArticle = withContext(io) {
        PDFBoxResourceLoader.init(context)
        val result=StringBuilder()
        var ocr:TessBaseAPI?=null
        try {
            PDDocument.load(file,MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir)).use { doc ->
                require(!doc.isEncrypted && doc.numberOfPages<=10000) { "Encrypted or oversized PDF not supported" }
                val stripper=PDFTextStripper().apply { sortByPosition=true }
                ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        for(n in 1..doc.numberOfPages) {
                            ensureActive()
                            stripper.startPage=n;stripper.endPage=n
                            val text=stripper.getText(doc).trim()
                            if(text.count(Char::isLetter)>=12)append(result,text)
                            else {
                                if(ocr==null) {
                                    val engine=TessBaseAPI()
                                    if(!engine.init(ocrData().absolutePath,"eng+deu")){engine.recycle();throw IOException("Local OCR initialization failed")}
                                    ocr=engine
                                }
                                renderer.openPage(n-1).use { page ->
                                    val ratio=min(2.0,sqrt(MAX_PIXELS.toDouble()/(page.width.toLong()*page.height)))
                                    val bmp=Bitmap.createBitmap((page.width*ratio).toInt().coerceAtLeast(1),(page.height*ratio).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                                    try {
                                        bmp.eraseColor(Color.WHITE)
                                        page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        val engine=checkNotNull(ocr)
                                        engine.setImage(bmp)
                                        append(result,engine.utF8Text.orEmpty())
                                        engine.clear()
                                    } finally { bmp.recycle() }
                                }
                            }
                            progress(n,doc.numberOfPages)
                        }
                    }
                }
            }
        }finally{ocr?.recycle()}
        val text=result.toString()
        ImportedArticle(name.substringBeforeLast('.'),text,VoiceLanguage.detect(text))
    }
}
