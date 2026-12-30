import org.beuke.localreader.ArticleExtractor;
import org.jsoup.Jsoup;
public class ExtractorTest {
 public static void main(String[] args)throws Exception{
  String html="<html lang=en><head><title>History - Wikipedia</title></head><body><h1 id=firstHeading>History</h1><div id=mw-content-text><div class=mw-parser-output><div class=hatnote>Navigation</div><table class=infobox><tr><td>Sidebar data</td></tr></table><p>History is the study of the past.<sup class=reference>[1]</sup> Many scholars research it.</p><h2>Origins <span class=mw-editsection>[edit]</span></h2><p>Evidence can be written or archaeological.</p><h2>References</h2><ol class=references><li>References MUST NOT SPEAK.</li></ol><h2>External links</h2><p>More clutter.</p></div></div></body></html>";
  var a=ArticleExtractor.extract(Jsoup.parse(html),"https://en.wikipedia.org/wiki/History");
  if(!a.title.equals("History")||!a.text.contains("Origins.")||a.text.contains("[1]")||a.text.contains("Sidebar")||a.text.contains("clutter")||a.text.contains("edit")||a.text.contains("MUST NOT"))throw new AssertionError(a.text);
  System.out.println(a.title+" | "+a.text);
  if(args.length>0){var b=ArticleExtractor.fetch(args[0]);System.out.println("LIVE: "+b.title+" | "+b.lang+" | "+b.text.length()+" characters\n"+b.text.substring(0,Math.min(500,b.text.length())));}
 }
}
