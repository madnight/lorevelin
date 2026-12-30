import org.beuke.localreader.ArticleExtractor;
import org.jsoup.Jsoup;
import java.io.File;
public class LiveFixture {
 public static void main(String[] args)throws Exception{
  var a=ArticleExtractor.extract(Jsoup.parse(new File(args[0]),"UTF-8",args[1]),args[1]);
  System.out.println(a.title+" | "+a.lang+" | "+a.text.length()+" characters");
  System.out.println(a.text.substring(0,Math.min(1600,a.text.length())));
  System.out.println("LAST: "+a.text.substring(Math.max(0,a.text.length()-600)));
  if(a.text.contains("[edit]")||a.text.contains("[1]")||a.text.contains("Edit section")) throw new AssertionError("Residual markup");
  if(a.text.length()<1000)throw new AssertionError("Insufficient body");
 }
}
