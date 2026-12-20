package ru.readex.reader;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.DisplayMetrics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

final class ReadingAppearance {
    static final String PALETTE="reading-palette.json";
    private static final java.util.regex.Pattern SOLID=java.util.regex.Pattern.compile("color-(?:day|night)-([a-f0-9]{6})");
    private static JSONObject palette;
    final String theme;
    final boolean dark;
    final int paper, ink, muted, accent, line, control, pressed, danger;
    final Typeface typeface;
    private final Bitmap image;
    private final boolean custom;
    private final int tint;

    private ReadingAppearance(String theme,boolean dark,int paper,int ink,Bitmap image,boolean custom,int tint){
        this.theme=theme;this.dark=dark;this.paper=paper;this.ink=ink;
        this.image=image;this.custom=custom;this.tint=tint;
        muted=mix(paper,ink,.77f);
        accent=dark?0xffa3cfdf:0xff24566d;
        line=mix(paper,ink,.23f);
        control=mix(paper,ink,.08f);
        pressed=mix(paper,accent,.22f);
        danger=dark?0xffffc0b6:0xff982f31;
        typeface=Typeface.DEFAULT;
    }

    static ReadingAppearance read(Context context,JSONObject options,ReadingAppearance previous){
        String theme=options.optString("theme","paper");
        if(previous!=null&&theme.equals(previous.theme))return previous;
        java.util.regex.Matcher solid=SOLID.matcher(theme);
        if(solid.matches()){
            int paper=Color.parseColor("#"+solid.group(1));
            boolean dark=Color.luminance(paper)<.179;
            return new ReadingAppearance(theme,dark,paper,dark?Color.WHITE:Color.BLACK,null,false,Color.TRANSPARENT);
        }
        JSONObject data=palette(context);
        boolean custom=theme.matches("custom-(?:dark-)?[a-f0-9]{32}");
        JSONObject darkThemes=data.optJSONObject("dark"),lightThemes=data.optJSONObject("light");
        boolean dark=custom?theme.startsWith("custom-dark-"):darkThemes!=null&&darkThemes.has(theme);
        JSONObject customThemes=data.optJSONObject("custom");
        JSONArray preset=custom?(customThemes==null?null:customThemes.optJSONArray(dark?"dark":"light")):
            dark?darkThemes.optJSONArray(theme):lightThemes==null?null:lightThemes.optJSONArray(theme);
        if(preset==null){
            theme="paper";dark=false;custom=false;
            preset=lightThemes==null?null:lightThemes.optJSONArray(theme);
        }
        int paper=preset==null?0xfff9e7c9:Color.parseColor(preset.optString(custom?0:1));
        int ink=preset==null?0xff27231d:Color.parseColor(preset.optString(custom?1:2));
        int tint=Color.TRANSPARENT;
        Bitmap image=null;
        if(custom){
            String rgba=preset.optString(2);
            tint=Color.parseColor("#"+rgba.substring(7)+rgba.substring(1,7));
            image=BitmapFactory.decodeFile(ReadingMedia.file(context,ReadingMedia.BACKGROUND,theme).getPath());
        }else if(preset!=null&&preset.length()>3){
            image=loadTexture(context,preset.optString(3));
        }
        return new ReadingAppearance(theme,dark,paper,ink,image,custom,tint);
    }

    static Bitmap loadTexture(Context context,String name){
        try(InputStream stream=context.getAssets().open("textures/"+name+".png")){
            Bitmap bitmap=BitmapFactory.decodeStream(stream);
            if(bitmap!=null)bitmap.setDensity(DisplayMetrics.DENSITY_DEFAULT);
            return bitmap;
        }catch(IOException e){return null;}
    }

    static Drawable textureTile(Resources resources,Bitmap image){
        BitmapDrawable tile=new BitmapDrawable(resources,image);
        tile.setTileModeXY(Shader.TileMode.REPEAT,Shader.TileMode.REPEAT);
        return tile;
    }

    static JSONObject palette(Context context){
        if(palette!=null)return palette;
        try(InputStreamReader reader=new InputStreamReader(context.getAssets().open(PALETTE),StandardCharsets.UTF_8)){
            StringBuilder json=new StringBuilder();
            char[] buffer=new char[2048];
            for(int count;(count=reader.read(buffer))!=-1;)json.append(buffer,0,count);
            return palette=new JSONObject(json.toString());
        }catch(IOException|JSONException e){return palette=new JSONObject();}
    }

    static Typeface font(Context context,String id){
        switch(id){
            case "sans":case "roboto-condensed":return Typeface.SANS_SERIF;
            case "serif":case "alegreya":case "bitter":case "literata":case "lora":return Typeface.SERIF;
            case "mono":case "plex-mono":return Typeface.MONOSPACE;
            default:
                try{
                    if(ReadingFonts.isCatalogId(id)){
                        try(java.io.FileInputStream stream=ReadingFonts.open(context,id)){
                            Typeface face=new Typeface.Builder(stream.getFD()).build();
                            if(face!=null)return face;
                        }catch(IOException invalid){return Typeface.DEFAULT;}
                    }else if(id.matches("custom-[a-f0-9]{32}")){
                        java.io.File file=ReadingMedia.file(context,ReadingMedia.FONT,id);
                        if(file.isFile())return Typeface.createFromFile(file);
                    }
                }catch(RuntimeException ignored){}
                return Typeface.DEFAULT;
        }
    }

    static int mix(int from,int to,float amount){
        return Color.rgb(Math.round(Color.red(from)+(Color.red(to)-Color.red(from))*amount),
            Math.round(Color.green(from)+(Color.green(to)-Color.green(from))*amount),
            Math.round(Color.blue(from)+(Color.blue(to)-Color.blue(from))*amount));
    }

    Drawable background(Resources resources){
        if(image==null)return new ColorDrawable(paper);
        if(!custom){
            Drawable texture=textureTile(resources,image);
            texture.setAlpha(165);
            return new LayerDrawable(new Drawable[]{new ColorDrawable(paper),texture});
        }
        return new Drawable(){
            private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
            private final RectF target=new RectF();
            @Override protected void onBoundsChange(Rect bounds){
                float scale=Math.max((float)bounds.width()/image.getWidth(),(float)bounds.height()/image.getHeight());
                float width=image.getWidth()*scale,height=image.getHeight()*scale;
                target.set(bounds.exactCenterX()-width/2,bounds.exactCenterY()-height/2,
                    bounds.exactCenterX()+width/2,bounds.exactCenterY()+height/2);
            }
            @Override public void draw(Canvas canvas){
                int save=canvas.save();
                canvas.clipRect(getBounds());
                canvas.drawColor(paper);
                canvas.drawBitmap(image,null,target,paint);
                canvas.drawColor(tint);
                canvas.restoreToCount(save);
            }
            @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
            @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
            @Override public int getOpacity(){return PixelFormat.OPAQUE;}
        };
    }
}
