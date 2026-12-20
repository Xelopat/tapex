package ru.readex.reader;

import android.content.Context;
import android.graphics.*;
import androidx.exifinterface.media.ExifInterface;
import android.net.Uri;
import android.os.Build;

import java.io.*;
import java.util.UUID;

/** Private, metadata-free 4:5 copies, independent of gallery permissions and book backups. */
final class CardPhoto {
    static File directory(Context context){return new File(context.getFilesDir(),"card-photos");}

    static byte[] prepare(Context context,Uri uri) throws IOException {
        if(!"content".equals(uri.getScheme()))throw new IOException("Invalid image URI");
        Bitmap source=decode(context,uri);
        Bitmap crop=Bitmap.createBitmap(IllustratedCard.W,IllustratedCard.H,Bitmap.Config.ARGB_8888);
        try{
            Canvas c=new Canvas(crop);
            c.drawColor(0xff263544);
            float scale=Math.max(c.getWidth()/(float)source.getWidth(),crop.getHeight()/(float)source.getHeight());
            float x=(crop.getWidth()-source.getWidth()*scale)/2,y=(crop.getHeight()-source.getHeight()*scale)/2;
            c.drawBitmap(source,null,new RectF(x,y,crop.getWidth()-x,crop.getHeight()-y),new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if(!crop.compress(Bitmap.CompressFormat.JPEG,91,out))throw new IOException("Could not encode photo");
            return out.toByteArray();
        }finally{source.recycle();crop.recycle();}
    }

    static File save(Context context,byte[] jpeg) throws IOException {
        File dir=directory(context);
        if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("No photo directory");
        File tmp=File.createTempFile("photo-",".tmp",dir);
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(jpeg);}
            File dest=new File(dir,UUID.randomUUID()+".jpg");
            if(!tmp.renameTo(dest))throw new IOException("Could not save photo");
            return dest;
        }finally{tmp.delete();}
    }

    private static Bitmap decode(Context context,Uri uri) throws IOException {
        if(Build.VERSION.SDK_INT>=28){
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),uri),(decoder,info,src)->{
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int max=Math.max(info.getSize().getWidth(),info.getSize().getHeight());
                if(max>2160)decoder.setTargetSampleSize((max-1)/2160+1);
            });
        }
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            BitmapFactory.decodeStream(in,null,opts);
        }
        if(opts.outWidth<1||opts.outHeight<1)throw new IOException("Invalid photo");
        opts.inJustDecodeBounds=false;
        opts.inSampleSize=1;
        while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>2160)opts.inSampleSize*=2;
        int orientation=1;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            orientation=new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        }catch(IOException ignored){}
        Bitmap b;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            b=BitmapFactory.decodeStream(in,null,opts);
        }
        if(b==null)throw new IOException("Cannot decode photo");
        Matrix transform=new Matrix();
        switch(orientation){
            case 2:transform.setScale(-1,1);break;
            case 3:transform.setRotate(180);break;
            case 4:transform.setScale(1,-1);break;
            case 5:transform.setRotate(90);transform.postScale(-1,1);break;
            case 6:transform.setRotate(90);break;
            case 7:transform.setRotate(-90);transform.postScale(-1,1);break;
            case 8:transform.setRotate(-90);break;
            default:return b;
        }
        Bitmap result=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),transform,true);
        if(result!=b)b.recycle();
        return result;
    }
}
