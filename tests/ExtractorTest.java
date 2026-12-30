import org.beuke.localreader.ArticleExtractor;
import org.jsoup.Jsoup;
public class ExtractorTest {
 public static void main(String[] args)throws Exception{
  String html="<html lang=en><head><title>History - Wikipedia</title></head><body><h1 id=firstHeading>History</h1><div id=mw-content-text><div class=mw-parser-output><div class=hatnote>Navigation</div><table class=infobox><tr><td>Sidebar data</td></tr></table><p>History is the study of the past.<sup class=reference>[1]</sup> Many scholars research it.</p><h2>Origins <span class=mw-editsection>[edit]</span></h2><p>Evidence can be written or archaeological.</p><h2>References</h2><ol class=references><li>References MUST NOT SPEAK.</li></ol><h2>External links</h2><p>More clutter.</p></div></div></body></html>";
  var a=ArticleExtractor.extract(Jsoup.parse(html),"https://en.wikipedia.org/wiki/History");
  if(!a.title.equals("History")||!a.text.contains("Origins.")||a.text.contains("[1]")||a.text.contains("Sidebar")||a.text.contains("clutter")||a.text.contains("edit")||a.text.contains("MUST NOT"))throw new AssertionError(a.text);
  System.out.println(a.title+" | "+a.text);
  String article="<html lang=de><head><title>Beispiel</title></head><body><nav>Navigation</nav><main><h1>Beispiel</h1><p>Dies ist ein lesbarer deutscher Artikel.<sup class=reference>[12]</sup> Er enthält einen zweiten Satz.</p><script>NEVER_EXECUTE</script><figure>Photo caption</figure><table><tr><td>Sidebar</td></tr></table><h2>Abschnitt</h2><p>Weitere Informationen und Inhalte.</p></main><footer>Footer</footer></body></html>";
  var cleaned=ArticleExtractor.extract(Jsoup.parse(article),"https://example.com/article");
  if(!cleaned.lang.equals("de")||!cleaned.title.equals("Beispiel")||!cleaned.text.contains("Abschnitt.")||!cleaned.text.contains("Weitere Informationen")||cleaned.text.matches("(?s).*(\\[12\\]|NEVER_EXECUTE|Navigation|Photo caption|Sidebar|Footer).*"))throw new AssertionError(cleaned.text);
  for(String invalid:new String[]{"http://example.org/article","https://127.0.0.1/","https://[::1]/","https://user@example.com/","https://example.com:8443/"}) {
   try {ArticleExtractor.fetch(invalid);throw new AssertionError("URL should be blocked: "+invalid);}
   catch(java.io.IOException expected) {}
  }
  try {ArticleExtractor.extract(Jsoup.parse("<p>Short</p>"),"https://example.org/");throw new AssertionError("Empty article accepted");}
  catch(IllegalArgumentException expected) {}
  System.out.println("PASS: extraction, localized article, clutter removal, unsafe URLs and empty text");
  if(args.length>0){var b=ArticleExtractor.fetch(args[0]);System.out.println("LIVE: "+b.title+" | "+b.lang+" | "+b.text.length()+" characters\n"+b.text.substring(0,Math.min(500,b.text.length())));}
 }
}
