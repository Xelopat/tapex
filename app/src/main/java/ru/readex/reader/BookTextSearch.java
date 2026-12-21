package ru.readex.reader;

import android.content.Context;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** One explicit search, one file at a time. Never persist text or unpack images. */
final class BookTextSearch {
    static final int MAX_QUERY=160;
    private static final long LIMIT=32L*1024*1024;
    private static final Set<String> PLAIN=new HashSet<>(Arrays.asList("fb2","txt","md","html","htm","xhtml"));
    private static final Set<String> PACKED=new HashSet<>(Arrays.asList("epub","fbz","fb3","zip","docx","odt"));
    static final class Hit {
        final String excerpt,entry,section;
        final int start,end,page;
        Hit(String excerpt,int start,int end,String entry,String section,int page){
            this.excerpt=excerpt;
            this.start=start;
            this.end=end;
            this.entry=entry;
            this.section=section;
            this.page=page;
        }
    }

    static boolean supports(String ext){
        return PLAIN.contains(ext)||PACKED.contains(ext)||"pdf".equals(ext)&&Build.VERSION.SDK_INT>=35;
    }

    static String phrase(String input){
        return input.replace("\u00ad","").replaceAll("[\\s\\p{Z}]+"," ").trim();
    }

    private final String needle;
    private final StringBuilder excerpt=new StringBuilder(8704),folded=new StringBuilder(8704);
    long bytes;
    private int match=-1;
    private String entry="",section="";
    private int page=-1;
    BookTextSearch(String query){
        if(query.length()<3||query.length()>MAX_QUERY)throw new IllegalArgumentException();
        StringBuilder text=new StringBuilder();
        for(int i=0;i<query.length();i++)text.append(fold(query.charAt(i)));
        needle=text.toString();
    }
    private static char fold(char c){
        c=Character.toLowerCase(c);
        return c=='ё'?'е':c;
    }
    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    private void reset(){
        excerpt.setLength(0);
        folded.setLength(0);
        match=-1;
    }
    private void append(char c){
        if(c=='\u00ad'||c=='\ufeff'||c=='\u200b')return;
        if(c<=' '||c=='\u00a0'||(c>='\u2000'&&Character.isSpaceChar(c))){
            if(excerpt.length()==0||excerpt.charAt(excerpt.length()-1)==' ')return;
            c=' ';
        }
        excerpt.append(c);
        folded.append(fold(c));
    }
    private Hit find(boolean end){
        if(match<0)match=folded.indexOf(needle);
        int right=match+needle.length();
        if(match>=0){
            if(!end&&excerpt.length()<right+75)return null;
            int a=Math.max(0,match-55),b=Math.min(excerpt.length(),right+75);
            String prefix=a==0?"":"…";
            return new Hit(prefix+excerpt.substring(a,b)+(b==excerpt.length()?"":"…"),
                prefix.length()+match-a,prefix.length()+right-a,entry,section,page);
        }
        int drop=excerpt.length()-needle.length()-55;
        if(drop>0){excerpt.delete(0,drop);folded.delete(0,drop);}
        return null;
    }

    Hit search(Context app,Book book)throws IOException{
        check();
        bytes=0;
        entry=section="";
        page=-1;
        String ext=Book.extension(book.name);
        if("pdf".equals(ext)&&Build.VERSION.SDK_INT>=35)return pdf(app,book);
        if(PLAIN.contains(ext)){
            try(InputStream in=BookMetadata.open(app,book)){return scan(in,ext);}
        }
        if(!PACKED.contains(ext))throw new IOException();
        if(!book.isDocument())return archive(new File(book.location),ext);
        if(book.size>LIMIT)throw new IOException();
        File copy;
        try(InputStream in=BookMetadata.open(app,book)){copy=BookMetadata.copyPackage(app,in);}
        if(copy==null)throw new IOException();
        try{return archive(copy,ext);}
        finally{copy.delete();}
    }

    Hit archive(File file,String format)throws IOException{
        if(file.length()>256L*1024*1024)throw new IOException();
        try(ZipFile zip=new ZipFile(file)){
            if(zip.size()>12000)throw new IOException();
            Enumeration<? extends ZipEntry> files=zip.entries();
            int parts=0;
            while(files.hasMoreElements()){
                check();
                ZipEntry item=files.nextElement();
                String name=item.getName(),type=Book.extension(name);
                if(item.isDirectory()||name.startsWith("__MACOSX/"))continue;
                switch(format){
                    case "epub":
                        if(!"xhtml".equals(type)&&!"html".equals(type)&&!"htm".equals(type))continue;
                        section=name.length()<=2048?name:"";
                        break;
                    case "docx":if(!name.equals("word/document.xml"))continue;break;
                    case "odt":if(!name.equals("content.xml"))continue;break;
                    case "fb3":if(!name.endsWith("body.xml"))continue;break;
                    case "fbz":if(!type.equals("fb2"))continue;break;
                    case "zip":
                        if(!PLAIN.contains(type)||name.length()>2048)continue;
                        entry=name;
                        break;
                    default:throw new IOException();
                }
                if(++parts>2500)throw new IOException();
                try(InputStream in=zip.getInputStream(item)){
                    Hit hit=scan(in,type);
                    if(hit!=null)return hit;
                }
            }
            if(parts==0)throw new IOException();
        }
        return null;
    }

    private final char[] chars=new char[8192];
    private final byte[] head=new byte[4096];
    private static Charset encoding(byte[] data,int length){
        if(length>=2){
            if(data[0]==-1&&data[1]==-2)return StandardCharsets.UTF_16LE;
            if(data[0]==-2&&data[1]==-1)return StandardCharsets.UTF_16BE;
        }
        String text=new String(data,0,length,StandardCharsets.UTF_8);
        int bad=text.indexOf('\ufffd');
        if(bad>=0&&bad<text.length()-1||text.toLowerCase(Locale.ROOT).contains("windows-1251"))
            return Charset.forName("windows-1251");
        return StandardCharsets.UTF_8;
    }

    Hit scan(InputStream input,String format)throws IOException{
        check();
        reset();
        BufferedInputStream in=new BufferedInputStream(input,8192);
        in.mark(8192);
        int n=in.read(head);
        if(n<0)return null;
        in.reset();
        Reader reader=new InputStreamReader(new FilterInputStream(in){
            @Override public int read(byte[] b,int off,int len)throws IOException{
                check();
                int count=super.read(b,off,len);
                if(count>0&&(bytes+=count)>LIMIT)throw new IOException();
                return count;
            }
        },encoding(head,n));
        Markup markup="txt".equals(format)||"md".equals(format)?null:new Markup("fb2".equals(format));
        while((n=reader.read(chars))!=-1){
            check();
            for(int i=0;i<n;i++){
                if(markup==null)append(chars[i]);
                else if(!markup.take(chars[i]))return find(true);
            }
            Hit hit=find(false);
            if(hit!=null)return hit;
        }
        return find(true);
    }

    // Consume tags across buffer boundaries. Do not resolve external entities or
    // build a DOM. Inline formatting must not split a word in the middle.
    private final class Markup {
        final boolean fb2;
        boolean tag,entity,body,comment,cdata,sawBody;
        String skip="";
        char quote,prev,older;
        final StringBuilder token=new StringBuilder();
        Markup(boolean fb2){this.fb2=fb2;body=!fb2;}
        boolean take(char c){
            if(comment||cdata){
                char end=comment?'-':']';
                if(c=='>'&&prev==end&&older==end){
                    comment=cdata=false;
                }else if(cdata&&body&&skip.isEmpty()&&older!=0)append(older);
                older=prev;prev=c;
                return true;
            }
            if(tag){
                if(quote!=0){if(c==quote)quote=0;return true;}
                if(c=='"'||c=='\''){quote=c;return true;}
                if(c=='>'){
                    tag=false;
                    return finishTag();
                }
                if(token.length()<64){
                    token.append(c);
                    if(c=='-'&&token.length()==3&&token.toString().equals("!--"))comment=true;
                    if(c=='['&&token.length()==8&&token.toString().equals("![CDATA["))cdata=true;
                    if(comment||cdata){tag=false;prev=older=0;}
                }
                return true;
            }
            if(entity){
                if(c==';'){
                    append(decode(token.toString()));
                    entity=false;return true;
                }
                if(token.length()<12&&(Character.isLetterOrDigit(c)||c=='#')){
                    token.append(c);return true;
                }
                append('&');
                for(int i=0;i<token.length();i++)append(token.charAt(i));
                entity=false;
            }
            if(c=='<'){tag=true;token.setLength(0);}
            else if(body&&skip.isEmpty()){
                if(c=='&'){entity=true;token.setLength(0);}
                else append(c);
            }
            return true;
        }
        boolean finishTag(){
            int start=token.length()>0&&token.charAt(0)=='/'?1:0,end=start;
            while(end<token.length()&&token.charAt(end)>' '&&token.charAt(end)!='/')end++;
            String name=token.substring(start,end).toLowerCase(Locale.ROOT);
            int colon=name.indexOf(':');
            if(colon>=0)name=name.substring(colon+1);
            if(!skip.isEmpty()){
                if(start==1&&skip.equals(name))skip="";
                return true;
            }
            if(fb2&&name.equals("binary")){
                if(sawBody)return false;
                skip=name;
                return true;
            }
            if(fb2&&name.equals("body")){body=start==0;sawBody=true;}
            switch(name){
                case "head":case "script":case "style":case "binary":case "svg":
                    if(start==0&&!token.toString().endsWith("/"))skip=name;
                    break;
                case "p":case "div":case "body":case "br":case "li":case "tab":case "section":
                case "h1":case "h2":case "h3":case "h4":case "v":case "title":case "s":
                    append(' ');break;
            }
            return true;
        }
        char decode(String s){
            switch(s){
                case "amp":return '&';
                case "lt":return '<';
                case "gt":return '>';
                case "quot":return '"';
                case "apos":return '\'';
                case "shy":return '\u00ad';
                case "mdash":return '—';
                case "ndash":return '–';
                case "laquo":return '«';
                case "raquo":return '»';
                default:
                    if(s.startsWith("#"))try{
                        int code=s.startsWith("#x")?Integer.parseInt(s.substring(2),16):Integer.parseInt(s.substring(1));
                        if(code<=65535)return (char)code;
                    }catch(NumberFormatException ignored){}
                    return ' ';
            }
        }
    }

    @androidx.annotation.RequiresApi(35)
    private Hit pdf(Context context,Book book)throws IOException{
        try(ParcelFileDescriptor file=book.isDocument()?
                context.getContentResolver().openFileDescriptor(Uri.parse(book.location),"r"):
                ParcelFileDescriptor.open(new File(book.location),ParcelFileDescriptor.MODE_READ_ONLY)){
            if(file==null)throw new IOException();
            try(PdfRenderer pdf=new PdfRenderer(file)){
                boolean hasText=false;
                for(page=0;page<pdf.getPageCount();page++){
                    check();
                    if(page>=500)throw new IOException();
                    reset();
                    try(PdfRenderer.Page current=pdf.openPage(page)){
                        for(android.graphics.pdf.content.PdfPageTextContent part:current.getTextContents()){
                            String value=part.getText();
                            if(!value.isEmpty())hasText=true;
                            for(int i=0;i<value.length();i++){
                                append(value.charAt(i));
                                if(excerpt.length()>=8192){
                                    Hit hit=find(false);
                                    if(hit!=null)return hit;
                                }
                            }
                            append(' ');
                        }
                        Hit hit=find(true);
                        if(hit!=null)return hit;
                    }
                }
                if(!hasText)throw new IOException();
            }
        }
        return null;
    }
}
