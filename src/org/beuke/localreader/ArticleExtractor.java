package org.beuke.localreader;

import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

public final class ArticleExtractor {
    static final int MAX_BYTES=8*1024*1024, MAX_TEXT=750000;
    static final Pattern END=Pattern.compile("(?iu)^(references|notes|citations|footnotes|bibliography|further reading|external links|see also|sources|literatur|einzelnachweise|anmerkungen|quellen|weblinks|siehe auch|referencias|bibliografía|enlaces externos|notes et références|articles connexes|liens externes)$");
    public static final class Article {
        public final String title, text, lang, url;
        Article(String title,String text,String lang,String url){this.title=title;this.text=text;this.lang=lang;this.url=url;}
    }
    static String clean(String s) {
        return s.replaceAll("\\[(?:\\d+(?:\\s*[,–-]\\s*\\d+)*|citation needed|edit|bearbeiten|beleg benötigt)\\]","")
            .replaceAll("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]","")
            .replaceAll("\\s+"," ").trim();
    }
    static boolean wiki(String host){return host!=null&&(host.equals("wikipedia.org")||host.endsWith(".wikipedia.org"));}
    public static Article extract(Document doc, String url) {
        boolean wikipedia;
        try {wikipedia=wiki(new URI(url).getHost());} catch(Exception e){wikipedia=false;}
        String title=doc.select("h1#firstHeading, h1.mw-first-heading, article h1, main h1").first()!=null?doc.select("h1#firstHeading, h1.mw-first-heading, article h1, main h1").first().text():doc.title();
        String lang=doc.selectFirst("html").attr("lang");
        if(lang.isEmpty()&&wikipedia) try {lang=new URI(url).getHost().split("\\.")[0];}catch(Exception ignored){}
        Element root;
        if(wikipedia){
            root=doc.selectFirst("#mw-content-text .mw-parser-output, .mw-parser-output, #mw-content-text, main");
        }else{
            root=doc.selectFirst("article, main, [role=main]");
            if(root==null || root.text().length()<200) {
                Element best=null; int score=0;
                for(Element e:doc.select("div,section")) {
                    int n=0; for(Element p:e.children()) if(p.is("p")) n+=p.text().length();
                    if(n>score){score=n;best=e;}
                }
                root=score>200?best:doc.body();
            }
        }
        if(root==null) root=doc.body();
        root=root.clone();
        root.select("script,style,noscript,svg,iframe,canvas,form,button,nav,header,footer,aside,figure,table,math, .mwe-math-element, [role=navigation], [hidden], [aria-hidden=true], .reference, .references, .reflist, .mw-ref, .mw-editsection, .mw-editsection-like, .mw-cite-backlink, .mw-jump-link, .hatnote, .infobox, .navbox, .vertical-navbox, .sidebar, .metadata, .ambox, .sistersitebox, .portal, .authority-control, .shortdescription, .mw-empty-elt, .toc, #toc, .thumb, .gallery, .noprint, .printfooter, .catlinks, .advertisement, .ads, .social-share, .cookie-banner, .related-posts, .comments").remove();
        root.select("sup:has(a[href^=#cite_note]), sup[typeof=mw:Extension/ref], span[typeof=mw:Extension/ref]").remove();
        ArrayList<String> blocks=new ArrayList<>();
        int count=0;
        for(Element e:root.select("h1,h2,h3,h4,h5,h6,p,li,blockquote,dd")){
            boolean nested=false;
            for(Element par=e.parent(); par!=null&&par!=root;par=par.parent()) if(par.is("p,li,blockquote,dd")) {nested=true;break;}
            if(nested)continue;
            String content=clean(e.text());
            if(content.isEmpty()||content.equalsIgnoreCase(clean(title)))continue;
            if(wikipedia&&e.tagName().matches("h[1-6]")&&END.matcher(content).matches())break;
            if(e.tagName().matches("h[1-6]")) content=content.replaceAll("[.:!?]+$","")+".";
            if(blocks.size()>0&&blocks.get(blocks.size()-1).equals(content))continue;
            count+=content.length()+2;
            if(count>MAX_TEXT)throw new IllegalArgumentException("Article too long. Import a shorter excerpt.");
            blocks.add(content);
        }
        String text=String.join("\n\n",blocks);
        if(text.length()<30)throw new IllegalArgumentException("No readable article text found.");
        return new Article(clean(title).isEmpty()?url:clean(title),text,lang,url);
    }
    static void validateURL(URL u)throws IOException{
        if(!"https".equals(u.getProtocol()) || u.getUserInfo()!=null || (u.getPort()!=-1&&u.getPort()!=443) || u.getHost().isEmpty())throw new IOException("Enter a public HTTPS article URL.");
        for(InetAddress ip:InetAddress.getAllByName(u.getHost())){
            if(ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||ip.isSiteLocalAddress()||ip.isMulticastAddress()||ip.getHostAddress().startsWith("fc")||ip.getHostAddress().startsWith("fd"))throw new IOException("Private network addresses are not supported.");
        }
    }
    public static Article fetch(String input)throws Exception{
        URL url=new URL(input.trim().replace(" ","%20"));
        for(int hop=0;hop<6;hop++){
            validateURL(url);
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent","Lorevelin/0.0.1 (personal article reader; Android)");
            c.setRequestProperty("Accept","text/html,application/xhtml+xml");
            try{
                int code=c.getResponseCode();
                if(code>=300&&code<400){String loc=c.getHeaderField("Location");if(loc==null)throw new IOException("Redirect without location");url=new URL(url,loc);continue;}
                if(code!=200)throw new IOException("Website returned HTTP "+code);
                String type=c.getContentType();if(type!=null&&!type.toLowerCase(Locale.ROOT).contains("html"))throw new IOException("URL is not an HTML article");
                if(c.getContentLengthLong()>MAX_BYTES)throw new IOException("Page exceeds size limit.");
                ByteArrayOutputStream data=new ByteArrayOutputStream();byte[] buffer=new byte[16384];
                try(InputStream in=c.getInputStream()){int n;while((n=in.read(buffer))!=-1){if(data.size()+n>MAX_BYTES)throw new IOException("Page exceeds size limit.");data.write(buffer,0,n);}}
                String charset=null;
                if(type!=null)for(String part:type.split(";"))if(part.trim().toLowerCase(Locale.ROOT).startsWith("charset="))charset=part.trim().substring(8).replace("\"","");
                return extract(Jsoup.parse(new ByteArrayInputStream(data.toByteArray()),charset,url.toString()),url.toString());
            }finally{c.disconnect();}
        }
        throw new IOException("Too many redirects.");
    }
}
