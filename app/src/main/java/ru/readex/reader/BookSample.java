package ru.readex.reader;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.graphics.pdf.PdfRenderer;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Inspect the publisher's sample notice without rendering a book or reading its images. */
final class BookSample {
    private static final int LIMIT=512*1024;
    private static final Pattern ID=Pattern.compile("<[a-zA-Z][^<>]{0,512}\\s(?i:id)\\s*=\\s*['\"]litres_trial_promo['\"]");
    private static final Pattern SPACE=Pattern.compile("[\\s\\u00a0\\u202f]+");
    private static final Pattern ALPINA=Pattern.compile("полная версия\\s*:\\s*https?://(?:www\\.)?alpinabook\\.ru/catalog/book-[\\p{L}0-9_-]+/?$");
    private static final Pattern LEANPUB=Pattern.compile("(?:этот контент недоступен в образце книги|цей вміст недоступний у демонстраційній|this content is not available in the sample book)[^<]{0,150}<a [^>]{0,120}href=[\"']https?://leanpub\\.com/");
    private static final String NOTICE="конец ознакомительного фрагмента";
    private static final String RIDERO="бесплатный фрагмент закончился. купите книгу, чтобы продолжить чтение.";
    private BookSample(){}

    static boolean supports(Book book){
        switch(Book.extension(book.name)){
            case "pdf":return Build.VERSION.SDK_INT>=35;
            case "fb2":case "fbz":case "epub":case "zip":case "txt":return true;
            default:return false;
        }
    }

    static boolean detect(Context context,Book book,CatalogRules rules) throws Exception {
        String format=Book.extension(book.name);
        if("pdf".equals(format))return Build.VERSION.SDK_INT>=35&&PdfSample.check(context,book);
        if("fb2".equals(format)||"txt".equals(format)){
            try(InputStream in=BookMetadata.open(context,book)){
                return inspect(in,format);
            }
        }
        if(!book.isDocument())return archive(new File(book.location),format,rules);
        // Keep document-provider work bounded even when the size is unavailable.
        if(book.size<0||book.size>12*1024*1024)return false;
        File copy;
        try(InputStream in=BookMetadata.open(context,book)){copy=BookMetadata.copyPackage(context,in);}
        if(copy==null)return false;
        try{return archive(copy,format,rules);}
        finally{copy.delete();}
    }

    private static boolean archive(File file,String format,CatalogRules rules) throws Exception {
        try(ZipFile zip=new ZipFile(file)){
            if("epub".equals(format))return epub(zip);
            ZipEntry only=null;
            Enumeration<? extends ZipEntry> files=zip.entries();
            while(files.hasMoreElements()){
                ZipEntry entry=files.nextElement();
                if(entry.isDirectory()||entry.getName().startsWith("__MACOSX/"))continue;
                if("fbz".equals(format)?!"fb2".equals(Book.extension(entry.getName())):!BookMetadata.archiveBook(entry,rules))continue;
                if(only!=null)return false; // An anthology is not a sample of one of its books.
                only=entry;
            }
            if(only==null)return false;
            String type=Book.extension(only.getName());
            if(!"fb2".equals(type)&&!"txt".equals(type))return false;
            try(InputStream in=zip.getInputStream(only)){return inspect(in,type);}
        }
    }

    private static boolean epub(ZipFile zip) throws Exception {
        ZipEntry container=zip.getEntry("META-INF/container.xml");
        if(container==null)return false;
        String root;
        try(InputStream in=zip.getInputStream(container)){root=BookMetadata.epubRoot(in);}
        if(root==null||zip.getEntry(root)==null)return false;
        Map<String,String> items=new HashMap<>();
        ArrayDeque<String> spine=new ArrayDeque<>();
        try(InputStream in=zip.getInputStream(zip.getEntry(root))){
            XmlPullParser xml=BookMetadata.xml(in,LIMIT);
            for(int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()){
                if(event!=XmlPullParser.START_TAG)continue;
                if("item".equals(xml.getName()))items.put(xml.getAttributeValue(null,"id"),xml.getAttributeValue(null,"href"));
                if("itemref".equals(xml.getName())){
                    String id=xml.getAttributeValue(null,"idref");
                    if(id==null)continue;
                    if(spine.size()==4)spine.removeFirst();
                    spine.addLast(id);
                }
            }
        }
        // Endnotes can occupy several spine items after the notice.
        while(!spine.isEmpty()){
            String href=items.get(spine.removeLast());
            if(href==null||href.contains(":"))continue;
            String path=Paths.get(root).resolveSibling(Uri.decode(href.split("[?#]",2)[0])).normalize().toString();
            ZipEntry entry=zip.getEntry(path);
            if(entry==null)continue;
            // A quoted notice in a chapter followed by another chapter is not the ending.
            if(path.toLowerCase(Locale.ROOT).matches(".*(?:notes?|footnotes?|endnotes?)\\d*\\.x?html?"))continue;
            try(InputStream in=zip.getInputStream(entry)){return inspect(in,"epub");}
        }
        return false;
    }

    static boolean inspect(InputStream in,String format) throws IOException {
        // A notice can be followed by endnotes and megabytes of base64 in FB2.
        // Overlap windows so a split tag, phrase or multibyte character still matches.
        final int overlap=4096, limit=1024*1024;
        byte[] buffer=new byte[32768+overlap];
        boolean fb2="fb2".equals(format),markup=!"txt".equals(format);
        int kept=0,total=0;
        while(total<limit){
            int used=kept;
            boolean end=false;
            while(used<buffer.length&&total<limit){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int n=in.read(buffer,used,Math.min(buffer.length-used,limit-total));
                if(n<0){end=true;break;}
                used+=n;
                total+=n;
            }
            String text=new String(buffer,0,used,StandardCharsets.UTF_8);
            int bad=text.indexOf('\ufffd',3);
            if(bad>=0&&bad<text.length()-2)text=new String(buffer,0,used,Charset.forName("windows-1251"));
            int binary=fb2?text.indexOf("<binary"):-1;
            if(binary>=0){text=text.substring(0,binary);end=true;}
            if(matches(text,markup,end))return true;
            if(end)return false;
            kept=overlap;
            System.arraycopy(buffer,used-kept,buffer,0,kept);
        }
        return false;
    }

    private static String normalize(String text){
        return SPACE.matcher(text.toLowerCase(Locale.ROOT).replace("\u00ad","")).replaceAll(" ").trim();
    }

    private static boolean matches(String text,boolean markup,boolean end){
        if(markup){
            // A single quoted placeholder is not enough. Leanpub repeats linked
            // placeholders in place of multiple chapters in the same document.
            if(text.contains("leanpub.com/")){
                java.util.regex.Matcher m=LEANPUB.matcher(text.toLowerCase(Locale.ROOT));
                if(m.find()&&m.find())return true;
            }
            if(!text.contains("litres_trial_promo"))return false;
            java.util.regex.Matcher marker=ID.matcher(text);
            if(!marker.find())return false;
            int closing=text.indexOf("</body>",marker.end());
            if(closing<0||closing-marker.end()>2500)return false;
            String next=text.substring(closing+7).trim();
            if(!next.isEmpty()&&!next.startsWith("</html>")&&!next.startsWith("</FictionBook>")&&
                    !next.startsWith("<body name=\"notes\"")&&!next.startsWith("<body name=\"comments\""))return false;
            text=text.substring(marker.start(),closing);
            if(!text.contains("litres.ru/"))return false;
            text=text.replaceAll("<[^<>]{1,2048}>"," ").replace("&nbsp;"," ");
        }else{
            // Match a separate closing paragraph, never an arbitrary sentence.
            if(end&&text.contains("Бесплатный фрагмент")){
                String trimmed=text.trim();
                if(normalize(trimmed.substring(trimmed.lastIndexOf('\n')+1)).equals(RIDERO))return true;
            }
            if(!text.contains("litres.ru/"))return false;
            int start=text.lastIndexOf("Конец ознакомительного фрагмента");
            if(start<0||start>0&&text.charAt(start-1)!='\n')return false;
            text=text.substring(start);
        }
        String footer=normalize(text);
        if(!footer.startsWith(NOTICE)||!footer.contains("купив полную легальную версию"))return false;
        // A genuine notice terminates the main body. TXT may have a notes section.
        int notes=footer.indexOf(" notes примечания ");
        if(notes>=0)footer=footer.substring(0,notes);
        else if(!markup&&!end)return false;
        return footer.endsWith("способом.")&&footer.contains("безопасно оплатить книгу");
    }

    static boolean pdfNotice(String raw,int pagesAfter){
        String text=normalize(raw);
        if(text.matches("(?:\\d+ )?конец ознакомительного фрагмента[. ]+приобрести полную версию.{0,125}northernfable\\.ru\\.?"))return true;
        if(pagesAfter>1)return false;
        if(text.contains("ознакомительный фрагмент")&&text.contains("полную версию")&&
                text.matches(".*https?://info-master\\.su/books/[a-z0-9-]+/?"))return true;
        int read=text.lastIndexOf("вы прочитали ознакомительный фрагмент");
        if(read>=0&&text.length()-read<800&&text.substring(read).contains("приобрести")&&
                text.substring(read).contains("chernaya100.com"))return true;
        if(pagesAfter!=0)return false;
        if(ALPINA.matcher(text).find())return true;
        if(text.length()>600)return false;
        return text.contains("конец ознакомительной версии книги")&&text.contains("приобрести книгу")&&text.contains("publicetava.lv/")
            || text.startsWith(NOTICE)&&text.contains("купить полную версию книги и продолжить чтение")&&text.contains("book24");
    }

    @androidx.annotation.RequiresApi(35)
    private static final class PdfSample {
        static boolean check(Context context,Book book) throws IOException {
            try(ParcelFileDescriptor file=book.isDocument()?
                    context.getContentResolver().openFileDescriptor(Uri.parse(book.location),"r"):
                    ParcelFileDescriptor.open(new File(book.location),ParcelFileDescriptor.MODE_READ_ONLY)){
                if(file==null)return false;
                try(PdfRenderer pdf=new PdfRenderer(file)){
                    // Some publishers append up to 13 pages of catalogues and credits.
                    int count=pdf.getPageCount();
                    for(int i=count-1;i>=Math.max(0,count-16);i--){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                        try(PdfRenderer.Page page=pdf.openPage(i)){
                            StringBuilder text=new StringBuilder();
                            for(android.graphics.pdf.content.PdfPageTextContent part:page.getTextContents()){
                                text.append(part.getText()).append(' ');
                                if(text.length()>65536)break;
                            }
                            String content=text.toString();
                            if(pdfNotice(content,count-1-i))return true;
                            // PDF text extraction may concatenate words from a single line.
                            if(i!=count-1||!content.contains("бесплатные")||!content.replaceAll("[\\s\\u00a0\\u202f]+","").contains("бесплатныеглавы"))continue;
                            for(android.graphics.pdf.content.PdfPageLinkContent link:page.getLinkContents()){
                                Uri uri=link.getUri();
                                if(uri!=null&&"www.mann-ivanov-ferber.ru".equals(uri.getHost())&&
                                    ("read-chapter".equals(uri.getQueryParameter("utm_campaign"))||
                                     "get-chapter".equals(uri.getQueryParameter("utm_campaign"))))return true;
                            }
                        }
                    }
                }
            }
            return false;
        }
    }
}
