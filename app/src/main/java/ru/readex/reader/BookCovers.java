package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.util.Base64;
import android.util.AtomicFile;
import org.xmlpull.v1.XmlPullParser;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Paths;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class BookCovers {
    private static final int IMAGE_LIMIT=8*1024*1024, XML_LIMIT=2*1024*1024;
    private static final Set<String> MOBI=new HashSet<>(Arrays.asList("mobi","prc","azw","azw3"));
    private static final Set<String> PACKAGES=new HashSet<>(Arrays.asList("epub","fbz","fb3","cbz","zip"));
    private BookCovers(){}

    private static AtomicFile custom(Context context,String id){
        return new AtomicFile(new File(new File(context.getFilesDir(),"book-covers"),id+".jpg"));
    }

    static boolean hasCustom(Context context,String id){
        return custom(context,id).getBaseFile().isFile();
    }

    static String previewVersion(Context context,Book book){
        File file=custom(context,book.readerId()).getBaseFile();
        return file.isFile()?"1:"+file.lastModified()+":"+file.length():book.type().equals("CBZ")?"2":"1";
    }

    static Bitmap pickedImage(Context context,Uri uri) throws IOException {
        try(InputStream input=context.getContentResolver().openInputStream(uri)){
            if(input==null)throw new FileNotFoundException();
            Bitmap image=decodeForEdit(BookMetadata.readBytes(input,IMAGE_LIMIT+1));
            if(image==null)throw new IOException("Invalid cover");
            return image;
        }
    }

    static void setCustom(Context context,List<String> ids,Bitmap image) throws IOException {
        if(image==null){
            for(String id:ids)custom(context,id).delete();
            return;
        }
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        if(!image.compress(Bitmap.CompressFormat.JPEG,94,data))throw new IOException("Cannot encode cover");
        for(String id:ids){
            AtomicFile file=custom(context,id);
            FileOutputStream out=file.startWrite();
            try{
                data.writeTo(out);
                file.finishWrite(out);
            }catch(IOException failure){
                file.failWrite(out);
                throw failure;
            }
        }
    }

    static boolean supports(Book book){
        String format=Book.extension(book.name);
        return format.equals("fb2")||PACKAGES.contains(format)||MOBI.contains(format);
    }

    static int edgeColor(Bitmap cover){
        int width=cover.getWidth(),height=cover.getHeight(),weight=0,red=0,green=0,blue=0;
        for(int y=2;y<18;y++){
            for(int side=0;side<2;side++){
                for(int x=1;x<=3;x++){
                    int column=(side==0?x:20-x)*(width-1)/20;
                    int pixel=cover.getPixel(column,y*(height-1)/20);
                    int alpha=Color.alpha(pixel);
                    weight+=alpha;
                    red+=Color.red(pixel)*alpha;
                    green+=Color.green(pixel)*alpha;
                    blue+=Color.blue(pixel)*alpha;
                }
            }
        }
        return weight==0?0:Color.rgb(red/weight,green/weight,blue/weight);
    }

    static Bitmap load(Context context,Book book,CatalogRules rules){
        if(book instanceof CloudLibrary.Remote)return CloudPreviews.load(context,((CloudLibrary.Remote)book).preview);
        if(hasCustom(context,book.readerId())){
            try(InputStream input=custom(context,book.readerId()).openRead()){
                Bitmap image=BitmapFactory.decodeStream(input);
                if(image!=null)return image;
            }catch(IOException ignored){}
        }
        return original(context,book,rules);
    }

    static Bitmap original(Context context,Book book,CatalogRules rules){
        String format=Book.extension(book.name);
        try {
            if(format.equals("fb2")){
                try(InputStream in=BookMetadata.open(context,book)){return fb2(in);}
            }
            if(!supports(book))return null;
            if(!book.isDocument())return fromFile(context,new File(book.location),format,rules);
            try(InputStream in=BookMetadata.open(context,book)){return fromPackage(context,in,format,rules);}
        }catch(Exception ignored){return null;}
    }

    private static Bitmap fromPackage(Context context,InputStream in,String format,CatalogRules rules) throws Exception {
        File copy=BookMetadata.copyPackage(context,in);
        if(copy==null)return null;
        try{return fromFile(context,copy,format,rules);}
        finally{copy.delete();}
    }

    private static Bitmap fromFile(Context context,File file,String format,CatalogRules rules) throws Exception {
        if(MOBI.contains(format))return mobi(file);
        try(ZipFile zip=new ZipFile(file)){
            if(format.equals("epub"))return decode(zip,epub(zip));
            if(format.equals("fb3"))return decode(zip,fb3(zip));
            if(format.equals("cbz")){
                ZipEntry first=zip.stream().filter(BookCovers::isImage)
                    .min(Comparator.comparing(ZipEntry::getName,String.CASE_INSENSITIVE_ORDER)).orElse(null);
                if(first==null||first.getSize()>IMAGE_LIMIT)return null;
                try(InputStream in=zip.getInputStream(first)){
                    return decode(BookMetadata.readBytes(in,IMAGE_LIMIT+1),300,true);
                }
            }
            if(format.equals("fbz")){
                ZipEntry entry=zip.stream().filter(e->!e.isDirectory()&&Book.extension(e.getName()).equals("fb2")).findFirst().orElse(null);
                if(entry==null)return null;
                try(InputStream in=zip.getInputStream(entry)){return fb2(in);}
            }
            if(!format.equals("zip"))return null;
            Iterator<? extends ZipEntry> books=zip.stream().filter(e->BookMetadata.archiveBook(e,rules)).iterator();
            if(!books.hasNext())return null;
            ZipEntry entry=books.next();
            if(books.hasNext())return null;
            String inner=Book.extension(entry.getName());
            try(InputStream in=zip.getInputStream(entry)){
                if(inner.equals("fb2"))return fb2(in);
                if(PACKAGES.contains(inner)||MOBI.contains(inner))return fromPackage(context,in,inner,rules);
            }
            return null;
        }
    }

    private static ZipEntry epub(ZipFile zip) throws Exception {
        ZipEntry container=zip.getEntry("META-INF/container.xml");
        if(container==null)return null;
        String opf;
        try(InputStream in=zip.getInputStream(container)){opf=BookMetadata.epubRoot(in);}
        ZipEntry packageEntry=opf==null?null:zip.getEntry(opf);
        if(packageEntry==null)return null;
        Map<String,String> manifest=new LinkedHashMap<>();
        String coverId=null,coverPath=null;
        try(InputStream in=zip.getInputStream(packageEntry)){
            XmlPullParser xml=BookMetadata.xml(in,XML_LIMIT);
            for(int token=xml.next();token!=XmlPullParser.END_DOCUMENT;token=xml.next()){
                if(token!=XmlPullParser.START_TAG)continue;
                if(xml.getName().equals("meta")&&"cover".equalsIgnoreCase(xml.getAttributeValue(null,"name")))
                    coverId=xml.getAttributeValue(null,"content");
                if(!xml.getName().equals("item"))continue;
                String id=xml.getAttributeValue(null,"id"),href=xml.getAttributeValue(null,"href");
                String properties=xml.getAttributeValue(null,"properties");
                if(id!=null&&href!=null)manifest.put(id,href);
                if(href!=null&&properties!=null&&Arrays.asList(properties.split("\\s+")).contains("cover-image"))
                    coverPath=href;
            }
        }
        for(String path:Arrays.asList(coverPath,manifest.get(coverId))){
            ZipEntry cover=entry(zip,opf,path);
            if(cover!=null)return cover;
        }
        return namedCover(zip);
    }

    private static ZipEntry fb3(ZipFile zip) throws Exception {
        ZipEntry relations=zip.getEntry("_rels/.rels");
        if(relations!=null)try(InputStream in=zip.getInputStream(relations)){
            XmlPullParser xml=BookMetadata.xml(in,XML_LIMIT);
            for(int token=xml.next();token!=XmlPullParser.END_DOCUMENT;token=xml.next()){
                if(token!=XmlPullParser.START_TAG||!xml.getName().equals("Relationship"))continue;
                String type=xml.getAttributeValue(null,"Type");
                if(type!=null&&type.endsWith("/thumbnail")){
                    ZipEntry cover=entry(zip,"",xml.getAttributeValue(null,"Target"));
                    if(cover!=null)return cover;
                }
            }
        }
        return namedCover(zip);
    }
    private static ZipEntry namedCover(ZipFile zip){
        return zip.stream().filter(BookCovers::isImage).filter(e->
            e.getName().matches("(?i)(?:.*/)?(?:cover|front[-_ ]?cover|thumbnail)\\.[a-z0-9]+")).findFirst().orElse(null);
    }
    static ZipEntry entry(ZipFile zip,String parent,String href){
        if(href==null||href.contains(":")||href.startsWith("//"))return null;
        int slash=parent.lastIndexOf('/');
        String base=slash<0?"":parent.substring(0,slash+1);
        String path=Uri.decode(href.split("[?#]",2)[0]);
        if(path.isEmpty())return null;
        String absolute=path.startsWith("/")?path:"/"+base+path;
        ZipEntry result=zip.getEntry(Paths.get(absolute).normalize().toString().substring(1));
        return result!=null&&!result.isDirectory()?result:null;
    }
    static boolean isImage(ZipEntry entry){
        return !entry.isDirectory()&&!entry.getName().startsWith("__MACOSX/")&&
            entry.getName().matches("(?i).+\\.(jpg|jpeg|png|gif|webp|bmp|avif)");
    }

    private static Bitmap fb2(InputStream in) throws Exception {
        XmlPullParser xml=BookMetadata.xml(in,40*1024*1024);
        String id=null;
        int coverDepth=-1;
        for(int token=xml.next();token!=XmlPullParser.END_DOCUMENT;token=xml.next()){
            if(token==XmlPullParser.END_TAG){
                if(xml.getDepth()==coverDepth)coverDepth=-1;
                if(id==null&&xml.getName().equals("description"))return null;
            }
            if(token!=XmlPullParser.START_TAG)continue;
            if(xml.getName().equals("coverpage"))coverDepth=xml.getDepth();
            if(coverDepth>=0&&id==null&&xml.getName().equals("image")){
                for(int i=0;i<xml.getAttributeCount();i++){
                    String href=xml.getAttributeValue(i);
                    if(xml.getAttributeName(i).equals("href")&&href.startsWith("#")){id=href.substring(1);break;}
                }
            }
            if(id!=null&&xml.getName().equals("binary")&&id.equals(xml.getAttributeValue(null,"id"))){
                String data=xml.nextText();
                if(data.length()>IMAGE_LIMIT*4/3+16384)return null;
                return decode(Base64.decode(data,Base64.DEFAULT));
            }
        }
        return null;
    }

    private static Bitmap mobi(File path) throws IOException {
        try(RandomAccessFile file=new RandomAccessFile(path,"r")){
            if(file.length()<86)return null;
            file.seek(76);
            int count=file.readUnsignedShort();
            if(count<2||file.length()<78L+count*8L)return null;
            long[] offsets=new long[count+1];
            for(int i=0;i<count;i++){
                offsets[i]=Integer.toUnsignedLong(file.readInt());
                file.readInt();
            }
            offsets[count]=file.length();
            long firstSize=offsets[1]-offsets[0];
            if(firstSize<132||offsets[1]>file.length())return null;
            byte[] header=new byte[(int)Math.min(1024*1024L,firstSize)];
            file.seek(offsets[0]);file.readFully(header);
            ByteBuffer data=ByteBuffer.wrap(header);
            if(data.getInt(16)!=0x4d4f4249||(data.getInt(128)&64)==0)return null;
            int length=data.getInt(20);
            if(length<116||length>data.limit()-28)return null;
            int exth=16+length;
            if(data.getInt(exth)!=0x45585448)return null;
            int bytes=data.getInt(exth+4);
            if(bytes<12||bytes>data.limit()-exth)return null;
            int resource=data.getInt(108),cover=-1,thumb=-1;
            for(int i=exth+12;i<=exth+bytes-8;){
                int id=data.getInt(i),size=data.getInt(i+4);
                if(size<8||size>exth+bytes-i)break;
                if(size>=12&&id==201)cover=data.getInt(i+8);
                if(size>=12&&id==202)thumb=data.getInt(i+8);
                i+=size;
            }
            for(int offset:new int[]{cover,thumb}){
                long record=(long)resource+offset;
                if(resource<0||offset<0||record>=count)continue;
                long start=offsets[(int)record],size=offsets[(int)record+1]-start;
                if(size<=0||size>IMAGE_LIMIT||start+size>file.length())continue;
                byte[] image=new byte[(int)size];
                file.seek(start);file.readFully(image);
                Bitmap coverBitmap=decode(image);
                if(coverBitmap!=null)return coverBitmap;
            }
            return null;
        }
    }

    private static Bitmap decode(ZipFile zip,ZipEntry entry) throws IOException {
        if(entry==null||entry.getSize()>IMAGE_LIMIT)return null;
        try(InputStream in=zip.getInputStream(entry)){return decode(BookMetadata.readBytes(in,IMAGE_LIMIT+1));}
    }
    static Bitmap decode(byte[] image){
        return decode(image,300);
    }
    static Bitmap decodeForEdit(byte[] image){
        return decode(image,1600);
    }
    private static Bitmap decode(byte[] image,int max){
        return decode(image,max,false);
    }
    private static Bitmap decode(byte[] image,int max,boolean comic){
        if(image.length==0||image.length>IMAGE_LIMIT)return null;
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(image,0,image.length,options);
        int width=options.outWidth,height=options.outHeight;
        if(width<=0||height<=0||Math.max(width,height)>32768)return null;
        options.inJustDecodeBounds=false;
        // Long vertical strips need a cover-sized first panel, not a scaled-down entire chapter.
        if(comic&&height*2>=width*5){
            int bottom=width*3/2;
            options.inSampleSize=1;
            while(bottom/options.inSampleSize>max*3/2)options.inSampleSize*=2;
            try{
                android.graphics.BitmapRegionDecoder decoder=android.graphics.BitmapRegionDecoder.newInstance(image,0,image.length,false);
                if(decoder!=null)try{
                    Bitmap cover=decoder.decodeRegion(new android.graphics.Rect(0,0,width,bottom),options);
                    if(cover!=null)return cover;
                }finally{decoder.recycle();}
            }catch(IOException|IllegalArgumentException unsupported){
                // Formats without region decoding still get a bounded thumbnail.
            }
        }
        options.inSampleSize=1;
        while(Math.max(width,height)/options.inSampleSize>max)options.inSampleSize*=2;
        return BitmapFactory.decodeByteArray(image,0,image.length,options);
    }
}
